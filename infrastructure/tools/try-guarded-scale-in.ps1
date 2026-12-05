# Staging-only experiment. Restore both target-tracking policies and remove the
# experimental step policy and alarm after the observed test.
$ErrorActionPreference='Stop'
$aws=Join-Path $env:LOCALAPPDATA 'Programs\Amazon\AWSCLIV2\aws.exe'
$profile='bthere-sunlit'; $region='ap-south-1'
$cluster='bthere-staging-cluster'; $service='bthere-staging-app'
$resource="service/$cluster/$service"; $experiment='bthere-staging-idle-scale-in-test'
$directory=Join-Path $env:TEMP ('bthere-guarded-test-'+[Guid]::NewGuid().ToString('N').Substring(0,8))
New-Item -ItemType Directory -Path $directory | Out-Null
function AwsJson([string[]]$args2) {
    $result=& $aws @args2 --profile $profile --region $region --output json
    if($LASTEXITCODE -ne 0){throw "AWS command failed: $($args2[0..1] -join ' ')"}
    if ($result) {return ($result|ConvertFrom-Json)}
}
function WriteJson([string]$path,$data) {
    [IO.File]::WriteAllText($path,($data|ConvertTo-Json -Depth 30),[Text.UTF8Encoding]::new($false))
}
function PutTarget([string]$name,[string]$path) {
    $null=AwsJson @('application-autoscaling','put-scaling-policy','--service-namespace','ecs','--resource-id',$resource,
        '--scalable-dimension','ecs:service:DesiredCount','--policy-name',$name,'--policy-type','TargetTrackingScaling',
        '--target-tracking-scaling-policy-configuration',"file://$path")
}
$began=$false;$policiesChanged=$false;$stepCreated=$false;$alarmCreated=$false
$cpuPath=Join-Path $directory 'cpu-original.json';$memPath=Join-Path $directory 'memory-original.json'
try {
    if ((AwsJson @('sts','get-caller-identity')).Account -ne '307158727618') { throw 'Unexpected AWS account' }
    $svc=(AwsJson @('ecs','describe-services','--cluster',$cluster,'--services',$service)).services[0]
    if($svc.desiredCount -ne 1 -or $svc.runningCount -ne 1){throw 'Expected one running task'}
    $targetGroup=$svc.loadBalancers[0].targetGroupArn
    $group=(AwsJson @('elbv2','describe-target-groups','--target-group-arns',$targetGroup)).TargetGroups[0]
    if(@($group.LoadBalancerArns).Count -ne 1){throw 'Expected exactly one load balancer'}
    $targetSuffix=($targetGroup -split ':targetgroup/',2)[1]
    $lbSuffix=($group.LoadBalancerArns[0] -split ':loadbalancer/',2)[1]
    if(!$targetSuffix -or !$lbSuffix){throw 'Could not resolve ALB metric dimensions'}
    $targetSuffix='targetgroup/'+$targetSuffix
    $policies=(AwsJson @('application-autoscaling','describe-scaling-policies','--service-namespace','ecs','--resource-id',$resource)).ScalingPolicies
    if (@($policies | Where-Object PolicyName -eq $experiment).Count -gt 0) { throw 'Experimental scaling policy already exists; refusing to overwrite it' }
    $existingAlarm=AwsJson @('cloudwatch','describe-alarms','--alarm-names',$experiment)
    if (@($existingAlarm.MetricAlarms).Count -gt 0 -or @($existingAlarm.CompositeAlarms).Count -gt 0 -or @($existingAlarm.LogAlarms).Count -gt 0) { throw 'Experimental alarm already exists; refusing to overwrite it' }
    $cpu=($policies|Where-Object PolicyName -eq 'bthere-staging-cpu').TargetTrackingScalingPolicyConfiguration
    $mem=($policies|Where-Object PolicyName -eq 'bthere-staging-memory').TargetTrackingScalingPolicyConfiguration
    if($cpu.TargetValue -ne 60 -or $mem.TargetValue -ne 70 -or $cpu.DisableScaleIn -or $mem.DisableScaleIn -or $mem.PredefinedMetricSpecification.PredefinedMetricType -ne 'ECSServiceAverageMemoryUtilization'){throw 'Unexpected baseline policies'}
    WriteJson $cpuPath $cpu;WriteJson $memPath $mem
    $cpu.DisableScaleIn=$true;$mem.DisableScaleIn=$true
    $cpuCandidate=Join-Path $directory 'cpu-candidate.json';$memCandidate=Join-Path $directory 'memory-candidate.json'
    WriteJson $cpuCandidate $cpu;WriteJson $memCandidate $mem
    $stepPath=Join-Path $directory 'step.json'
    WriteJson $stepPath @{AdjustmentType='ChangeInCapacity';Cooldown=300;MetricAggregationType='Average';StepAdjustments=@(@{MetricIntervalLowerBound=0;ScalingAdjustment=-1})}
    $metricDimensions=@(@{Name='ClusterName';Value=$cluster},@{Name='ServiceName';Value=$service})
    $queries=@(
        @{Id='m1';ReturnData=$false;MetricStat=@{Metric=@{Namespace='AWS/ECS';MetricName='CPUUtilization';Dimensions=$metricDimensions};Period=60;Stat='Average'}},
        @{Id='m2';ReturnData=$false;MetricStat=@{Metric=@{Namespace='AWS/ECS';MetricName='MemoryUtilization';Dimensions=$metricDimensions};Period=60;Stat='Average'}},
        @{Id='m3';ReturnData=$false;MetricStat=@{Metric=@{Namespace='AWS/ApplicationELB';MetricName='HealthyHostCount';Dimensions=@(@{Name='LoadBalancer';Value=$lbSuffix},@{Name='TargetGroup';Value=$targetSuffix})};Period=60;Stat='Minimum'}},
        @{Id='e1';Expression='IF(m1, IF(m2, IF(m3 >= 2, IF((m1 < 20) AND (m2 < 40), 1, 0), 0)))';ReturnData=$true;Label='Low CPU and memory with two healthy targets'}
    )
    $metricPath=Join-Path $directory 'metrics.json';WriteJson $metricPath $queries
    $began=$true
    $null=AwsJson @('ecs','update-service','--cluster',$cluster,'--service',$service,'--desired-count','2')
    Write-Output 'MANUAL_SCALE_TO_TWO: waiting for healthy targets'
    $ready=$false
    for($i=0;$i -lt 24;$i++){
        Start-Sleep -Seconds 15
        $h=AwsJson @('elbv2','describe-target-health','--target-group-arn',$targetGroup)
        $healthy=@($h.TargetHealthDescriptions|Where-Object {$_.TargetHealth.State -eq 'healthy'}).Count
        $svc=(AwsJson @('ecs','describe-services','--cluster',$cluster,'--services',$service)).services[0]
        Write-Output "$(Get-Date -Format o) healthy=$healthy desired=$($svc.desiredCount) running=$($svc.runningCount)"
        if($healthy -ge 2 -and $svc.runningCount -eq 2){$ready=$true;break}
        if($svc.desiredCount -ne 2){throw 'Task count changed before experiment'}
    }
    if(!$ready){throw 'Second target did not become healthy'}
    $stepCreated=$true
    $step=AwsJson @('application-autoscaling','put-scaling-policy','--service-namespace','ecs','--resource-id',$resource,
        '--scalable-dimension','ecs:service:DesiredCount','--policy-name',$experiment,'--policy-type','StepScaling',
        '--step-scaling-policy-configuration',"file://$stepPath")
    $policiesChanged=$true
    PutTarget 'bthere-staging-cpu' $cpuCandidate
    PutTarget 'bthere-staging-memory' $memCandidate
    $begin=[DateTimeOffset]::UtcNow
    $alarmCreated=$true
    $null=AwsJson @('cloudwatch','put-metric-alarm','--alarm-name',$experiment,'--comparison-operator','GreaterThanOrEqualToThreshold',
        '--threshold','1','--evaluation-periods','15','--datapoints-to-alarm','15','--treat-missing-data','missing',
        '--metrics',"file://$metricPath",'--alarm-actions',$step.PolicyARN)
    Write-Output "GUARDED_POLICY_ENABLED_AT=$($begin.ToString('o')) cpu=20 memory=40 healthy=2 duration=15min"
    for($i=0;$i -lt 48;$i++){
        Start-Sleep -Seconds 30
        $svc=(AwsJson @('ecs','describe-services','--cluster',$cluster,'--services',$service)).services[0]
        $health=AwsJson @('elbv2','describe-target-health','--target-group-arn',$targetGroup)
        $healthy=@($health.TargetHealthDescriptions|Where-Object {$_.TargetHealth.State -eq 'healthy'}).Count
        $alarm=(AwsJson @('cloudwatch','describe-alarms','--alarm-names',$experiment)).MetricAlarms[0]
        $acts=(AwsJson @('application-autoscaling','describe-scaling-activities','--service-namespace','ecs','--resource-id',$resource,'--max-results','10')).ScalingActivities
        $scaleIn=@($acts|Where-Object {$_.Description -match 'desired count to 1' -and [DateTimeOffset]$_.StartTime -ge $begin -and $_.Cause -like "*$experiment*"})
        Write-Output "$(Get-Date -Format o) desired=$($svc.desiredCount) running=$($svc.runningCount) healthy=$healthy alarm=$($alarm.StateValue) scale_in=$($scaleIn.Count)"
        if($healthy -lt 1){throw 'No healthy app target'}
        if($scaleIn.Count -gt 0 -and $svc.desiredCount -eq 1 -and $svc.runningCount -eq 1){Write-Output "GUARDED_AUTO_SCALE_IN=$($scaleIn[0].StatusCode)";break}
    }
} finally {
    $cleanupFailures=[System.Collections.Generic.List[string]]::new()
    if($alarmCreated){try {$null=AwsJson @('cloudwatch','disable-alarm-actions','--alarm-names',$experiment)} catch {$cleanupFailures.Add('disable alarm')}}
    if($policiesChanged){
        foreach($item in @(@('bthere-staging-cpu',$cpuPath),@('bthere-staging-memory',$memPath))){
            $ok=$false
            for($n=0;$n -lt 3;$n++){try {PutTarget $item[0] $item[1];$ok=$true;break}catch{Start-Sleep -Seconds 3}}
            if(!$ok){$cleanupFailures.Add('restore '+$item[0])}
        }
    }
    if($stepCreated){try {$null=AwsJson @('application-autoscaling','delete-scaling-policy','--service-namespace','ecs','--resource-id',$resource,'--scalable-dimension','ecs:service:DesiredCount','--policy-name',$experiment)}catch{$cleanupFailures.Add('delete step policy')}}
    if($alarmCreated){try {$null=AwsJson @('cloudwatch','delete-alarms','--alarm-names',$experiment)}catch{$cleanupFailures.Add('delete alarm')}}
    if($began){try {$s=(AwsJson @('ecs','describe-services','--cluster',$cluster,'--services',$service)).services[0];if($s.desiredCount -gt 1){$null=AwsJson @('ecs','update-service','--cluster',$cluster,'--service',$service,'--desired-count','1');Write-Output 'MANUAL_TEST_CLEANUP_TO_ONE'}}catch{$cleanupFailures.Add('restore task count')}}
    if($cleanupFailures.Count){throw ('Cleanup failed: '+($cleanupFailures -join ', '))}
    Write-Output 'ORIGINAL_POLICIES_AND_TEST_RESOURCES_RESTORED'
}
