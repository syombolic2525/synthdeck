param(
    [string]$OutDir = '',
    [string[]]$Abis = @('arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64'),
    [switch]$InstallToApp
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$repo = (Resolve-Path (Join-Path $root '..\..')).Path
if ([string]::IsNullOrWhiteSpace($OutDir)) {
    $OutDir = Join-Path $repo 'build\timidity-cli'
}
if (-not [System.IO.Path]::IsPathRooted($OutDir)) {
    $OutDir = Join-Path $repo $OutDir
}
$OutDir = [System.IO.Path]::GetFullPath($OutDir)
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$preferredNdkVersion = '29.0.14033849'
$ndkCandidates = New-Object System.Collections.Generic.List[string]
foreach ($direct in @($env:ANDROID_NDK_HOME, $env:ANDROID_NDK_ROOT)) {
    if (-not [string]::IsNullOrWhiteSpace($direct)) {
        $ndkCandidates.Add($direct)
    }
}
$sdkRoots = New-Object System.Collections.Generic.List[string]
foreach ($sdkRoot in @(
    $env:ANDROID_HOME,
    $env:ANDROID_SDK_ROOT,
    $(if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) { Join-Path $env:LOCALAPPDATA 'Android\Sdk' } else { $null })
)) {
    if (-not [string]::IsNullOrWhiteSpace($sdkRoot) -and -not $sdkRoots.Contains($sdkRoot)) {
        $sdkRoots.Add($sdkRoot)
    }
}
foreach ($sdkRoot in $sdkRoots) {
    $ndkCandidates.Add((Join-Path $sdkRoot "ndk\$preferredNdkVersion"))
}
$ndkHome = $null
foreach ($candidate in $ndkCandidates) {
    if (Test-Path -LiteralPath (Join-Path $candidate 'ndk-build.cmd')) {
        $ndkHome = $candidate
        break
    }
}
if (-not $ndkHome) {
    $installed = @()
    foreach ($sdkRoot in $sdkRoots) {
        $ndkDir = Join-Path $sdkRoot 'ndk'
        if (Test-Path -LiteralPath $ndkDir) {
            $installed += Get-ChildItem -LiteralPath $ndkDir -Directory | Where-Object {
                Test-Path -LiteralPath (Join-Path $_.FullName 'ndk-build.cmd')
            }
        }
    }
    $newest = $installed | Sort-Object {
        $v = $null
        if ([version]::TryParse($_.Name, [ref]$v)) { $v } else { [version]'0.0' }
    }, Name -Descending | Select-Object -First 1
    if ($newest) {
        $ndkHome = $newest.FullName
    }
}
if (-not $ndkHome) {
    throw "Android NDK containing ndk-build.cmd not found. Checked ANDROID_NDK_HOME, ANDROID_NDK_ROOT, and ndk directories under: $($sdkRoots -join ', ')"
}
$ndkBuild = Join-Path $ndkHome 'ndk-build.cmd'

$qualityRoot = Join-Path $repo 'jni\timidity'
if (-not (Test-Path -LiteralPath (Join-Path $qualityRoot 'timidity\effect.c'))) {
    throw "SynthDeck TiMidity quality source not found at $qualityRoot"
}

$projectDir = Join-Path $OutDir 'project'
$projectDirFull = [System.IO.Path]::GetFullPath($projectDir)
if (-not $projectDirFull.StartsWith($OutDir.TrimEnd('\', '/') + [System.IO.Path]::DirectorySeparatorChar, [System.StringComparison]::OrdinalIgnoreCase)) {
    throw "Refusing to replace project directory outside output directory: $projectDirFull"
}
if (Test-Path -LiteralPath $projectDirFull) {
    Remove-Item -LiteralPath $projectDirFull -Recurse -Force
}
$source = Join-Path $projectDirFull 'src'
New-Item -ItemType Directory -Force -Path $source | Out-Null
Get-ChildItem -LiteralPath $qualityRoot | ForEach-Object {
    Copy-Item -LiteralPath $_.FullName -Destination $source -Recurse -Force
}
Copy-Item -LiteralPath (Join-Path $repo 'jni\peak_limiter.h') -Destination (Join-Path $projectDirFull 'peak_limiter.h') -Force
Copy-Item -LiteralPath (Join-Path $repo 'jni\pitch_kernel.h') -Destination (Join-Path $projectDirFull 'pitch_kernel.h') -Force
# Kept out of the app's NDK build: jni/Android.mk includes every subdirectory
# named Android.mk, and this CLI needs the sources staged into the build tree.
Copy-Item -LiteralPath (Join-Path $root 'Android.cli.mk') -Destination (Join-Path $projectDir 'Android.mk') -Force

$objOut = Join-Path $OutDir 'obj'
$libsOut = Join-Path $OutDir 'libs'
$argsList = @(
    "NDK_PROJECT_PATH=$projectDir",
    "APP_BUILD_SCRIPT=$(Join-Path $projectDir 'Android.mk')",
    "APP_ABI=$($Abis -join ',')",
    'APP_PLATFORM=android-24',
    'APP_OPTIM=release',
    'APP_CFLAGS=-D_FILE_OFFSET_BITS=64',
    'APP_LDFLAGS=-Wl,-z,max-page-size=16384',
    "NDK_OUT=$objOut",
    "NDK_LIBS_OUT=$libsOut"
)
Push-Location $projectDir
$savedErrorAction = $ErrorActionPreference
try {
    # ndk-build writes compiler warnings to stderr. Windows PowerShell 5 turns
    # those into terminating errors when ErrorActionPreference is Stop.
    $ErrorActionPreference = 'Continue'
    & $ndkBuild @argsList
    $ndkExit = $LASTEXITCODE
} finally {
    $ErrorActionPreference = $savedErrorAction
    Pop-Location
}
if ($ndkExit -ne 0) { throw 'ndk-build failed for the stock TiMidity++ CLI' }

foreach ($abi in $Abis) {
    $built = Join-Path $libsOut "$abi\stocktimiditycli"
    if (-not (Test-Path -LiteralPath $built)) { throw "Built executable missing: $built" }
    if ($InstallToApp) {
        $destDir = Join-Path $repo "app\src\main\jniLibs\$abi"
        New-Item -ItemType Directory -Force -Path $destDir | Out-Null
        Copy-Item -LiteralPath $built -Destination (Join-Path $destDir 'libtimiditycli.so') -Force
    }
}
Write-Output "Built stock TiMidity++ CLI for: $($Abis -join ', ')"
