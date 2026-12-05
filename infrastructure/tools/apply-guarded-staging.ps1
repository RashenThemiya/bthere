param([switch]$VerifyOnly)
# Apply only the reviewed staging scaling change. The Terraform plan is kept in
# a temporary in-container filesystem and removed with the container.
$ErrorActionPreference='Stop'
$aws=Join-Path $env:LOCALAPPDATA 'Programs\Amazon\AWSCLIV2\aws.exe'
$profile='bthere-sunlit';$region='ap-south-1';$cluster='bthere-staging-cluster';$service='bthere-staging-app'
$resource="service/$cluster/$service";$name='bthere-guard-apply-'+[Guid]::NewGuid().ToString('N').Substring(0,8)
$containerStarted=$false
function AwsJson([string[]]$args2) {
    $result=& $aws @args2 --profile $profile --region $region --output json
    if($LASTEXITCODE -ne 0){throw "AWS command failed: $($args2[0..1] -join ' ')"}
    if($result){return ($result|ConvertFrom-Json)}
}
try {
    if((AwsJson @('sts','get-caller-identity')).Account -ne '307158727618'){throw 'Unexpected AWS account'}
    $svc=(AwsJson @('ecs','describe-services','--cluster',$cluster,'--services',$service)).services[0]
    if(!$VerifyOnly -and ($svc.desiredCount -ne 1 -or $svc.runningCount -ne 1)){throw 'Expected one running staging task after the test'}
    $policies=(AwsJson @('application-autoscaling','describe-scaling-policies','--service-namespace','ecs','--resource-id',$resource)).ScalingPolicies
    $cpu=($policies|Where-Object PolicyName -eq 'bthere-staging-cpu').TargetTrackingScalingPolicyConfiguration
    $mem=($policies|Where-Object PolicyName -eq 'bthere-staging-memory').TargetTrackingScalingPolicyConfiguration
    if($cpu.TargetValue -ne 60 -or $mem.TargetValue -ne 70){throw 'Unexpected live target thresholds'}
    $guardExists=@($policies|Where-Object PolicyName -eq 'bthere-staging-idle-scale-in').Count -gt 0
    $alarms=AwsJson @('cloudwatch','describe-alarms','--alarm-names','bthere-staging-idle-scale-in')
    $alarmExists=@($alarms.MetricAlarms).Count -gt 0 -or @($alarms.CompositeAlarms).Count -gt 0 -or @($alarms.LogAlarms).Count -gt 0
    if($VerifyOnly){
        if(!$cpu.DisableScaleIn -or !$mem.DisableScaleIn -or !$guardExists -or !$alarmExists){throw 'Deployed guarded policies not found'}
    }elseif($cpu.DisableScaleIn -or $mem.DisableScaleIn -or $guardExists -or $alarmExists){throw 'Unexpected live baseline policies or existing guard'}
    $task=(AwsJson @('ecs','describe-task-definition','--task-definition',$svc.taskDefinition)).taskDefinition
    $app=$task.containerDefinitions|Where-Object name -eq 'app'
    $secret=($app.secrets|Where-Object name -eq 'DB_URL').valueFrom -replace ':DB_URL::$',''
    $image=($app.image -split ':')[-1]
    $sender=($app.environment|Where-Object name -eq 'AWS_SES_FROM_EMAIL').value
    if($secret -notmatch '^arn:aws:secretsmanager:ap-south-1:307158727618:secret:' -or !$image -or !$sender){throw 'Could not derive live staging variables'}
    $raw=& $aws configure export-credentials --profile $profile --format process
    if($LASTEXITCODE -ne 0){throw 'Could not export temporary credentials'}
    $creds=$raw|ConvertFrom-Json
    if([DateTimeOffset]$creds.Expiration -lt [DateTimeOffset]::UtcNow.AddMinutes(5)){throw 'Temporary credentials expire too soon for a safe plan'}
    Add-Type -AssemblyName System.Security
    $cachePath=Join-Path $env:TEMP 'bthere-staging-real-plan-20261205-154440\cache-token.dpapi'
    $bytes=[Security.Cryptography.ProtectedData]::Unprotect([IO.File]::ReadAllBytes($cachePath),$null,[Security.Cryptography.DataProtectionScope]::CurrentUser)
    try {$cache=[Text.Encoding]::UTF8.GetString($bytes)} finally {[Array]::Clear($bytes,0,$bytes.Length)}
    if($cache -notmatch '^[A-Za-z0-9]{32,128}$'){throw 'Stored cache input has an invalid format'}
    $env:AWS_ACCESS_KEY_ID=$creds.AccessKeyId;$env:AWS_SECRET_ACCESS_KEY=$creds.SecretAccessKey;$env:AWS_SESSION_TOKEN=$creds.SessionToken
    $env:AWS_REGION=$region;$env:AWS_DEFAULT_REGION=$region
    $env:TF_VAR_application_secret_arn=$secret;$env:TF_VAR_image_tag=$image;$env:TF_VAR_ses_from_email=$sender
    $env:TF_VAR_ses_identity_arn='arn:aws:ses:ap-south-1:307158727618:identity/bthere.site'
    $env:TF_VAR_cache_auth_token=$cache;$env:TF_VAR_enable_guarded_scale_in='true'
    $mount=(Resolve-Path 'infrastructure').Path+':/workspace'
    $cid=docker run -d --rm --name $name --tmpfs /run-plan:rw,noexec,nosuid,size=128m -v $mount -w /workspace `
        -e AWS_ACCESS_KEY_ID -e AWS_SECRET_ACCESS_KEY -e AWS_SESSION_TOKEN -e AWS_REGION -e AWS_DEFAULT_REGION `
        -e TF_VAR_application_secret_arn -e TF_VAR_image_tag -e TF_VAR_ses_from_email -e TF_VAR_ses_identity_arn `
        -e TF_VAR_cache_auth_token -e TF_VAR_enable_guarded_scale_in --entrypoint /bin/sh hashicorp/terraform:1.12.2 -c 'while :; do sleep 60; done'
    if($LASTEXITCODE -ne 0){throw 'Could not start isolated Terraform plan container'}
    $containerStarted=$true
    Write-Output 'Preparing and reviewing a fresh Terraform plan'
    $ErrorActionPreference='Continue'
    $details=docker exec $name terraform plan '-input=false' '-lock-timeout=5m' '-var-file=staging.tfvars' '-out=/run-plan/staging.plan' '-no-color' '-detailed-exitcode' 2>&1
    $planExit=$LASTEXITCODE
    $ErrorActionPreference='Stop'
    if($VerifyOnly){
        if($planExit -eq 0){Write-Output 'TERRAFORM_NO_CHANGES';return}
        throw "Terraform verification found changes or failed; exit code $planExit"
    }
    if($planExit -ne 2){
        $safe=($details|Out-String).Replace($cache,'[REDACTED]').Replace($creds.SecretAccessKey,'[REDACTED]').Replace($creds.SessionToken,'[REDACTED]')
        ($safe -split "`n" | Select-Object -Last 25)|Write-Output
        throw "Expected a four-resource change plan; terraform exit code $planExit"
    }
    $rawPlan=docker exec $name terraform show -json /run-plan/staging.plan
    if($LASTEXITCODE -ne 0){throw 'Unable to inspect Terraform plan'}
    $plan=$rawPlan|ConvertFrom-Json;$rawPlan=$null
    $changed=@($plan.resource_changes|Where-Object {$_.mode -eq 'managed' -and ($_.change.actions -join ',') -ne 'no-op'})
    $expected=@{
        'aws_appautoscaling_policy.app["CPU"]'='update';
        'aws_appautoscaling_policy.app["Memory"]'='update';
        'aws_appautoscaling_policy.idle_scale_in[0]'='create';
        'aws_cloudwatch_metric_alarm.idle_scale_in[0]'='create'
    }
    foreach($item in $changed){$action=$item.change.actions -join ',';Write-Output "$($item.address): $action";if(!$expected.ContainsKey($item.address) -or $expected[$item.address] -ne $action){throw 'Terraform plan contains an unrelated or destructive change'}}
    if($changed.Count -ne $expected.Count){throw 'Terraform plan differs from expected resource count'}
    foreach($entry in @(@('CPU',60),@('Memory',70))){
        $address='aws_appautoscaling_policy.app["'+$entry[0]+'"]'
        $change=($changed|Where-Object address -eq $address).change
        $before=$change.before.target_tracking_scaling_policy_configuration[0]
        $after=$change.after.target_tracking_scaling_policy_configuration[0]
        if($before.target_value -ne $entry[1] -or $after.target_value -ne $entry[1] -or $before.disable_scale_in -or !$after.disable_scale_in){throw "Unexpected $($entry[0]) policy change"}
        $before.disable_scale_in=$true
        if(($before|ConvertTo-Json -Depth 40 -Compress) -ne ($after|ConvertTo-Json -Depth 40 -Compress)){throw "Unexpected extra changes in $($entry[0]) tracking configuration"}
    }
    $alarm=($changed|Where-Object address -eq 'aws_cloudwatch_metric_alarm.idle_scale_in[0]').change.after
    $expr=($alarm.metric_query|Where-Object id -eq 'e1').expression
    if($alarm.evaluation_periods -ne 15 -or $alarm.datapoints_to_alarm -ne 15 -or $alarm.threshold -ne 1 -or $expr -ne 'IF(m1, IF(m2, IF(m3 >= 2, IF((m1 < 20) AND (m2 < 40), 1, 0), 0)))'){throw 'Unexpected guard alarm configuration'}
    Write-Output 'Plan contains exactly the expected guarded-scaling changes; applying'
    $ErrorActionPreference='Continue'
    $output=docker exec $name terraform apply -input=false -no-color /run-plan/staging.plan 2>&1
    $applyExit=$LASTEXITCODE
    $ErrorActionPreference='Stop'
    if($applyExit -ne 0){throw 'Terraform apply failed; inspect live resources and state'}
    $output|Where-Object {$_ -match 'Apply complete!'}|Write-Output
    Write-Output 'GUARDED_STAGING_TERRAFORM_APPLY_SUCCESS'
} finally {
    if($containerStarted){docker rm -f $name 2>$null|Out-Null}
    Remove-Item Env:AWS_ACCESS_KEY_ID,Env:AWS_SECRET_ACCESS_KEY,Env:AWS_SESSION_TOKEN,Env:AWS_REGION,Env:AWS_DEFAULT_REGION,Env:TF_VAR_application_secret_arn,Env:TF_VAR_image_tag,Env:TF_VAR_ses_from_email,Env:TF_VAR_ses_identity_arn,Env:TF_VAR_cache_auth_token,Env:TF_VAR_enable_guarded_scale_in -ErrorAction SilentlyContinue
    $cache=$null;$creds=$null;$raw=$null;$details=$null;$plan=$null
}
