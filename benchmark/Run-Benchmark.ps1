param(
    [ValidateSet('Cold', 'Navigation', 'Profile', 'All')]
    [string]$Scenario = 'All'
)

$ErrorActionPreference = 'Stop'
$target = 'io.github.qiu9011.saltvideo.benchmark'
$testPackage = 'com.salt.video.benchmark'
$runner = "$testPackage/androidx.test.runner.AndroidJUnitRunner"

function Assert-SaltTestDevice {
    $state = & adb -d get-state
    if ($LASTEXITCODE -ne 0 -or $state -ne 'device') { throw 'ADB disconnected. Test stopped.' }
    $model = & adb -d shell getprop ro.product.model
    if ($LASTEXITCODE -ne 0 -or $model -ne 'PLK110') { throw 'Expected a connected PLK110. Test stopped.' }
}

Assert-SaltTestDevice
foreach ($package in @($target, $testPackage)) {
    $installed = & adb -d shell pm path $package
    if ($LASTEXITCODE -ne 0 -or -not ($installed -match '^package:')) { throw "Missing package: $package" }
}

$class = "$testPackage.StartupAndNavigationBenchmark"
$selection = switch ($Scenario) {
    'Cold'       { "$class#coldWithoutProfile,$class#coldWithProfile" }
    'Navigation' { "$class#navigation" }
    'Profile'    { "$testPackage.StartupProfileGenerator" }
    'All'        { $class }
}

Assert-SaltTestDevice
& adb -d shell am instrument -w -e class $selection $runner | Tee-Object -Variable result
if ($LASTEXITCODE -ne 0) { throw 'ADB or instrumentation failed. Test stopped.' }
Assert-SaltTestDevice
if (-not ($result -match 'OK \([1-9][0-9]* tests?\)')) { throw 'No successful test summary. Check the output.' }
