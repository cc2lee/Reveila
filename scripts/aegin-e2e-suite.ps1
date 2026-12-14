param(
    [switch]$SkipBuild,
    [switch]$SkipAndroid,
    [switch]$IncludeLiveCanary,
    [string]$DeviceSerial = "emulator-5554",
    [string]$ScreenshotDir = ""
)

$ErrorActionPreference = "Stop"
$RepoRoot = Resolve-Path (Join-Path $PSScriptRoot "..")
Set-Location $RepoRoot

if ([string]::IsNullOrWhiteSpace($ScreenshotDir)) {
    $stamp = Get-Date -Format "yyyyMMdd-HHmmss"
    $ScreenshotDir = Join-Path $RepoRoot "build\qa-reports\$stamp"
}
New-Item -ItemType Directory -Force -Path $ScreenshotDir | Out-Null

$results = @()
$overallFailed = $false

function Add-Result {
    param([string]$Stage, [string]$Status, [string]$Details)
    $script:results += [PSCustomObject]@{
        Stage   = $Stage
        Status  = $Status
        Details = $Details
    }
    if ($Status -eq "FAIL") {
        $script:overallFailed = $true
    }
}

Write-Host "============================================================" -ForegroundColor Cyan
Write-Host "  Aegin End-to-End QA Suite" -ForegroundColor Cyan
Write-Host "  Report & Screenshots: $ScreenshotDir" -ForegroundColor DarkCyan
Write-Host "============================================================" -ForegroundColor Cyan

# ------------------------------------------------------------------
# TIER 1: Deterministic Engine & Regression Scenario Suite (JVM)
# ------------------------------------------------------------------
Write-Host "`n[Tier 1] Running Golden E2E & Core Regression JVM Tests..." -ForegroundColor Yellow
& .\gradlew.bat :reveila:ext:jvmTest `
    --tests "com.reveila.ai.AeginGoldenE2EScenarioTest" `
    --tests "com.reveila.ai.SpaceConversationPersistenceTest" `
    --tests "com.reveila.ai.AgenticFabricGovernanceTest" `
    --tests "com.reveila.tools.tasks.ParallelTaskToolTest" `
    --tests "com.reveila.tools.GenericAndDynamicToolsTest" `
    --no-daemon

if ($LASTEXITCODE -eq 0) {
    Add-Result "Tier 1: Golden JVM Scenarios" "PASS" "All engine, persistence, governance, parallel & tool tests passed"
} else {
    Add-Result "Tier 1: Golden JVM Scenarios" "FAIL" "Gradle jvmTest exited with code $LASTEXITCODE"
}

# ------------------------------------------------------------------
# TIER 2: Optional Live DeepSeek Canary
# ------------------------------------------------------------------
if ($IncludeLiveCanary) {
    Write-Host "`n[Tier 2] Running Live DeepSeek Canary..." -ForegroundColor Yellow
    if ([string]::IsNullOrWhiteSpace($env:DEEPSEEK_API_KEY)) {
        Add-Result "Tier 2: Live DeepSeek Canary" "SKIP" "DEEPSEEK_API_KEY env var not set"
    } else {
        & .\gradlew.bat :reveila:ext:jvmTest `
            --tests "com.reveila.ai.AeginLiveCanaryTest" `
            -Daegin.live.canary=true `
            --no-daemon
        if ($LASTEXITCODE -eq 0) {
            Add-Result "Tier 2: Live DeepSeek Canary" "PASS" "Live DeepSeek invariants passed"
        } else {
            Add-Result "Tier 2: Live DeepSeek Canary" "FAIL" "Canary exited with code $LASTEXITCODE"
        }
    }
} else {
    Add-Result "Tier 2: Live DeepSeek Canary" "SKIP" "Pass -IncludeLiveCanary to run against live DeepSeek API"
}

# ------------------------------------------------------------------
# TIER 3: Android Emulator E2E Smoke & Visual Capture
# ------------------------------------------------------------------
if (-not $SkipAndroid) {
    Write-Host "`n[Tier 3] Running Android Emulator E2E Smoke ($DeviceSerial)..." -ForegroundColor Yellow
    $devicesOut = (& adb devices) -join "`n"
    if ($devicesOut -notmatch "$DeviceSerial\s+device") {
        Add-Result "Tier 3: Android Emulator E2E" "FAIL" "Device $DeviceSerial is not connected/online"
    } else {
        $installOk = $true
        if (-not $SkipBuild) {
            Write-Host "  Building and installing :apps:Aegin:installDebug (--no-daemon)..." -ForegroundColor Gray
            & .\gradlew.bat :apps:Aegin:installDebug --no-daemon
            if ($LASTEXITCODE -ne 0) {
                $installOk = $false
                Add-Result "Tier 3: Android Build & Install" "FAIL" "installDebug failed with exit code $LASTEXITCODE"
            } else {
                Add-Result "Tier 3: Android Build & Install" "PASS" "APK installed on $DeviceSerial"
            }
        } else {
            Add-Result "Tier 3: Android Build & Install" "SKIP" "Skipped via -SkipBuild"
        }

        if ($installOk) {
            # Clear logcat, relaunch cleanly
            & adb -s $DeviceSerial logcat -c
            & adb -s $DeviceSerial shell am force-stop com.reveila.aegin.debug | Out-Null
            & adb -s $DeviceSerial shell monkey -p com.reveila.aegin.debug -c android.intent.category.LAUNCHER 1 | Out-Null
            Start-Sleep -Seconds 4

            # Capture Home Launch Screenshot
            $shot1 = Join-Path $ScreenshotDir "01_home_launch.png"
            & android screen capture --device=$DeviceSerial -o $shot1 | Out-Null

            # Query display size so taps scale cleanly across AVD resolutions
            $wmSize = (& adb -s $DeviceSerial shell wm size) -join " "
            $width = 1440
            $height = 3088
            if ($wmSize -match "(\d+)x(\d+)") {
                $width = [int]$Matches[1]
                $height = [int]$Matches[2]
            }

            # Focus composer text area (~50% x, ~83% y), type a multi-line draft, dismiss IME, tap '+' (~18% x, ~88.5% y)
            $composerX = [int]($width * 0.50)
            $composerY = [int]($height * 0.83)
            $plusX = [int]($width * 0.177)
            $plusY = [int]($height * 0.885)

            & adb -s $DeviceSerial shell input tap $composerX $composerY
            Start-Sleep -Seconds 1
            & adb -s $DeviceSerial shell input text "E2E%ssmoke%stest:%smulti-line%sunified%scomposer%swith%sline-art%smic%sand%suniversal%sattach%smenu."
            Start-Sleep -Seconds 1
            & adb -s $DeviceSerial shell input keyevent 4
            Start-Sleep -Seconds 1
            & adb -s $DeviceSerial shell input tap $plusX $plusY
            Start-Sleep -Seconds 1

            $shot2 = Join-Path $ScreenshotDir "02_composer_and_attach_menu.png"
            & android screen capture --device=$DeviceSerial -o $shot2 | Out-Null

            # Dismiss menu
            & adb -s $DeviceSerial shell input keyevent 4

            # Check logcat for crashes or ANRs in Aegin
            $logDump = (& adb -s $DeviceSerial logcat -d) -join "`n"
            $crashHits = ($logDump -split "`n") | Where-Object {
                $_ -match "FATAL EXCEPTION" -or $_ -match "ANR in com\.reveila\.aegin" -or $_ -match "SIGSEGV.*com\.reveila\.aegin"
            }

            if ($crashHits.Count -gt 0) {
                $crashLog = Join-Path $ScreenshotDir "crash_logcat.txt"
                $crashHits | Out-File -FilePath $crashLog -Encoding utf8
                Add-Result "Tier 3: Android Emulator E2E" "FAIL" "Detected $($crashHits.Count) crash/ANR lines (see $crashLog)"
            } else {
                Add-Result "Tier 3: Android Emulator E2E" "PASS" "Zero crashes/ANRs; screenshots captured in $ScreenshotDir"
            }
        }
    }
} else {
    Add-Result "Tier 3: Android Emulator E2E" "SKIP" "Skipped via -SkipAndroid"
}

Write-Host "`n============================================================" -ForegroundColor Cyan
Write-Host "  Aegin QA Summary" -ForegroundColor Cyan
Write-Host "============================================================" -ForegroundColor Cyan
$results | Format-Table -AutoSize

if ($overallFailed) {
    Write-Error "One or more QA suite stages FAILED."
    exit 1
} else {
    Write-Host "All executed QA stages PASSED." -ForegroundColor Green
    exit 0
}
