# Exercise the deployed staging guard. Scale out is deliberately manual;
# the scale-in decision must come from the deployed AWS policy.
$ErrorActionPreference='Stop'
$aws=Join-Path $env:LOCALAPPDATA 'Programs\Amazon\AWSCLIV2\aws.exe'
$profile='bthere-sunlit';$region='ap-south-1';$cluster='bthere-staging-cluster';$service='bthere-staging-app'
$resource="service/$cluster/$service";$guard='bthere-staging-idle-scale-in';$began=$false
function AwsJson([string[]]$args2) {
    $out=& $aws @args2 --profile $profile --region $region --output json
    if($LASTEXITCODE -ne 0){throw "AWS command failed: $($args2[0..1] -join ' ')"}
    if($out){return ($out|ConvertFrom-Json)}
}
try {
    if((AwsJson @('sts','get-caller-identity')).Account -ne '307158727618'){throw 'Unexpected account'}
    $s=(AwsJson @('ecs','describe-services','--cluster',$cluster,'--services',$service)).services[0]
    if($s.desiredCount -ne 1 -or $s.runningCount -ne 1){throw 'Expected one running staging task'}
    $targetGroup=$s.loadBalancers[0].targetGroupArn
    $p=(AwsJson @('application-autoscaling','describe-scaling-policies','--service-namespace','ecs','--resource-id',$resource)).ScalingPolicies
    $cpu=($p|Where-Object PolicyName -eq 'bthere-staging-cpu').TargetTrackingScalingPolicyConfiguration
    $mem=($p|Where-Object PolicyName -eq 'bthere-staging-memory').TargetTrackingScalingPolicyConfiguration
    $step=$p|Where-Object PolicyName -eq $guard
    if($cpu.TargetValue -ne 60 -or $mem.TargetValue -ne 70 -or !$cpu.DisableScaleIn -or !$mem.DisableScaleIn -or !$step){throw 'Guarded policy configuration does not match expectations'}
    $alarm=(AwsJson @('cloudwatch','describe-alarms','--alarm-names',$guard)).MetricAlarms[0]
    $expression=($alarm.Metrics|Where-Object Id -eq 'e1').Expression
    if(!$alarm.ActionsEnabled -or $alarm.EvaluationPeriods -ne 15 -or $alarm.DatapointsToAlarm -ne 15 -or $expression -ne 'IF(m1, IF(m2, IF(m3 >= 2, IF((m1 < 20) AND (m2 < 40), 1, 0), 0)))'){throw 'Guard alarm does not match expectations'}
    $begin=[DateTimeOffset]::UtcNow;$began=$true
    $null=AwsJson @('ecs','update-service','--cluster',$cluster,'--service',$service,'--desired-count','2')
    Write-Output "MANUAL_SCALE_OUT_AT=$($begin.ToString('o'))"
    for($i=0;$i -lt 55;$i++){
        Start-Sleep -Seconds 30
        $s=(AwsJson @('ecs','describe-services','--cluster',$cluster,'--services',$service)).services[0]
        $h=AwsJson @('elbv2','describe-target-health','--target-group-arn',$targetGroup)
        $healthy=@($h.TargetHealthDescriptions|Where-Object {$_.TargetHealth.State -eq 'healthy'}).Count
        $alarm=(AwsJson @('cloudwatch','describe-alarms','--alarm-names',$guard)).MetricAlarms[0]
        $acts=(AwsJson @('application-autoscaling','describe-scaling-activities','--service-namespace','ecs','--resource-id',$resource,'--max-results','10')).ScalingActivities
        $down=@($acts|Where-Object {$_.Description -match 'desired count to 1' -and [DateTimeOffset]$_.StartTime -ge $begin -and $_.Cause -like "*$guard*"})
        Write-Output "$(Get-Date -Format o) desired=$($s.desiredCount) running=$($s.runningCount) healthy=$healthy alarm=$($alarm.StateValue) scale_in=$($down.Count)"
        if($healthy -lt 1){throw 'No healthy app target'}
        if($down.Count -gt 0 -and $s.desiredCount -eq 1 -and $s.runningCount -eq 1){Write-Output "DEPLOYED_GUARD_AUTO_SCALE_IN=$($down[0].StatusCode)";break}
    }
} finally {
    if($began){
        $s=(AwsJson @('ecs','describe-services','--cluster',$cluster,'--services',$service)).services[0]
        if($s.desiredCount -gt 1){
            # If there is meaningful load or a metric is absent, leave capacity
            # intact and report it rather than forcibly scaling in.
            $end=[DateTimeOffset]::UtcNow;$start=$end.AddMinutes(-5)
            $cpuStats=AwsJson @('cloudwatch','get-metric-statistics','--namespace','AWS/ECS','--metric-name','CPUUtilization','--dimensions',"Name=ClusterName,Value=$cluster","Name=ServiceName,Value=$service",'--start-time',$start.ToString('o'),'--end-time',$end.ToString('o'),'--period','60','--statistics','Average')
            $memStats=AwsJson @('cloudwatch','get-metric-statistics','--namespace','AWS/ECS','--metric-name','MemoryUtilization','--dimensions',"Name=ClusterName,Value=$cluster","Name=ServiceName,Value=$service",'--start-time',$start.ToString('o'),'--end-time',$end.ToString('o'),'--period','60','--statistics','Average')
            $cp=@($cpuStats.Datapoints);$mp=@($memStats.Datapoints)
            if($cp.Count -ge 3 -and $mp.Count -ge 3 -and @($cp|Where-Object {$_.Average -ge 20}).Count -eq 0 -and @($mp|Where-Object {$_.Average -ge 40}).Count -eq 0){
                $null=AwsJson @('ecs','update-service','--cluster',$cluster,'--service',$service,'--desired-count','1')
                Write-Output 'MANUAL_IDLE_CLEANUP_TO_ONE'
            }else{Write-Output 'MANUAL_CLEANUP_SKIPPED_DUE_TO_LOAD_OR_MISSING_METRICS'}
        }
    }
}
