param(
    [ValidateRange(1, 24)][int]$ClientCount = 24,
    [ValidateRange(1, 20)][int]$BatchSize = 8,
    [ValidateRange(1, 180)][int]$Iterations = 180
)

# Run only against the named staging service. Each temporary client stops after
# repeated request failures; this driver stops all clients if target health fails.
$ErrorActionPreference = 'Stop'
$aws = Join-Path $env:LOCALAPPDATA 'Programs\Amazon\AWSCLIV2\aws.exe'
$profile = 'bthere-sunlit'
$region = 'ap-south-1'
$cluster = 'bthere-staging-cluster'
$service = 'bthere-staging-app'
$prefix = 'bthere-scale-check-' + [Guid]::NewGuid().ToString('N').Substring(0, 8)
$temp = Join-Path $env:TEMP $prefix
New-Item -ItemType Directory -Path $temp | Out-Null
$startMilliseconds = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
$taskArns = [System.Collections.Generic.List[string]]::new()
$taskDefinition = $null
function AwsJson([string[]]$Arguments) {
    $out = & $aws @Arguments --profile $profile --region $region --output json
    if ($LASTEXITCODE -ne 0) { throw "AWS command failed: $($Arguments[0..1] -join ' ')" }
    return ($out | ConvertFrom-Json)
}
try {
    $identity = AwsJson @('sts','get-caller-identity')
    if ($identity.Account -ne '307158727618') { throw 'Unexpected AWS account' }
    $svc = (AwsJson @('ecs','describe-services','--cluster',$cluster,'--services',$service)).services[0]
    if ($svc.desiredCount -ne 1 -or $svc.runningCount -ne 1) { throw 'Expected one running staging task before test' }
    $targetGroup = $svc.loadBalancers[0].targetGroupArn
    $health = AwsJson @('elbv2','describe-target-health','--target-group-arn',$targetGroup)
    if (@($health.TargetHealthDescriptions | Where-Object { $_.TargetHealth.State -eq 'healthy' }).Count -ne 1) { throw 'Staging target is not healthy' }
    $appDefinition = (AwsJson @('ecs','describe-task-definition','--task-definition',$svc.taskDefinition)).taskDefinition
    # At most 1,440 requests per client, below the WAF rule's 2,000/5 min.
    $command = @'
set -eu
url='https://staging-api.bthere.site/api/v1/markets/1/banners'
: > /tmp/ok
: > /tmp/fail
for i in $(seq 1 __ITERATIONS__); do
  pids=''
  for j in 1 2 3 4 5 6 7 8; do
    (if wget -q -T 8 -O /dev/null "$url"; then echo ok >> /tmp/ok; else echo fail >> /tmp/fail; fi) &
    pids="$pids $!"
  done
  for pid in $pids; do wait "$pid"; done
  fails=$(wc -l < /tmp/fail)
  if [ "$fails" -ge 8 ]; then echo "STOP failures=$fails"; exit 2; fi
  if [ $((i % 30)) -eq 0 ]; then oks=$(wc -l < /tmp/ok); echo "progress batch=$i success=$oks failures=$fails"; fi
  sleep 1
done
oks=$(wc -l < /tmp/ok)
fails=$(wc -l < /tmp/fail)
echo "finished success=$oks failures=$fails"
'@
    $command = $command.Replace('__ITERATIONS__', [string]$Iterations)
    $definition = @{
        family='bthere-staging-load-check'; networkMode='awsvpc'; requiresCompatibilities=@('FARGATE')
        cpu='256'; memory='512'; executionRoleArn=$appDefinition.executionRoleArn
        containerDefinitions=@(@{
            name='load'; essential=$true; entryPoint=@('sh','-c'); command=@($command)
            image='307158727618.dkr.ecr.ap-south-1.amazonaws.com/bthere-staging-backend:migration-bd0f49862a6f39b5'
            logConfiguration=@{logDriver='awslogs';options=@{
                'awslogs-region'=$region; 'awslogs-stream-prefix'='loadcheck'; 'awslogs-group'='/ecs/bthere-staging'
            }}
        })
    }
    $definitionPath = Join-Path $temp 'task.json'
    [System.IO.File]::WriteAllText($definitionPath, ($definition | ConvertTo-Json -Depth 30), [System.Text.UTF8Encoding]::new($false))
    $def = AwsJson @('ecs','register-task-definition','--cli-input-json',"file://$definitionPath")
    $taskDefinition = $def.taskDefinition.taskDefinitionArn
    Write-Output "Registered test generator; run=$prefix"
    $remaining = $ClientCount
    while ($remaining -gt 0) {
        $n = [Math]::Min([Math]::Min($remaining, $BatchSize), 10)
        $run = @{
            cluster=$cluster; launchType='FARGATE'; count=$n; taskDefinition=$taskDefinition; startedBy=$prefix
            networkConfiguration=@{awsvpcConfiguration=$svc.networkConfiguration.awsvpcConfiguration}
        }
        $file = Join-Path $temp 'run.json'
        [System.IO.File]::WriteAllText($file, ($run | ConvertTo-Json -Depth 20), [System.Text.UTF8Encoding]::new($false))
        $result = AwsJson @('ecs','run-task','--cli-input-json',"file://$file")
        foreach ($t in $result.tasks) { $taskArns.Add($t.taskArn) }
        if (@($result.failures).Count -gt 0 -or @($result.tasks).Count -ne $n) {
            $result.failures | Select-Object reason,detail | Format-Table | Out-String | Write-Output
            throw 'Client launch failed or quota was reached'
        }
        $remaining -= $n
        Write-Output "Launched $($taskArns.Count) test clients"
        $health = AwsJson @('elbv2','describe-target-health','--target-group-arn',$targetGroup)
        if (@($health.TargetHealthDescriptions | Where-Object { $_.TargetHealth.State -eq 'healthy' }).Count -lt 1) { throw 'No healthy target; stopping load' }
        if ($remaining -gt 0) { Start-Sleep -Seconds 20 }
    }
    for ($i=0; $i -lt 36; $i++) {
        $svc = (AwsJson @('ecs','describe-services','--cluster',$cluster,'--services',$service)).services[0]
        $health = AwsJson @('elbv2','describe-target-health','--target-group-arn',$targetGroup)
        $healthy = @($health.TargetHealthDescriptions | Where-Object { $_.TargetHealth.State -eq 'healthy' }).Count
        $running = @((AwsJson @('ecs','list-tasks','--cluster',$cluster,'--started-by',$prefix,'--desired-status','RUNNING')).taskArns).Count
        Write-Output "$(Get-Date -Format o) desired=$($svc.desiredCount) running=$($svc.runningCount) healthy=$healthy clients=$running"
        if ($healthy -lt 1) { throw 'No healthy target; stopping load' }
        $failures = AwsJson @('logs','filter-log-events','--log-group-name','/ecs/bthere-staging','--log-stream-name-prefix','loadcheck/load','--start-time',"$startMilliseconds",'--filter-pattern','STOP')
        if (@($failures.events).Count -gt 0) { throw 'A test client stopped after repeated request failures; stopping load' }
        if ($svc.desiredCount -ge 2) { Write-Output 'SCALE_OUT_OBSERVED'; break }
        if ($running -eq 0 -and $i -gt 1) { Write-Output 'LOAD_COMPLETED_WITHOUT_SCALE_OUT'; break }
        Start-Sleep -Seconds 15
    }
} finally {
    Write-Output 'Stopping remaining test generators'
    try {
        $remainingArns = @((AwsJson @('ecs','list-tasks','--cluster',$cluster,'--started-by',$prefix,'--desired-status','RUNNING')).taskArns)
    } catch {
        $remainingArns = @($taskArns)
    }
    foreach ($arn in $remainingArns) {
        & $aws ecs stop-task --profile $profile --region $region --cluster $cluster --task $arn --reason 'Staging load test cleanup' --query 'task.lastStatus' --output text 2>$null | Out-Null
    }
    if ($taskDefinition) {
        & $aws ecs deregister-task-definition --profile $profile --region $region --task-definition $taskDefinition --query 'taskDefinition.status' --output text 2>$null | Out-Null
    }
    Write-Output "Cleanup requested; run=$prefix; clients=$($taskArns.Count)"
}
