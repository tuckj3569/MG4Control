<#
.SYNOPSIS
  Composite AgX RGBA 3D MG4 frames over exact sRGB #0B0E14/#F2F5FA backdrop with untouched sRGB
  RHD Cabin & Steering Wheel holds, and encode to AAOS 9 hardware-decoded H.264 MP4.
#>
param(
    [Parameter(Mandatory = $true)][string]$FramesDir,
    [Parameter(Mandatory = $true)][string]$OutMp4,
    [Parameter(Mandatory = $true)][ValidateSet("dark", "light")][string]$Theme,
    [int]$Fps = 30,
    [int]$Crf = 19,
    [switch]$MakeGif
)

$ErrorActionPreference = "Stop"
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$ffmpeg = Join-Path $PSScriptRoot ".bin\ffmpeg\ffmpeg-master-latest-win64-gpl\bin\ffmpeg.exe"
if (-not (Test-Path $ffmpeg)) {
    throw "ffmpeg.exe not found at $ffmpeg"
}

$outParent = Split-Path -Parent $OutMp4
if ($outParent) {
    New-Item -ItemType Directory -Force -Path $outParent | Out-Null
}

$bgHex = if ($Theme -eq "light") { "0xF2F5FA" } else { "0x0B0E14" }
$resDir = Join-Path $repoRoot "app\src\main\res\drawable-nodpi"
$v3Dir = Join-Path $repoRoot "app\src\main\assets\v3\volcano_orange_nfz"
$cabinImg = Join-Path $v3Dir ($(if ($Theme -eq "light") { "cabin_top_light.webp" } else { "cabin_top_dark.webp" }))
if (-not (Test-Path $cabinImg)) {
    $cabinImg = Join-Path $PSScriptRoot "frames_v3\cabin_top_${Theme}.png"
}
$wheelRgba = Join-Path $PSScriptRoot "assets\wheel_${Theme}_rgba.png"
if (-not (Test-Path $wheelRgba)) {
    $wheelRgba = Join-Path $resDir ($(if ($Theme -eq "light") { "mg4_wheel_light.webp" } else { "mg4_wheel_dark.webp" }))
}

$inputPattern = Join-Path $FramesDir "frame_%04d.png"

# Exact sRGB compositing filtergraph:
# - [bg] exact #0B0E14 / #F2F5FA
# - [0:v] AgX RGBA 3D car overlaid cleanly onto [bg] -> [v3d]
# - [1:v] RHD Cabin full-screen (1920x720 crop), fades in 4.53s..5.00s, holds 5.00s..6.00s, fades out 6.00s..6.80s
# - [2:v] Feathered Steering Wheel centered over exact [bg], fades in 6.10s..6.80s, holds 6.80s..7.70s, fades out 7.70s..8.23s
$filterComplex = @"
color=c=${bgHex}:s=1920x720:r=${Fps}:d=10[bg];
color=c=${bgHex}:s=1920x720:r=${Fps}:d=10[bgw];
[bg][0:v]overlay=shortest=1:format=auto[v3d];
[1:v]scale=1920:720:force_original_aspect_ratio=increase,crop=1920:720,format=rgba,
  fade=t=in:st=4.533:d=0.467:alpha=1,
  fade=t=out:st=6.100:d=0.600:alpha=1[cabin];
[2:v]scale=1920:720:force_original_aspect_ratio=decrease,format=rgba[wfit];
[bgw][wfit]overlay=(W-w)/2:(H-h)/2:shortest=1:format=auto,format=rgba,
  fade=t=in:st=6.100:d=0.667:alpha=1,
  fade=t=out:st=7.700:d=0.533:alpha=1[wheel];
[v3d][cabin]overlay=shortest=1:format=auto[v1];
[v1][wheel]overlay=shortest=1:format=auto,format=yuv420p[vout]
"@ -replace "`r?`n", ""

& $ffmpeg -y -hide_banner -loglevel warning `
    -framerate $Fps -i $inputPattern `
    -loop 1 -framerate $Fps -t 10 -i $cabinImg `
    -loop 1 -framerate $Fps -t 10 -i $wheelRgba `
    -filter_complex $filterComplex -map "[vout]" `
    -c:v libx264 -profile:v main -level:v 4.0 -pix_fmt yuv420p `
    -crf $Crf -preset slow `
    -colorspace bt709 -color_primaries bt709 -color_trc bt709 -color_range tv `
    -force_key_frames "expr:eq(n,36)+eq(n,93)+eq(n,150)+eq(n,204)+eq(n,270)" `
    -movflags +faststart -an `
    $OutMp4

if ($LASTEXITCODE -ne 0) { throw "FFmpeg MP4 encode failed for $OutMp4" }

if ($MakeGif) {
    $gifPath = [System.IO.Path]::ChangeExtension($OutMp4, ".gif")
    $palette = Join-Path $FramesDir "palette.png"
    & $ffmpeg -y -hide_banner -loglevel warning -i $OutMp4 `
        -vf "fps=15,scale=960:360:flags=lanczos,palettegen=stats_mode=diff" $palette
    & $ffmpeg -y -hide_banner -loglevel warning -i $OutMp4 -i $palette `
        -lavfi "fps=15,scale=960:360:flags=lanczos[x];[x][1:v]paletteuse=dither=bayer:bayer_scale=5" $gifPath
    Remove-Item $palette -ErrorAction SilentlyContinue
}

$sizeMb = [math]::Round((Get-Item $OutMp4).Length / 1MB, 2)
Write-Host "ENCODED $OutMp4 ($sizeMb MB)"
