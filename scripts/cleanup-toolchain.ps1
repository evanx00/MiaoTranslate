param(
    [switch]$Force
)

# 卸载项目内工具链：只删除 D:\workspace\manga-translator\.tooling
# 不会删除：项目源码、keystore、APK、文档、Android Studio 等；
# 也没有修改过系统环境变量（JDK/SDK/Gradle 都是项目内便携版）。
$ErrorActionPreference = 'Stop'

$Root = Split-Path -Parent $PSScriptRoot
$Tooling = Join-Path $Root '.tooling'

if (-not (Test-Path $Tooling)) {
    Write-Host '没有找到 .tooling，工具链可能已经清理过了。'
    exit 0
}

$resolved = (Resolve-Path $Tooling).Path
$rootResolved = (Resolve-Path $Root).Path
if (-not $resolved.StartsWith($rootResolved, [System.StringComparison]::OrdinalIgnoreCase)) {
    throw "拒绝删除项目外的目录：$resolved"
}

$size = 0
Get-ChildItem $resolved -Recurse -File -ErrorAction SilentlyContinue | ForEach-Object { $size += $_.Length }
$sizeGB = [math]::Round($size / 1GB, 2)

Write-Host "将删除：$resolved（约 $sizeGB GB）"
Write-Host '包含：JDK 17、Android SDK、Gradle 8.9、Gradle 依赖缓存、Android 用户目录、构建日志。'
Write-Host '不会删除：项目源码、keystore、APK、文档；系统环境变量未做修改。'

if (-not $Force) {
    $answer = Read-Host '确认卸载工具链？输入 y 确认'
    if ($answer -ne 'y') {
        Write-Host '已取消。'
        exit 0
    }
}

# 先结束可能占用文件的 adb server（临时用项目内临时目录，避免系统 Temp 权限问题）
$adb = Join-Path $Tooling 'android-sdk\platform-tools\adb.exe'
if (Test-Path $adb) {
    try {
        $tmp = Join-Path $Tooling 'tmp'
        New-Item -ItemType Directory -Force -Path $tmp | Out-Null
        $env:TMP = $tmp
        $env:TEMP = $tmp
        $env:ANDROID_USER_HOME = Join-Path $Tooling 'android-home'
        & $adb kill-server 2>$null | Out-Null
    } catch {
        # 结束失败不阻塞卸载
    }
}

Remove-Item -LiteralPath $resolved -Recurse -Force
Write-Host '已删除 .tooling，工具链卸载完成。'

$legacyAndroid = Join-Path $env:USERPROFILE '.android'
if (Test-Path $legacyAndroid) {
    Write-Host "备注：$legacyAndroid 可能残留少量系统构建日志/缓存（几 MB 级别），可手动删除，不影响使用。"
}
