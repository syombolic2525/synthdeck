# Requires a local, trusted TiMidity++ installation and TimGM6mb.sf2. No downloads.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Engine,
    [string]$Font = (Join-Path $PSScriptRoot '..\..\app\src\main\assets\TimGM6mb.sf2'),
    [string]$AppDirectory = (Join-Path $PSScriptRoot 'publish')
)

$ErrorActionPreference = 'Stop'
$dll = (Get-Item -LiteralPath (Join-Path $AppDirectory 'SynthDeck CFG Studio.dll')).FullName
$renderer = (Get-Item -LiteralPath $Engine).FullName
$sample = Get-Item -LiteralPath $Font
$work = New-Item -Path (Join-Path $PSScriptRoot ('bin\smoke-' + [Guid]::NewGuid().ToString('N'))) -ItemType Directory
Copy-Item -LiteralPath $sample.FullName -Destination (Join-Path $work.FullName 'TimGM6mb.sf2')
Push-Location -LiteralPath $work.FullName
try {
    @(
        'bank 0'
        '0 %font "TimGM6mb.sf2" 0 0 amp=0'
        'drumset 0'
        '35 %font "TimGM6mb.sf2" 128 0 35 amp=7'
        'drumset 1'
        '35 %font "TimGM6mb.sf2" 128 0 35 amp=7'
    ) | Set-Content -LiteralPath '.\input.cfg' -Encoding ASCII
    $original = (Get-FileHash -LiteralPath '.\input.cfg').Hash
    $argsForRun = @('--batch', '--engine', $renderer, '--input', 'input.cfg', '--precise', '--out', 'result.cfg', '--report', 'run.json')
    dotnet $dll @argsForRun
    if ($LASTEXITCODE -ne 0) { throw "Export failed. Inspect $($work.FullName)\run.json.error.txt" }
    $lines = Get-Content -LiteralPath '.\result.cfg'
    $drums = @($lines | Where-Object { $_ -match '^35 ' })
    $report = Get-Content -Raw -Encoding UTF8 -LiteralPath '.\run.json' | ConvertFrom-Json
    $muted = @($lines | Where-Object { $_ -match '^0 %font ' })
    if ($report.Measured -ne 2 -or $drums.Count -ne 2 -or $drums[0] -ne $drums[1] -or
        $drums[0] -notmatch 'amp=[1-9]\d*\s*$' -or $muted.Count -ne 1 -or $muted[0] -notmatch 'amp=0\s*$') {
        throw 'Muted instrument or shared drum mapping was not preserved.'
    }
    $saved = (Get-FileHash -LiteralPath '.\result.cfg').Hash
    dotnet $dll @argsForRun
    if ($LASTEXITCODE -eq 0 -or (Get-FileHash -LiteralPath '.\result.cfg').Hash -ne $saved -or
        (Get-FileHash -LiteralPath '.\input.cfg').Hash -ne $original) {
        throw 'Existing file protection failed.'
    }
    Write-Output 'PASS: mute, shared drum, original and existing output protection'
    Pop-Location
    Remove-Item -LiteralPath $work.FullName -Recurse -Force -ErrorAction SilentlyContinue
} finally {
    if ((Get-Location).Path -eq $work.FullName) { Pop-Location }
}
