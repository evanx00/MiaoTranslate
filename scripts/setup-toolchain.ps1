#Requires -Version 5.1
<#
  在项目目录内安装一套可卸载的 Android 构建工具链：
    .tooling/jdk-17          Eclipse Temurin JDK 17（便携版）
    .tooling/android-sdk     Android SDK（cmdline-tools / platform-tools / android-35 / build-tools 35.0.0）
    .tooling/gradle-8.9      Gradle 8.9
    .tooling/gradle-home     Gradle 缓存（GRADLE_USER_HOME）
    .tooling/android-home    Android 用户目录（ANDROID_USER_HOME）
  不会修改系统环境变量、不写注册表；卸载时删除 .tooling 即可（参考 docs/环境改造与卸载.md）。
#>
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$Root = Split-Path -Parent $PSScriptRoot
$Tooling = Join-Path $Root '.tooling'
$Downloads = Join-Path $Tooling 'downloads'
$JdkDir = Join-Path $Tooling 'jdk-17'
$SdkDir = Join-Path $Tooling 'android-sdk'
$GradleDir = Join-Path $Tooling 'gradle-8.9'
$AndroidUserHome = Join-Path $Tooling 'android-home'
New-Item -ItemType Directory -Force -Path $Downloads, $AndroidUserHome | Out-Null

function Write-Step([string]$msg) { Write-Host "[$(Get-Date -Format 'HH:mm:ss')] $msg" }

function Get-File([string]$url, [string]$dest) {
    if ((Test-Path $dest) -and ((Get-Item $dest).Length -gt 1MB)) {
        Write-Step "already downloaded: $(Split-Path -Leaf $dest)"
        return
    }
    Write-Step "downloading $(Split-Path -Leaf $dest) ..."
    & curl.exe -L --fail --retry 3 --retry-delay 2 --silent --show-error -o $dest $url
    if ($LASTEXITCODE -ne 0) { throw "download failed: $url" }
    Write-Step "downloaded $(Split-Path -Leaf $dest) ($([math]::Round((Get-Item $dest).Length / 1MB, 1)) MB)"
}

function Expand-Zip([string]$zip, [string]$dest) {
    New-Item -ItemType Directory -Force -Path $dest | Out-Null
    if (Get-Command tar.exe -ErrorAction SilentlyContinue) {
        & tar.exe -xf $zip -C $dest
        if ($LASTEXITCODE -ne 0) { throw "tar extract failed: $zip" }
    } else {
        Expand-Archive -Path $zip -DestinationPath $dest -Force
    }
}

# ---------- 1. JDK 17 (Temurin portable) ----------
if (-not (Test-Path (Join-Path $JdkDir 'bin\java.exe'))) {
    $jdkZip = Join-Path $Downloads 'jdk17.zip'
    Get-File 'https://api.adoptium.net/v3/binary/latest/17/ga/windows/x64/jdk/hotspot/normal/eclipse' $jdkZip
    $ex = Join-Path $Tooling 'jdk-extract'
    if (Test-Path $ex) { Remove-Item -Recurse -Force $ex }
    Expand-Zip $jdkZip $ex
    $inner = Get-ChildItem $ex -Directory | Select-Object -First 1
    if (-not $inner) { throw 'JDK extract folder missing' }
    if (Test-Path $JdkDir) { Remove-Item -Recurse -Force $JdkDir }
    Move-Item $inner.FullName $JdkDir
    Remove-Item -Recurse -Force $ex
}
Write-Step "JDK ready: $JdkDir"

# ---------- 2. Android command-line tools ----------
$sdkmanager = Join-Path $SdkDir 'cmdline-tools\latest\bin\sdkmanager.bat'
if (-not (Test-Path $sdkmanager)) {
    $cltZip = Join-Path $Downloads 'commandlinetools.zip'
    Get-File 'https://dl.google.com/android/repository/commandlinetools-win-11076708_latest.zip' $cltZip
    $ex = Join-Path $Tooling 'cmdline-extract'
    if (Test-Path $ex) { Remove-Item -Recurse -Force $ex }
    Expand-Zip $cltZip $ex
    $inner = Join-Path $ex 'cmdline-tools'
    if (-not (Test-Path $inner)) { throw 'cmdline-tools extract layout unexpected' }
    $latest = Join-Path $SdkDir 'cmdline-tools\latest'
    New-Item -ItemType Directory -Force -Path (Split-Path $latest -Parent) | Out-Null
    if (Test-Path $latest) { Remove-Item -Recurse -Force $latest }
    Move-Item $inner $latest
    Remove-Item -Recurse -Force $ex
}
Write-Step "cmdline-tools ready: $sdkmanager"

# ---------- 3. SDK packages ----------
$env:JAVA_HOME = $JdkDir
$env:ANDROID_HOME = $SdkDir
$env:ANDROID_SDK_ROOT = $SdkDir
$env:ANDROID_USER_HOME = $AndroidUserHome
$env:PATH = "$JdkDir\bin;$SdkDir\platform-tools;$SdkDir\cmdline-tools\latest\bin;$env:PATH"

$needInstall = -not (Test-Path (Join-Path $SdkDir 'platforms\android-35\android.jar')) -or
               -not (Test-Path (Join-Path $SdkDir 'build-tools\35.0.0\aapt2.exe')) -or
               -not (Test-Path (Join-Path $SdkDir 'platform-tools\adb.exe'))
if ($needInstall) {
    Write-Step 'accepting Android SDK licenses ...'
    $answers = ("y`n" * 80)
    $answers | & $sdkmanager "--sdk_root=$SdkDir" --licenses 2>&1 | ForEach-Object { "$_" }
    Write-Step 'installing SDK packages (platform-tools, platforms;android-35, build-tools;35.0.0) ...'
    & $sdkmanager "--sdk_root=$SdkDir" 'platform-tools' 'platforms;android-35' 'build-tools;35.0.0' 2>&1 | ForEach-Object { "$_" }
    if ($LASTEXITCODE -ne 0) { throw "sdkmanager failed with exit code $LASTEXITCODE" }
}
if (-not (Test-Path (Join-Path $SdkDir 'platforms\android-35\android.jar'))) { throw 'platforms;android-35 missing after install' }
if (-not (Test-Path (Join-Path $SdkDir 'build-tools\35.0.0\aapt2.exe'))) { throw 'build-tools;35.0.0 missing after install' }
if (-not (Test-Path (Join-Path $SdkDir 'platform-tools\adb.exe'))) { throw 'platform-tools missing after install' }
Write-Step 'Android SDK packages ready.'

# ---------- 4. Gradle 8.9 ----------
if (-not (Test-Path (Join-Path $GradleDir 'bin\gradle.bat'))) {
    $gradleZip = Join-Path $Downloads 'gradle-8.9-bin.zip'
    Get-File 'https://services.gradle.org/distributions/gradle-8.9-bin.zip' $gradleZip
    $ex = Join-Path $Tooling 'gradle-extract'
    if (Test-Path $ex) { Remove-Item -Recurse -Force $ex }
    Expand-Zip $gradleZip $ex
    $inner = Get-ChildItem $ex -Directory | Select-Object -First 1
    if (-not $inner) { throw 'gradle extract folder missing' }
    if (Test-Path $GradleDir) { Remove-Item -Recurse -Force $GradleDir }
    Move-Item $inner.FullName $GradleDir
    Remove-Item -Recurse -Force $ex
}
Write-Step "Gradle ready: $GradleDir"

# ---------- 5. Report ----------
# java -version 会写 stderr，Windows PowerShell 5.1 在 ErrorActionPreference=Stop 下会把它当错误；这里放宽。
$ErrorActionPreference = 'Continue'
Write-Step '--- versions ---'
& "$JdkDir\bin\java.exe" -version 2>&1 | ForEach-Object { "$_" }
$env:GRADLE_USER_HOME = Join-Path $Tooling 'gradle-home'
& "$GradleDir\bin\gradle.bat" --version --no-daemon 2>&1 | Select-Object -First 12 | ForEach-Object { "$_" }
& (Join-Path $SdkDir 'platform-tools\adb.exe') version 2>&1 | Select-Object -First 1 | ForEach-Object { "$_" }
Write-Step 'TOOLCHAIN SETUP DONE'
