param(
    [string]$OutDir = '',
    [string]$OutputName = 'timidity.exe'
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$repo = (Resolve-Path (Join-Path $root '..\..')).Path
if ([string]::IsNullOrWhiteSpace($OutDir)) {
    $OutDir = Join-Path $repo 'build\timidity-win'
}
if (-not [System.IO.Path]::IsPathRooted($OutDir)) {
    $OutDir = Join-Path $repo $OutDir
}
$OutDir = [System.IO.Path]::GetFullPath($OutDir)
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$gcc = if (-not [string]::IsNullOrWhiteSpace($env:USERPROFILE)) {
    Join-Path $env:USERPROFILE 'scoop\apps\gcc\current\bin\gcc.exe'
} else {
    ''
}
if ([string]::IsNullOrWhiteSpace($gcc) -or -not (Test-Path -LiteralPath $gcc)) {
    $gcc = (Get-Command gcc.exe -ErrorAction SilentlyContinue).Source
}
if ([string]::IsNullOrWhiteSpace($gcc) -or -not (Test-Path -LiteralPath $gcc)) {
    throw 'MinGW-w64 gcc.exe was not found.'
}

$src = Join-Path $repo 'jni\timidity'
$objDir = Join-Path $OutDir 'obj'
New-Item -ItemType Directory -Force -Path $objDir | Out-Null

$includes = @(
    "-I$(Join-Path $root 'include')",
    "-I$root",
    "-I$src",
    "-I$(Join-Path $src 'timidity')",
    "-I$(Join-Path $src 'utils')",
    "-I$(Join-Path $src 'libarc')",
    "-I$(Join-Path $src 'libunimod')",
    "-I$(Join-Path $src 'interface')"
)
$commonFlags = @(
    '-DHAVE_CONFIG_H',
    '-D__W32READDIR__=1',
    '-DSYNTHDECK_CFG_CLI',
    '-O1',
    '-ffp-contract=off',
    '-fno-strict-aliasing',
    '-fno-math-errno',
    '-fno-trapping-math',
    '-Wno-incompatible-pointer-types',
    '-Wno-format-security',
    '-Wno-deprecated-non-prototype',
    '-include',
    (Join-Path $root 'include\synthdeck_win_compat.h')
)

$sources = @(
    'timidity\aiff_a.c', 'timidity\aq.c', 'timidity\au_a.c', 'timidity\audio_cnv.c',
    'timidity\common.c', 'timidity\controls.c', 'timidity\effect.c', 'timidity\filter.c',
    'timidity\freq.c', 'timidity\instrum.c', 'timidity\list_a.c', 'timidity\loadtab.c',
    'timidity\m2m.c', 'timidity\mfi.c', 'timidity\midi_a.c', 'timidity\miditrace.c',
    'timidity\mix.c', 'timidity\mod.c', 'timidity\mod2midi.c', 'timidity\modmid_a.c',
    'timidity\mt19937ar.c', 'timidity\optcode.c', 'timidity\output.c', 'timidity\playmidi.c',
    'timidity\quantity.c', 'timidity\raw_a.c', 'timidity\rcp.c', 'timidity\readmidi.c',
    'timidity\recache.c', 'timidity\resample.c', 'timidity\reverb.c', 'timidity\sbkconv.c',
    'timidity\sffile.c', 'timidity\sfitem.c', 'timidity\smfconv.c', 'timidity\smplfile.c',
    'timidity\sndfont.c', 'timidity\tables.c', 'timidity\timidity.c', 'timidity\version.c',
    'timidity\wave_a.c', 'timidity\wrd_read.c', 'timidity\wrdt.c',
    'interface\dumb_c.c', 'interface\wrdt_dumb.c', 'interface\wrdt_tty.c',
    'interface\wrdt_wcon.c',
    'utils\bitset.c', 'utils\fft4g.c', 'utils\mblock.c', 'utils\memb.c',
    'utils\nkflib.c', 'utils\strtab.c', 'utils\timer.c', 'utils\support.c',
    'libarc\arc.c', 'libarc\arc_lzh.c', 'libarc\arc_mime.c', 'libarc\arc_tar.c',
    'libarc\arc_zip.c', 'libarc\deflate.c', 'libarc\explode.c', 'libarc\inflate.c',
    'libarc\unlzh.c', 'libarc\url.c', 'libarc\url_b64decode.c', 'libarc\url_buff.c',
    'libarc\url_cache.c', 'libarc\url_dir.c', 'libarc\url_file.c',
    'libarc\url_hqxdecode.c', 'libarc\url_inflate.c', 'libarc\url_mem.c',
    'libarc\url_pipe.c', 'libarc\url_qsdecode.c', 'libarc\url_uudecode.c',
    'libunimod\load_669.c', 'libunimod\load_amf.c', 'libunimod\load_dsm.c',
    'libunimod\load_far.c', 'libunimod\load_gdm.c', 'libunimod\load_imf.c',
    'libunimod\load_it.c', 'libunimod\load_m15.c', 'libunimod\load_med.c',
    'libunimod\load_mod.c', 'libunimod\load_mtm.c', 'libunimod\load_okt.c',
    'libunimod\load_s3m.c', 'libunimod\load_stm.c', 'libunimod\load_stx.c',
    'libunimod\load_ult.c', 'libunimod\load_uni.c', 'libunimod\load_xm.c',
    'libunimod\mloader.c', 'libunimod\mlutil.c', 'libunimod\mmsup.c',
    'libunimod\munitrk.c'
)

$objects = [System.Collections.Generic.List[string]]::new()
foreach ($relative in $sources) {
    $source = Join-Path $src $relative
    $object = Join-Path $objDir (($relative -replace '[\\/]', '_') + '.o')
    $flags = @($commonFlags)
    if ($relative -eq 'libarc\url_dir.c') {
        # GCC 15 miscompiles this legacy directory walker at higher optimization levels.
        $flags = @($flags | ForEach-Object { if ($_ -eq '-O1') { '-O0' } else { $_ } })
    }
    & $gcc @flags @includes -c $source -o $object
    if ($LASTEXITCODE -ne 0) {
        throw "Compilation failed: $relative"
    }
    $objects.Add($object)
}

$clientShims = Join-Path $objDir 'client_shims.o'
& $gcc @commonFlags @includes -c (Join-Path $root 'client_shims.c') -o $clientShims
if ($LASTEXITCODE -ne 0) { throw 'Compilation failed: client_shims.c' }
$objects.Add($clientShims)

$output = Join-Path $OutDir $OutputName
& $gcc @objects -static -s -o $output
if ($LASTEXITCODE -ne 0) {
    throw "Linking failed: $output"
}
Write-Output $output
