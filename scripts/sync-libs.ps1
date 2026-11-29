# scripts/sync-libs.ps1
#
# 把编译期依赖（compileOnly）从本地 mods 目录同步到 libs/。
# 用法：
#   pwsh -File scripts/sync-libs.ps1
#   pwsh -File scripts/sync-libs.ps1 -ModsDir "D:\...\versions\1.21.1-NeoForge_21.1.265\mods"
#
# 说明：这些 jar 不入库（见 libs/README.md）。

param(
    [string]$ModsDir = (Join-Path (Split-Path -Parent (Split-Path -Parent $PSScriptRoot)) "mods")
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
$libsDir = Join-Path $repoRoot "libs"

# 构建/运行所需的编译期依赖文件名（按本地 modpack 的实际文件名）
$required = @(
    "accessories-neoforge-1.1.0-beta.53+1.21.1.jar",
    "bettercombat-neoforge-2.3.2+1.21.1.jar",
    "carryon-neoforge-1.21.1-2.2.4.4.jar",
    "cosmeticarmorreworked-1.21.1-v1-neoforge.jar",
    "create-1.21.1-6.0.10.jar",
    "curios-neoforge-9.5.1+1.21.1.jar",
    "elytraslot-neoforge-9.0.2+1.21.1.jar",
    "firstperson-neoforge-2.7.1-mc1.21.1.jar",
    "geckolib-neoforge-1.21.1-4.8.4.jar",
    "geckolib-neoforge-1.21.1-4.9.3.jar",
    "ImageStream--SNAPSHOT.jar",
    "immersive_aircraft-neoforge-1.4.3+1.21.1.jar",
    "immersive_melodies-neoforge-0.6.4+1.21.1.jar",
    "irons_spellbooks-1.21.1-3.15.6.jar",
    "Jade-1.21.1-NeoForge-15.10.5.jar",
    "Jade-1.21.1-NeoForge-15.10.6.jar",
    "neoculus-mc1.21.1-1.8.7.jar",
    "ParCool-1.21.1-3.4.3.3-NF.jar",
    "player-animation-lib-2.0.4+1.21.1.jar",
    "realcamera-1.21.1-neoforge-0.7.6-beta.jar",
    "simplehats-neoforge-1.21.1-0.4.0.jar",
    "simpleplanes-1.21.1-5.3.7.jar",
    "SlashBladeResharped-2.0.3-1.21.1.jar",
    "sophisticatedbackpacks-1.21.1-3.25.45.1742.jar"
)

if (-not (Test-Path $ModsDir)) {
    throw "mods 目录不存在: $ModsDir （用 -ModsDir 指定）"
}

if (-not (Test-Path $libsDir)) {
    New-Item -ItemType Directory -Path $libsDir | Out-Null
}

$missing = @()
foreach ($name in $required) {
    $dst = Join-Path $libsDir $name
    if (Test-Path $dst) {
        Write-Host "skip  $name"
        continue
    }
    $src = Join-Path $ModsDir $name
    if (Test-Path $src) {
        Copy-Item -LiteralPath $src -Destination $dst
        Write-Host "copy  $name"
    } else {
        $missing += $name
        Write-Warning "missing $name"
    }
}

if ($missing.Count -gt 0) {
    Write-Host ""
    Write-Host "以下文件在 mods 目录里没找到，可以从对应 mod 的 jar 里补：" -ForegroundColor Yellow
    $missing | ForEach-Object { Write-Host "  - $_" }
    exit 1
}
Write-Host "libs 同步完成。" -ForegroundColor Green
