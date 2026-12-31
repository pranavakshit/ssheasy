param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('patch', 'minor', 'major')]
    [string]$Bump
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot

$cargoPath = Join-Path $root 'Cargo.toml'
$cargoText = [System.IO.File]::ReadAllText($cargoPath, [System.Text.Encoding]::UTF8)
if ($cargoText -notmatch '(?m)^version\s*=\s*"(\d+)\.(\d+)\.(\d+)"') {
    throw "Could not find workspace version in $cargoPath"
}
$maj = [int]$Matches[1]
$min = [int]$Matches[2]
$pat = [int]$Matches[3]
$oldVer = "$maj.$min.$pat"

switch ($Bump) {
    'patch' { $pat++ }
    'minor' { $min++; $pat = 0 }
    'major' { $maj++; $min = 0; $pat = 0 }
}
$newVer = "$maj.$min.$pat"

function Read-Utf8([string]$Path) {
    return [System.IO.File]::ReadAllText($Path, [System.Text.Encoding]::UTF8)
}

function Write-Utf8NoBom([string]$Path, [string]$Content) {
    $enc = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($Path, $Content, $enc)
}

function Replace-Once([string]$Path, [string]$Pattern, [string]$Replacement) {
    $text = Read-Utf8 $Path
    $regex = [regex]$Pattern
    $count = $regex.Matches($text).Count
    if ($count -lt 1) {
        throw "Pattern '$Pattern' did not match anything in $Path"
    }
    $updated = $regex.Replace($text, $Replacement)
    Write-Utf8NoBom $Path $updated
}

$rootCargo = Read-Utf8 $cargoPath
if ($rootCargo -notmatch '(?m)^version\s*=\s*"(\d+)\.(\d+)\.(\d+)"') {
    throw "Could not find workspace version in $cargoPath"
}

$gradlePath = Join-Path $root 'android-app\app\build.gradle.kts'
$gradleText = Read-Utf8 $gradlePath
if ($gradleText -notmatch '(?m)versionCode\s*=\s*(\d+)') {
    throw "Could not find versionCode in $gradlePath"
}
$oldCode = [int]$Matches[1]
$newCode = $oldCode + 1

# 1. Cargo workspace version
Replace-Once $cargoPath '(?m)^(version\s*=\s*)"\d+\.\d+\.\d+"' ('${1}"' + $newVer + '"')

# 2. Tauri config
$tauriPath = Join-Path $root 'easyssh-desktop\src-tauri\tauri.conf.json'
Replace-Once $tauriPath '(?m)^(\s*"version"\s*:\s*)"\d+\.\d+\.\d+"' ('${1}"' + $newVer + '"')

# 3. Web/Desktop UI package.json
$pkgPath = Join-Path $root 'easyssh-ui\package.json'
Replace-Once $pkgPath '(?m)^(\s*"version"\s*:\s*)"\d+\.\d+\.\d+"' ('${1}"' + $newVer + '"')

# 4. Web/Desktop UI package-lock.json (top-level & root "" package entry)
$lockPath = Join-Path $root 'easyssh-ui\package-lock.json'
$lockText = Read-Utf8 $lockPath
$lockText = [regex]::Replace($lockText, '(?s)^(\{\s*"name"\s*:\s*"easyssh-ui",\s*"version"\s*:\s*)"\d+\.\d+\.\d+"', ('${1}"' + $newVer + '"'))
$lockText = [regex]::Replace($lockText, '(?s)(""\s*:\s*\{\s*"name"\s*:\s*"easyssh-ui",\s*"version"\s*:\s*)"\d+\.\d+\.\d+"', ('${1}"' + $newVer + '"'))
Write-Utf8NoBom $lockPath $lockText

# 5. Android build.gradle.kts (versionCode + 1 & versionName)
$gradleText = [regex]::Replace($gradleText, '(?m)(versionCode\s*=\s*)\d+', ('${1}' + $newCode))
$gradleText = [regex]::Replace($gradleText, '(?m)(versionName\s*=\s*)"\d+\.\d+\.\d+"', ('${1}"' + $newVer + '"'))
Write-Utf8NoBom $gradlePath $gradleText

# 6. Legal documents (bundled into easyssh-server via include_str!)
foreach ($doc in @('PRIVACY.md', 'EULA.md', 'TERMS.md')) {
    $docPath = Join-Path $root "docs\legal\$doc"
    Replace-Once $docPath '(?m)^(\*\*Product Version:\*\*\s*`)\d+\.\d+\.\d+(`)' ('${1}' + $newVer + '${2}')
}

Write-Host "Bumped EasySSH: $oldVer -> $newVer (Android versionCode: $oldCode -> $newCode)"
