# Read-only CloudWatch metric-math boundary and missing-input checks for the
# expression defined by Terraform. No synthetic metrics are published.
$ErrorActionPreference='Stop'
$aws=Join-Path $env:LOCALAPPDATA 'Programs\Amazon\AWSCLIV2\aws.exe'
$source=Get-Content -Raw -LiteralPath (Join-Path $PSScriptRoot '..\compute.tf')
$matches=[regex]::Matches($source,'(?m)^\s*expression\s*=\s*"([^"]+)"')
if($matches.Count -ne 1){throw 'Expected one guard expression in compute.tf'}
$expression=$matches[0].Groups[1].Value
$cases=@(
    @{id='safe';cpu='19';mem='39';hosts='2';expected=1},
    @{id='cpu_limit';cpu='20';mem='39';hosts='2';expected=0},
    @{id='memory_limit';cpu='19';mem='40';hosts='2';expected=0},
    @{id='one_healthy';cpu='19';mem='39';hosts='1';expected=0},
    @{id='zero_cpu';cpu='0';mem='39';hosts='2';expected=0},
    @{id='zero_memory';cpu='19';mem='0';hosts='2';expected=0},
    @{id='missing_cpu';cpu='absent';mem='39';hosts='2';expected=0},
    @{id='missing_memory';cpu='19';mem='absent';hosts='2';expected=0},
    @{id='missing_health';cpu='19';mem='39';hosts='absent';expected=0},
    @{id='all_missing';cpu='absent';mem='absent';hosts='absent';expected=0}
)
$queries=@(@{Id='absent';ReturnData=$false;MetricStat=@{
    Metric=@{Namespace='BThere/NoDataSafetyCheck';MetricName='IntentionallyAbsent'};Period=60;Stat='Average'
}})
foreach($c in $cases){
    $caseExpression=$expression
    foreach($pair in @(@('m1',$c.cpu),@('m2',$c.mem),@('m3',$c.hosts))){
        $replacement=if($pair[1] -eq 'absent'){'absent'}else{"TIME_SERIES($($pair[1]))"}
        $caseExpression=[regex]::Replace($caseExpression,"\b$($pair[0])\b",$replacement)
    }
    $queries+=@{Id=$c.id;Expression=$caseExpression;Period=60;ReturnData=$true}
}
$path=Join-Path $env:TEMP ('bthere-guard-math-'+[Guid]::NewGuid().ToString('N')+'.json')
try {
    [IO.File]::WriteAllText($path,($queries|ConvertTo-Json -Depth 20),[Text.UTF8Encoding]::new($false))
    $end=[DateTimeOffset]::UtcNow;$start=$end.AddMinutes(-5)
    $out=& $aws cloudwatch get-metric-data --profile bthere-sunlit --region ap-south-1 --metric-data-queries "file://$path" --start-time $start.ToString('o') --end-time $end.ToString('o') --output json
    if($LASTEXITCODE -ne 0){throw 'CloudWatch metric-math request failed'}
    $results=($out|ConvertFrom-Json).MetricDataResults
    foreach($case in $cases){
        $result=$results|Where-Object Id -eq $case.id
        if(!$result -or $result.StatusCode -ne 'Complete'){throw "Missing or incomplete result: $($case.id)"}
        $values=@($result.Values)
        if($case.expected -eq 1 -and ($values.Count -eq 0 -or @($values|Where-Object {$_ -ne 1}).Count -gt 0)){throw "Expected guard trigger: $($case.id)"}
        if($case.expected -eq 0 -and @($values|Where-Object {$_ -ne 0}).Count -gt 0){throw "Unexpected guard trigger: $($case.id)"}
    }
    Write-Output "GUARD_METRIC_CHECKS_PASSED=$($cases.Count)"
} finally {
    Remove-Item -LiteralPath $path -ErrorAction SilentlyContinue
}
