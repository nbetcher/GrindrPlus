# Builds a signed release APK. Gradle opens a password window for the keystore named in
# local.properties (release.keystore.file / release.keystore.alias); nothing is asked here.
#
#   .\tools\build-release-gui.ps1

$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot

# This PC's default Java (OpenJ9) has crashed Gradle during packaging with the project's
# 1.5 GB limit, so prefer Android Studio's Java and give the build more memory.
$studioJava = 'C:\Program Files\Android\Android Studio\jbr'
$savedJavaHome = $env:JAVA_HOME
if (Test-Path -LiteralPath (Join-Path $studioJava 'bin\java.exe')) { $env:JAVA_HOME = $studioJava }

Push-Location $repo
try {
    Write-Host '>> Building the release. A window will ask for the keystore password.'
    & .\gradlew.bat --no-daemon '-Dorg.gradle.jvmargs=-Xmx4g -Dfile.encoding=UTF-8' assembleRelease
    $code = $LASTEXITCODE
} finally {
    Pop-Location
    $env:JAVA_HOME = $savedJavaHome
}

if ($code -ne 0) {
    Write-Host "Build failed (exit $code)." -ForegroundColor Red
    exit $code
}

Write-Host '>> Release APK:'
Get-ChildItem (Join-Path $repo 'app\build\outputs\apk\release') -Filter '*.apk' | ForEach-Object { Write-Host "   $($_.FullName)" }
