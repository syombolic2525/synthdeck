# Assemble the two archives from an explicit source list, outside the working sources.
[CmdletBinding()]
param([string]$OutputDirectory = (Join-Path $PSScriptRoot 'bin\packages'))

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
function New-CfgStudioArchive([string]$Root, [string]$Destination) {
    # Windows PowerShell 5.1's CreateFromDirectory can emit backslashes in ZIP paths.
    $archive = [IO.Compression.ZipFile]::Open($Destination, [IO.Compression.ZipArchiveMode]::Create)
    try {
        foreach ($item in (Get-ChildItem -LiteralPath $Root -Recurse -Force -File | Sort-Object FullName)) {
            $relative = $item.FullName.Substring($Root.Length + 1).Replace('\', '/')
            [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $item.FullName, $relative)
        }
    } finally {
        $archive.Dispose()
    }
}

$version = ([xml](Get-Content -LiteralPath (Join-Path $PSScriptRoot 'CfgStudio.csproj') -Raw)).SelectSingleNode('/Project/PropertyGroup/Version').InnerText.Trim()
$name = "SynthDeck-CFG-Studio-$version"
$parent = New-Item -Path $OutputDirectory -ItemType Directory -Force
$work = New-Item -Path (Join-Path $parent.FullName ("$name-" + (Get-Date -Format 'yyyyMMdd-HHmmss-fff'))) -ItemType Directory
$src = Join-Path $work.FullName 'source'
$proj = New-Item -Path (Join-Path $src 'tools\cfg-studio') -ItemType Directory
$app = Join-Path $work.FullName 'win-x64'
$files = @(
    '.gitignore', 'global.json', 'CfgStudio.csproj', 'README.md', 'Package.ps1', 'SmokeTest.ps1',
    'Acoustics.cs', 'App.xaml', 'App.xaml.cs', 'CfgLevel.cs', 'Config.cs',
    'MainWindow.xaml', 'MainWindow.xaml.cs', 'MeasurementSession.cs', 'PrecisionFit.cs',
    'PublicSamples.cs', 'QuickExport.cs', 'ReferenceMix.cs', 'Render.cs',
    'Sc88Calibration.cs', 'SoundFont.cs'
)
foreach ($file in $files) {
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot $file) -Destination $proj.FullName
}
Copy-Item -LiteralPath (Join-Path $PSScriptRoot '..\..\LICENSE') -Destination $src
$sources = Join-Path $work.FullName "$name-source.zip"
$windows = Join-Path $work.FullName "$name-win-x64.zip"
New-CfgStudioArchive $src $sources

Push-Location -LiteralPath $proj.FullName
try {
    dotnet publish .\CfgStudio.csproj -c Release -r win-x64 --self-contained false -o $app --nologo
    if ($LASTEXITCODE -ne 0) { throw 'Publishing failed.' }
} finally {
    Pop-Location
}
$expected = @('SynthDeck CFG Studio.exe', 'SynthDeck CFG Studio.dll',
              'SynthDeck CFG Studio.deps.json', 'SynthDeck CFG Studio.runtimeconfig.json',
              'LICENSE', 'README.md')
$items = Get-ChildItem -LiteralPath $app -Force
if ((Compare-Object $expected $items.Name) -or ($items | Where-Object PSIsContainer)) {
    throw 'Unexpected publish contents. Inspect the output before packaging.'
}
New-CfgStudioArchive $app $windows
Get-FileHash -Algorithm SHA256 -LiteralPath $sources,$windows
