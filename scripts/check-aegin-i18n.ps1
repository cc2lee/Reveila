[CmdletBinding()]
param(
    [string]$UiPath = "apps/Aegin/src/commonMain/kotlin/com/reveila/aegin/ui",
    [string]$ExcludeFile = "UiText.kt"
)

$ErrorActionPreference = "Stop"

if (-not (Test-Path -Path $UiPath)) {
    Write-Error "UI directory not found: $UiPath"
    exit 1
}

# Patterns that commonly represent user-facing hardcoded literals in Compose
$patterns = @(
    '\bText\s*\(\s*"[^"]*"',
    '\b(title|label|placeholder|supportingText|contentDescription|confirmButtonText|dismissButtonText)\s*=\s*"[^"]*"',
    '\bshowSnackbar\s*\(\s*"[^"]*"'
)
$combinedRegex = [regex]::new(($patterns -join '|'))

$files = Get-ChildItem -Path $UiPath -Filter "*.kt" -Recurse |
    Where-Object { $_.Name -ne $ExcludeFile -and $_.FullName -notmatch '[\\/](i18n|test|commonTest)[\\/]' }

$violations = [System.Collections.Generic.List[object]]::new()

foreach ($file in $files) {
    $lines = Get-Content -Path $file.FullName
    for ($i = 0; $i -lt $lines.Count; $i++) {
        $line = $lines[$i]
        $trimmed = $line.Trim()

        # Skip empty lines, comments, and debug logging
        if ([string]::IsNullOrWhiteSpace($trimmed) -or
            $trimmed.StartsWith("//") -or
            $trimmed.StartsWith("*") -or
            $trimmed -match '\bLog\.(d|i|w|e|v)\s*\(') {
            continue
        }

        if ($combinedRegex.IsMatch($line)) {
            $violations.Add([PSCustomObject]@{
                File = $file.FullName.Replace((Get-Location).Path + [IO.Path]::DirectorySeparatorChar, "")
                Line = $i + 1
                Code = $trimmed
            })
        }
    }
}

if ($violations.Count -gt 0) {
    Write-Host "`n[FAIL] Found $($violations.Count) potential hardcoded UI display string(s):" -ForegroundColor Red
    $violations | Format-Table -AutoSize -Wrap
    Write-Host "Externalize these using apps/Aegin/src/commonMain/kotlin/com/reveila/aegin/ui/i18n/UiText.kt`n" -ForegroundColor Yellow
    exit 1
}

Write-Host "[OK] No hardcoded display strings detected in $UiPath" -ForegroundColor Green
exit 0