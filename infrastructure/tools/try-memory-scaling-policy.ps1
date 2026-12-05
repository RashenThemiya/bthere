# Staging-only controlled experiment. The original memory policy and task count
# are restored even if no automatic scale-in is observed.
$ErrorActionPreference = 'Stop'
$aws = Join-Path $env:LOCALAPPDATA 'Programs\Amazon\AWSCLIV2\aws.exe'
$profile = 'bthere-sunlit'; $region = 'ap-south-1'
$cluster = 'bthere-staging-cluster'; $service = 'bthere-staging-app'
$resource = "service/$cluster/$service"
$directory = Join-Path $env:TEMP ('bthere-memory-test-' + [Guid]::NewGuid().ToString('N').Substring(0, 8))
New-Item -ItemType Directory -Path $directory | Out-Null
function AwsJson([string[]]$args2) {
    $result = & $aws @args2 --profile $profile --region $region --output json
    if ($LASTEXITCODE -ne 0) { throw "AWS command failed: $($args2[0..1] -join ' ')" }
    return ($result | ConvertFrom-Json)
}
function PutMemory([string]$file) {
    $null = AwsJson @('application-autoscaling','put-scaling-policy','--service-namespace','ecs',
        '--resource-id',$resource,'--scalable-dimension','ecs:service:DesiredCount',
        '--policy-name','bthere-staging-memory','--policy-type','TargetTrackingScaling',
        '--target-tracking-scaling-policy-configuration',"file://$file")
}
$originalPath = Join-Path $directory 'original.json'
$candidatePath = Join-Path $directory 'candidate.json'
$started = $false; $policyChanged = $false
try {
    $id = AwsJson @('sts','get-caller-identity')
    if ($id.Account -ne '307158727618') { throw 'Unexpected AWS account' }
    $svc = (AwsJson @('ecs','describe-services','--cluster',$cluster,'--services',$service)).services[0]
    if ($svc.desiredCount -ne 1 -or $svc.runningCount -ne 1) { throw 'Expected exactly one running task' }
    $targetGroup = $svc.loadBalancers[0].targetGroupArn
    $policies = (AwsJson @('application-autoscaling','describe-scaling-policies','--service-namespace','ecs','--resource-id',$resource)).ScalingPolicies
    $cpu = $policies | Where-Object PolicyName -eq 'bthere-staging-cpu'
    $memory = $policies | Where-Object PolicyName -eq 'bthere-staging-memory'
    $original = $memory.TargetTrackingScalingPolicyConfiguration
    if ($cpu.TargetTrackingScalingPolicyConfiguration.TargetValue -ne 60 -or $original.TargetValue -ne 70 -or $original.DisableScaleIn -or $original.PredefinedMetricSpecification.PredefinedMetricType -ne 'ECSServiceAverageMemoryUtilization') { throw 'Unexpected baseline scaling policy' }
    [IO.File]::WriteAllText($originalPath,($original|ConvertTo-Json -Depth 20),[Text.UTF8Encoding]::new($false))
    $candidate = @{
        TargetValue=45; ScaleInCooldown=120; ScaleOutCooldown=60; DisableScaleIn=$false
        CustomizedMetricSpecification=@{Metrics=@(
            @{Id='m1'; ReturnData=$false; MetricStat=@{Stat='Average'; Metric=@{Namespace='AWS/ECS'; MetricName='MemoryUtilization'; Dimensions=@(
                @{Name='ClusterName';Value=$cluster}, @{Name='ServiceName';Value=$service}
            )}}},
            @{Id='e1'; Expression='IF(m1 > 25, m1 - 25, 0)'; ReturnData=$true}
        )}
    }
    [IO.File]::WriteAllText($candidatePath,($candidate|ConvertTo-Json -Depth 20),[Text.UTF8Encoding]::new($false))
    $started = $true
    $null = AwsJson @('ecs','update-service','--cluster',$cluster,'--service',$service,'--desired-count','2')
    Write-Output 'MANUAL_SCALE_TO_TWO: waiting for two healthy targets'
    $ready = $false
    for ($i=0; $i -lt 24; $i++) {
        Start-Sleep -Seconds 15
        $health = AwsJson @('elbv2','describe-target-health','--target-group-arn',$targetGroup)
        $healthy = @($health.TargetHealthDescriptions | Where-Object { $_.TargetHealth.State -eq 'healthy' }).Count
        $svc = (AwsJson @('ecs','describe-services','--cluster',$cluster,'--services',$service)).services[0]
        Write-Output "$(Get-Date -Format o) healthy=$healthy desired=$($svc.desiredCount) running=$($svc.runningCount)"
        if ($healthy -ge 2 -and $svc.runningCount -eq 2) { $ready=$true; break }
        if ($svc.desiredCount -ne 2) { throw 'Task count changed before experiment' }
    }
    if (!$ready) { throw 'Second task did not become healthy' }
    $begin = [DateTimeOffset]::UtcNow
    # Restore in finally even if the CLI returns an uncertain failure.
    $policyChanged = $true
    PutMemory $candidatePath
    Write-Output "CANDIDATE_ENABLED_AT=$($begin.ToString('o')) high-memory-threshold=70"
    for ($i=0; $i -lt 48; $i++) {
        Start-Sleep -Seconds 30
        $svc = (AwsJson @('ecs','describe-services','--cluster',$cluster,'--services',$service)).services[0]
        $health = AwsJson @('elbv2','describe-target-health','--target-group-arn',$targetGroup)
        $healthy = @($health.TargetHealthDescriptions | Where-Object { $_.TargetHealth.State -eq 'healthy' }).Count
        $acts = (AwsJson @('application-autoscaling','describe-scaling-activities','--service-namespace','ecs','--resource-id',$resource,'--max-results','10')).ScalingActivities
        $scaleIn = @($acts | Where-Object { $_.Description -match 'desired count to 1' -and [DateTimeOffset]$_.StartTime -ge $begin })
        Write-Output "$(Get-Date -Format o) desired=$($svc.desiredCount) running=$($svc.runningCount) healthy=$healthy scale_in=$($scaleIn.Count)"
        if ($healthy -lt 1) { throw 'Application has no healthy targets' }
        if ($scaleIn.Count -gt 0 -and $svc.desiredCount -eq 1 -and $svc.runningCount -eq 1) {
            Write-Output "CANDIDATE_AUTO_SCALE_IN=$($scaleIn[0].StatusCode) cause=$($scaleIn[0].Cause)"
            break
        }
    }
} finally {
    if ($policyChanged) {
        $restored=$false
        for ($n=0; $n -lt 3; $n++) {
            try { PutMemory $originalPath; $restored=$true; break } catch { Start-Sleep -Seconds 3 }
        }
        if (!$restored) { Write-Output "RESTORE_FAILED file=$originalPath" }
        else { Write-Output 'ORIGINAL_MEMORY_POLICY_RESTORED' }
    }
    if ($started) {
        try {
            $svc = (AwsJson @('ecs','describe-services','--cluster',$cluster,'--services',$service)).services[0]
            if ($svc.desiredCount -gt 1) {
                $null = AwsJson @('ecs','update-service','--cluster',$cluster,'--service',$service,'--desired-count','1')
                Write-Output 'MANUAL_TEST_CLEANUP_TO_ONE'
            }
        } catch { Write-Output 'TASK_CLEANUP_FAILED'; throw }
    }
    if ($policyChanged -and !$restored) { throw 'Original memory policy could not be restored' }
}
