param(
    [switch]$Release,
    [switch]$Test
)

# 使用项目内 .tooling 工具链构建（不改系统环境变量）。
# 用法：scripts\build.cmd            → 构建 debug APK
#       scripts\build.cmd -Release   → 构建签名 release APK
#       scripts\build.cmd -Test      → 运行 JVM 单元测试
$ErrorActionPreference = 'Stop'

$Root = Split-Path -Parent $PSScriptRoot
$Tooling = Join-Path $Root '.tooling'

if (-not (Test-Path (Join-Path $Tooling 'jdk-17\bin\java.exe'))) {
    Write-Error '没有找到 .tooling 工具链。请先运行 scripts\setup-toolchain.ps1，或参考 docs/环境改造与卸载.md。'
    exit 1
}

$env:JAVA_HOME = Join-Path $Tooling 'jdk-17'
$env:ANDROID_HOME = Join-Path $Tooling 'android-sdk'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:ANDROID_USER_HOME = Join-Path $Tooling 'android-home'
$env:GRADLE_USER_HOME = Join-Path $Tooling 'gradle-home'
$env:PATH = "$env:JAVA_HOME\bin;$env:ANDROID_HOME\platform-tools;$env:PATH"

# 本机的系统 Temp 目录对 Java/Kotlin 编译器不可写，统一改用项目内临时目录。
$tmpDir = Join-Path $Tooling 'tmp'
New-Item -ItemType Directory -Force -Path $tmpDir | Out-Null
$env:TMP = $tmpDir
$env:TEMP = $tmpDir
$env:TMPDIR = $tmpDir
$env:JAVA_TOOL_OPTIONS = "-Djava.io.tmpdir=$($tmpDir -replace '\\','/')"

Set-Location $Root
$tasks = @()
if ($Test) { $tasks += 'testDebugUnitTest' }
if ($Release) { $tasks += 'assembleRelease' } else { $tasks += 'assembleDebug' }

# 优先用项目内已经解压好的 Gradle 8.9，避免 gradle wrapper 重新下载发行包。
$localGradle = Join-Path $Tooling 'gradle-8.9\bin\gradle.bat'
$gradleCmd = if (Test-Path $localGradle) { $localGradle } else { Join-Path $Root 'gradlew.bat' }

& $gradleCmd --no-daemon --console=plain @tasks
exit $LASTEXITCODE
