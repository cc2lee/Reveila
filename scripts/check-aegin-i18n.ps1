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

# ---------------------------------------------------------------------------
# Display-text heuristics
# ---------------------------------------------------------------------------

# A literal only counts as user-facing copy when it reads like prose:
#  - contains at least two ASCII letters (skips symbol/glyph icons such as glyph marks)
#  - is not a URL or a file-name placeholder
#  - is not a bare brand identifier ("Aegin", "Aegis", "Reveila" stay identical in every locale)
function Test-DisplayLiteral {
    param([AllowNull()][string]$Literal)
    if ([string]::IsNullOrWhiteSpace($Literal)) { return $false }
    $value = $Literal.Trim()
    if ($value -notmatch '[A-Za-z]{2,}') { return $false }
    if ($value -match '^(?:https?://|www\.)') { return $false }
    if ($value -match '^[A-Za-z0-9_.-]+\.(?:json|gguf|kt|md|txt|png|jpe?g|svg|webp|xml|ya?ml|html?)$') { return $false }
    if ($value -match '^(?:Aegin|Aegis|Reveila)$') { return $false }
    return $true
}

# A template that already pipes through the string catalog is localized, not hardcoded.
function Test-AlreadyLocalizedTemplate {
    param([AllowNull()][string]$Literal)
    if ([string]::IsNullOrWhiteSpace($Literal)) { return $false }
    return ($Literal -match '\$\{[^}]*\b(?:uiText|uiTextFor|uiTextFormat|uiTextFormatFor|strings\.)')
}

# Compose animation / tooling labels are single identifiers (e.g. label = "waiting_pulse"),
# never sentences. Real display labels contain whitespace between words.
function Test-IdentifierOnly {
    param([AllowNull()][string]$Literal)
    if ([string]::IsNullOrWhiteSpace($Literal)) { return $false }
    $value = $Literal.Trim()
    return ($value -notmatch '\s' -and $value -match '^[A-Za-z][A-Za-z0-9_.-]*$')
}

# ---------------------------------------------------------------------------
# Patterns for displayed text in Jetpack Compose sources
# ---------------------------------------------------------------------------

# 1. Direct displayed text: Text("...")
$textCallRegex = [regex]::new('(?<![\w])Text\s*\(\s*"((?:[^"\\]|\\.)*)"')

# 2. Display-parameter assignments: title = "...", placeholder = "...", contentDescription = "...", etc.
$paramAssignRegex = [regex]::new('\b(title|subtitle|description|placeholder|supportingText|contentDescription|confirmButtonText|dismissButtonText|emptyText|hintText|messageText)\s*=\s*"((?:[^"\\]|\\.)*)"')

# 3. Snackbars: showSnackbar("...")
$snackbarRegex = [regex]::new('\bshowSnackbar\s*\(\s*"((?:[^"\\]|\\.)*)"')

# 4. label = "..." is ambiguous: Compose animation APIs use it for identifiers.
#    Only report it when the value reads like a sentence (see Test-IdentifierOnly).
$labelAssignRegex = [regex]::new('\blabel\s*=\s*"((?:[^"\\]|\\.)*)"')

$files = Get-ChildItem -Path $UiPath -Filter "*.kt" -Recurse |
    Where-Object {
        $_.Name -ne $ExcludeFile -and
        $_.FullName -notmatch '[\\/](i18n|test|commonTest)[\\/]'
    }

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

        $isViolation = $false

        # Text("...")
        foreach ($m in $textCallRegex.Matches($line)) {
            $literal = $m.Groups[1].Value
            if (-not (Test-DisplayLiteral $literal)) { continue }
            if (Test-AlreadyLocalizedTemplate $literal) { continue }
            $isViolation = $true
            break
        }

        # showSnackbar("...")
        if (-not $isViolation) {
            foreach ($m in $snackbarRegex.Matches($line)) {
                $literal = $m.Groups[1].Value
                if (-not (Test-DisplayLiteral $literal)) { continue }
                if (Test-AlreadyLocalizedTemplate $literal) { continue }
                $isViolation = $true
                break
            }
        }

        # title = "...", placeholder = "...", contentDescription = "...", ...
        if (-not $isViolation) {
            foreach ($m in $paramAssignRegex.Matches($line)) {
                $prefix = $line.Substring(0, $m.Index)
                # Local variables such as `var title = "..."` are not Compose display parameters.
                if ($prefix -match '\b(?:val|var)\s+\w*\s*$') { continue }
                $literal = $m.Groups[2].Value
                if (-not (Test-DisplayLiteral $literal)) { continue }
                if (Test-AlreadyLocalizedTemplate $literal) { continue }
                $isViolation = $true
                break
            }
        }

        # label = "..." (sentences only; animation identifiers are ignored)
        if (-not $isViolation) {
            foreach ($m in $labelAssignRegex.Matches($line)) {
                $literal = $m.Groups[1].Value
                if (-not (Test-DisplayLiteral $literal)) { continue }
                if (Test-AlreadyLocalizedTemplate $literal) { continue }
                if (Test-IdentifierOnly $literal) { continue }
                $isViolation = $true
                break
            }
        }

        if ($isViolation) {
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
