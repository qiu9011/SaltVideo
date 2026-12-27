$ErrorActionPreference = 'Stop'
$target = 'io.github.qiu9011.saltvideo.benchmark'
$component = "$target/com.salt.video.MainActivity"

function Invoke-SaltAdb([string]$Command) {
    $output = & adb -d shell $Command
    if ($LASTEXITCODE -ne 0) { throw 'ADB command failed or USB disconnected. Stopping.' }
    return $output
}

function Assert-SaltPhone {
    $state = & adb -d get-state
    if ($LASTEXITCODE -ne 0 -or $state -ne 'device') { throw 'ADB disconnected. Stopping.' }
    if ((Invoke-SaltAdb 'getprop ro.product.model') -ne 'PLK110') { throw 'Expected PLK110.' }
}

function Assert-SaltWindow {
    Assert-SaltPhone
    $window = @(Invoke-SaltAdb "dumpsys window | grep -E 'mCurrentFocus=|cur=[0-9]+x[0-9]+|mDisplayFrames=DisplayFrames'")
    $focus = @($window -match 'mCurrentFocus=')
    if ($focus.Count -ne 1 -or $focus[0] -notmatch [regex]::Escape($component)) {
        throw 'Benchmark activity is not focused. Stopping.'
    }
    if (-not ($window -match '\bcur=1272x2772\b|DisplayFrames w=1272 h=2772\b')) {
        throw 'Expected portrait 1272x2772. Stopping.'
    }
}

function Get-SaltFrames {
    $dump = Invoke-SaltAdb "dumpsys gfxinfo $target framestats"
    $header = $null
    foreach ($line in $dump) {
        if ($line -match '^Flags,') {
            $header = $line.TrimEnd(',').Split(',')
            $vsync = [array]::IndexOf($header, 'IntendedVsync')
            $end = [array]::IndexOf($header, 'FrameCompleted')
            if ($vsync -lt 0 -or $end -lt 0) { throw 'Unknown framestats format.' }
        } elseif ($header -and $line -match '^0,') {
            $row = $line.Split(',')
            $startNs = [long]$row[$vsync]
            $endNs = [long]$row[$end]
            if ($startNs -gt 0 -and $endNs -gt $startNs -and $endNs -lt [long]::MaxValue) {
                [pscustomobject]@{ StartNs = $startNs; Ms = ($endNs - $startNs) / 1e6 }
            }
        }
    }
    if (-not $header) { throw 'No framestats header.' }
}

function Get-SaltPercentile($Sorted, $Percent) {
    [math]::Round($Sorted[[int][math]::Ceiling($Sorted.Count * $Percent / 100) - 1], 2)
}

Assert-SaltPhone
if (-not ((Invoke-SaltAdb "pm path $target") -match '^package:')) { throw 'Benchmark APK missing.' }
$cold = foreach ($round in 1..5) {
    Assert-SaltPhone
    $launch = @(Invoke-SaltAdb "am start -S -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $component")
    if (-not ($launch -match '^Status:\s+ok\s*$') -or -not ($launch -match '^LaunchState:\s+COLD\s*$')) {
        throw 'Cold launch not confirmed.'
    }
    $time = @($launch -match '^TotalTime:\s+\d+\s*$')
    if ($time.Count -ne 1) { throw 'Missing TotalTime.' }
    Start-Sleep -Milliseconds 1200
    Assert-SaltWindow
    [int]($time[0] -replace '^TotalTime:\s+', '')
}
Write-Output "Cold TotalTime ms: $($cold -join ', '); median: $(($cold | Sort-Object)[2])"

$labels = @('Collections', 'Network', 'Settings', 'Library')
$coordinates = @(495, 780, 1056, 215)
$all = @()
foreach ($i in 0..3) {
    $before = @(Get-SaltFrames | Sort-Object StartNs)
    if (-not $before.Count) { throw 'Missing pre-tap frames.' }
    Assert-SaltWindow
    Invoke-SaltAdb "input tap $($coordinates[$i]) 2635"
    Start-Sleep -Milliseconds 1000
    Assert-SaltWindow
    $sample = @(Get-SaltFrames | Where-Object { $_.StartNs -gt $before[-1].StartNs } |
        Select-Object -ExpandProperty Ms | Sort-Object)
    if (-not $sample.Count) { throw "No new frames for $($labels[$i])." }
    $all += $sample
    Write-Output "$($labels[$i]): n=$($sample.Count), P50=$(Get-SaltPercentile $sample 50), P95=$(Get-SaltPercentile $sample 95), P99=$(Get-SaltPercentile $sample 99) ms"
}
$all = @($all | Sort-Object)
Write-Output "Overall: n=$($all.Count), P50=$(Get-SaltPercentile $all 50), P95=$(Get-SaltPercentile $all 95), P99=$(Get-SaltPercentile $all 99) ms"
Assert-SaltPhone
