param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('on', 'off', 'status')]
    [string]$Action,
    [string]$Profile = 'bthere-sunlit'
)

$ErrorActionPreference = 'Stop'
$aws = Get-Command aws -ErrorAction SilentlyContinue
if (-not $aws) {
    $fallback = Join-Path $env:LOCALAPPDATA 'Programs\Amazon\AWSCLIV2\aws.exe'
    if (-not (Test-Path -LiteralPath $fallback)) { throw 'AWS CLI not found. Install AWS CLI v2.' }
    $aws = $fallback
} else { $aws = $aws.Source }
$cluster = 'bthere-staging-cluster'
$service = 'bthere-staging-app'
$database = 'bthere-staging-mysql'
$resource = "service/$cluster/$service"
$common = @('--profile', $Profile, '--region', 'ap-south-1', '--no-cli-pager')

function Invoke-Aws([string[]]$Arguments) {
    $output = & $aws @common @Arguments --output json
    if ($LASTEXITCODE -ne 0) { throw "AWS command failed: $($Arguments[0..1] -join ' ')" }
    if ($output) { return ($output | Out-String | ConvertFrom-Json) }
}
function Get-Db { (Invoke-Aws @('rds','describe-db-instances','--db-instance-identifier',$database)).DBInstances[0] }
function Get-Service {
    $result = Invoke-Aws @('ecs','describe-services','--cluster',$cluster,'--services',$service)
    if ($result.failures.Count -or $result.services.Count -ne 1) { throw 'Staging ECS service not found.' }
    return $result.services[0]
}
function Get-Target {
    $result = Invoke-Aws @('application-autoscaling','describe-scalable-targets','--service-namespace','ecs','--resource-ids',$resource,'--scalable-dimension','ecs:service:DesiredCount')
    if ($result.ScalableTargets.Count -ne 1) { throw 'Expected one staging autoscaling target.' }
    return $result.ScalableTargets[0]
}
function Wait-For([scriptblock]$Check, [string]$Message, [int]$Minutes = 30) {
    $deadline = (Get-Date).AddMinutes($Minutes)
    do {
        if (& $Check) { return }
        Start-Sleep -Seconds 15
    } while ((Get-Date) -lt $deadline)
    throw "Timed out waiting for $Message. Run status before retrying."
}

$identity = Invoke-Aws @('sts','get-caller-identity')
if ($identity.Account -ne '307158727618') { throw 'Wrong AWS account. Expected the Sunlit Servers staging account 307158727618.' }
$db = Get-Db
$svc = Get-Service
$target = Get-Target
if ($target.MinCapacity -ne 1 -or $target.MaxCapacity -ne 2) { throw 'Unexpected autoscaling limits; review configuration before using this tool.' }
$state = $target.SuspendedState
$allActive = -not $state.DynamicScalingInSuspended -and -not $state.DynamicScalingOutSuspended -and -not $state.ScheduledScalingSuspended
$allPaused = $state.DynamicScalingInSuspended -and $state.DynamicScalingOutSuspended -and $state.ScheduledScalingSuspended
if (-not ($allActive -or $allPaused)) { throw 'Autoscaling is partially suspended; review its existing state before proceeding.' }
if ($Action -eq 'status') {
    Write-Host "Database: $($db.DBInstanceStatus)"
    Write-Host "ECS: desired=$($svc.desiredCount), running=$($svc.runningCount), pending=$($svc.pendingCount)"
    Write-Host "Autoscaling: $(if ($allPaused) {'suspended'} else {'active'})"
    Write-Host 'Redis, load balancer and other resources remain provisioned and can incur charges.'
    exit 0
}
if ($Action -eq 'off') {
    if ($db.DBInstanceStatus -notin @('available','stopped','stopping')) { throw "Database is $($db.DBInstanceStatus); retry when stable." }
    Write-Host 'Suspending staging autoscaling and stopping ECS tasks...'
    $null = Invoke-Aws @('application-autoscaling','register-scalable-target','--service-namespace','ecs','--resource-id',$resource,'--scalable-dimension','ecs:service:DesiredCount','--suspended-state','DynamicScalingInSuspended=true,DynamicScalingOutSuspended=true,ScheduledScalingSuspended=true')
    $null = Invoke-Aws @('ecs','update-service','--cluster',$cluster,'--service',$service,'--desired-count','0')
    Wait-For { $s = Get-Service; $s.runningCount -eq 0 -and $s.pendingCount -eq 0 -and $s.desiredCount -eq 0 } 'ECS tasks to stop'
    if ((Get-Db).DBInstanceStatus -eq 'available') { $null = Invoke-Aws @('rds','stop-db-instance','--db-instance-identifier',$database) }
    Wait-For { (Get-Db).DBInstanceStatus -eq 'stopped' } 'database to stop'
    Write-Host 'Staging backend and database stopped. RDS restarts automatically after seven days.'
} else {
    if ($db.DBInstanceStatus -notin @('available','stopped','starting')) { throw "Database is $($db.DBInstanceStatus); retry when stable." }
    if ($db.DBInstanceStatus -eq 'stopped') { Write-Host 'Starting database...'; $null = Invoke-Aws @('rds','start-db-instance','--db-instance-identifier',$database) }
    Wait-For { (Get-Db).DBInstanceStatus -eq 'available' } 'database to start'
    Write-Host 'Starting ECS and resuming autoscaling...'
    $null = Invoke-Aws @('ecs','update-service','--cluster',$cluster,'--service',$service,'--desired-count','1')
    $null = Invoke-Aws @('application-autoscaling','register-scalable-target','--service-namespace','ecs','--resource-id',$resource,'--scalable-dimension','ecs:service:DesiredCount','--suspended-state','DynamicScalingInSuspended=false,DynamicScalingOutSuspended=false,ScheduledScalingSuspended=false')
    Wait-For { $s = Get-Service; $s.runningCount -ge 1 -and $s.pendingCount -eq 0 } 'ECS task to start'
    Write-Host 'ECS task is running. The application may need a few more minutes to become healthy.'
    Write-Host 'Check: https://staging-api.bthere.site/actuator/health/readiness'
}
