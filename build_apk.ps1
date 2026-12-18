# Build Kaggle Monitor without Android Studio. Toolchain (Gradle 8.7, Android SDK 34, JDK 17) is in E:\android_toolchain.
# Offline by default: everything needed is already in the Gradle cache there. Pass -Online to allow downloads.
param([switch]$Online, [string]$Task = "assembleDebug")
$t = "E:\android_toolchain"
$env:JAVA_HOME = "C:\Program Files\Java\jdk-17"
$env:ANDROID_SDK_ROOT = "$t\sdk"
$env:ANDROID_USER_HOME = "$t\android_user"
$env:GRADLE_USER_HOME = "$t\gradle_home"          # keep Gradle caches off drive C
Set-Location $PSScriptRoot
$flags = @("--no-daemon", $Task)
if (-not $Online) { $flags = @("--offline") + $flags }
& "$t\gradle-8.7\bin\gradle.bat" @flags
if ($LASTEXITCODE -eq 0 -and $Task -eq "assembleDebug") {
    Copy-Item "app\build\outputs\apk\debug\app-debug.apk" "KaggleMonitor.apk" -Force
    Write-Output "APK: $PSScriptRoot\KaggleMonitor.apk"
}
exit $LASTEXITCODE
