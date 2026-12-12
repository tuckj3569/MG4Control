<#
.SYNOPSIS
  Build, crop, WebP-encode, and size-audit the MG4Control v3.0 2.5D asset pack.
#>
param(
    [string]$Paint = "volcano_orange_nfz",
    [string]$RawDir = "",
    [string]$OutAssetsDir = "",
    [switch]$SkipRender,
    [int]$QualityStepDown = 0
)

$ErrorActionPreference = "Stop"
$scriptDir = $PSScriptRoot
$repoRoot = (Resolve-Path (Join-Path $scriptDir "..\..")).Path
$blender = Join-Path $scriptDir ".bin\blender\blender-4.3.2-windows-x64\blender.exe"
$ffmpeg = Join-Path $scriptDir ".bin\ffmpeg\ffmpeg-master-latest-win64-gpl\bin\ffmpeg.exe"

if (-not $RawDir) { $RawDir = Join-Path $scriptDir "frames_v3" }
$stagedDir = Join-Path $scriptDir "staged_v3"
if (-not $OutAssetsDir) { $OutAssetsDir = Join-Path $repoRoot "app\src\main\assets\v3\$Paint" }

if (-not (Test-Path $blender)) { throw "Blender not found at $blender" }
if (-not (Test-Path $ffmpeg)) { throw "FFmpeg not found at $ffmpeg" }

if (-not $SkipRender) {
    Write-Host "[1/4] Rendering 48-sample Cycles assets for $Paint..."
    & $blender -b -P (Join-Path $scriptDir "render_v3_assets.py") -- --paint $Paint --out-dir $RawDir
    if ($LASTEXITCODE -ne 0) { throw "Blender render failed." }
}

Write-Host "[2/4] Cropping, feathering closures, generating manifest & composite check..."
if (Test-Path $stagedDir) { Remove-Item -Recurse -Force $stagedDir }
& $blender -b -P (Join-Path $scriptDir "pack_v3_assets.py") -- --raw-dir $RawDir --staged-dir $stagedDir --composite-out (Join-Path $repoRoot "branding\cinema\v3_composite_check.png")
if ($LASTEXITCODE -ne 0) { throw "pack_v3_assets.py failed." }

$cfg = Get-Content (Join-Path $scriptDir "v3_scene_config.json") -Raw | ConvertFrom-Json

function Encode-Pack([int]$stepDown) {
    if (Test-Path $OutAssetsDir) { Remove-Item -Recurse -Force $OutAssetsDir }
    New-Item -ItemType Directory -Force -Path $OutAssetsDir | Out-Null
    Copy-Item (Join-Path $stagedDir "manifest.json") (Join-Path $OutAssetsDir "manifest.json")

    $pngs = Get-ChildItem -Path $stagedDir -Filter "*.png"
    foreach ($png in $pngs) {
        $baseName = $png.BaseName
        $hasAlpha = $false
        $q = [int]$cfg.webp_quality.base_plate
        if ($baseName -like "*_wheel_*") {
            $q = [int]$cfg.webp_quality.wheel_sprite
            $hasAlpha = $true
        } elseif ($baseName -like "cruise_dolly_*") {
            $q = [int]$cfg.webp_quality.dolly_frame
        } elseif ($baseName -like "drive_glow_*") {
            $q = [int]$cfg.webp_quality.glow_mask
        } elseif ($baseName -like "cabin_glow_*") {
            $q = [int]$cfg.webp_quality.glow_mask
            $hasAlpha = $true
        } elseif ($baseName -like "parked_open_*") {
            $q = [int]$cfg.webp_quality.closure_crop
            $hasAlpha = $true
        } elseif ($baseName -like "parked_xray_*") {
            $q = [int]$cfg.webp_quality.xray_overlay
            $hasAlpha = $true
        }
        $q = [Math]::Max(42, $q - $stepDown)
        $outWebp = Join-Path $OutAssetsDir ($baseName + ".webp")
        $pixFmt = if ($hasAlpha) { "yuva420p" } else { "yuv420p" }
        & $ffmpeg -y -hide_banner -loglevel error -i $png.FullName -c:v libwebp -pix_fmt $pixFmt -q:v $q -preset picture -compression_level 6 $outWebp
        if ($LASTEXITCODE -ne 0) { throw "FFmpeg WebP encode failed for $baseName" }
    }
}

Write-Host "[3/4] Encoding WebP suite and verifying budgets..."
$wheelMapperBytes = (Get-ChildItem (Join-Path $repoRoot "app\src\main\res\drawable-nodpi\mg4_wheel_*.webp") | Measure-Object -Property Length -Sum).Sum
$maxTotalBytes = 2149580   # 2.05 MiB (2,149,580 B)
$maxParkedBytes = 891289   # 0.85 MiB (891,289 B)

$step = $QualityStepDown
$passed = $false
while ($step -le 24) {
    Encode-Pack -stepDown $step
    $packFiles = Get-ChildItem -Path $OutAssetsDir -File
    $packBytes = ($packFiles | Where-Object { $_.Extension -eq ".webp" -or $_.Extension -eq ".json" } | Measure-Object -Property Length -Sum).Sum
    $parkedBytes = ($packFiles | Where-Object { $_.Name -like "parked_*" } | Measure-Object -Property Length -Sum).Sum
    $totalBytes = $packBytes + $wheelMapperBytes
    Write-Host ("  step=-{0} => v3_pack={1:N1} KB | parked={2:N1} KB | wheel_mapper={3:N1} KB | TOTAL={4:N2} MB" -f $step, ($packBytes/1KB), ($parkedBytes/1KB), ($wheelMapperBytes/1KB), ($totalBytes/1MB))
    if ($totalBytes -le $maxTotalBytes -and $parkedBytes -le $maxParkedBytes) {
        $passed = $true
        break
    }
    $step += 4
}

if (-not $passed) {
    throw "Size budget exceeded even at step=-$step!"
}

Write-Host "[4/4] Size breakdown ($OutAssetsDir):"
$groups = @(
    @{ Name = "Driving (body+wheels+glows)"; Filter = "drive_*" },
    @{ Name = "Cruising (quarter+512+dolly)"; Filter = "cruise_*" },
    @{ Name = "Cabin (top+5 thermal masks)"; Filter = "cabin_*" },
    @{ Name = "Parked (base+6 closures+XRay)"; Filter = "parked_*" }
)
foreach ($g in $groups) {
    $sum = (Get-ChildItem $OutAssetsDir -Filter $g.Filter | Measure-Object -Property Length -Sum).Sum
    Write-Host ("  - {0,-34} {1,8:N1} KB" -f $g.Name, ($sum / 1KB))
}
Write-Host "BUILD_V3_PACK_OK"
