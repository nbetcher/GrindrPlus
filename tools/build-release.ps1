# Builds a release APK signed with your release keystore.
# Asks for the password with a hidden prompt and passes it to Gradle for this one build only,
# through environment variables (the same names the Pebble apps use). The password is never
# written to a file, put on a command line, or printed.
#
#   .\tools\build-release.ps1
#   .\tools\build-release.ps1 -Keystore 'D:\path\other.jks' -Alias 'other'

param(
    [string]$Keystore = 'D:\Documents\Projects\Android Development\general-keystore.jks',
    [string]$Alias = 'key0'
)

$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot

if (-not (Test-Path -LiteralPath $Keystore -PathType Leaf)) {
    Write-Host "Keystore not found: $Keystore" -ForegroundColor Red
    exit 1
}

function Read-Secret([string]$prompt) {
    $secure = Read-Host -Prompt $prompt -AsSecureString
    return [System.Net.NetworkCredential]::new('', $secure).Password
}

$storePassword = Read-Secret 'Keystore password'
if ([string]::IsNullOrEmpty($storePassword)) {
    Write-Host 'No password entered. Nothing was built.' -ForegroundColor Red
    exit 1
}
$keyPassword = Read-Secret "Password for key '$Alias' (press Enter if it's the same)"
if ([string]::IsNullOrEmpty($keyPassword)) { $keyPassword = $storePassword }

# Only lengths are shown, never the password itself.
Write-Host ">> keystore=$Keystore  alias=$Alias  store-pw-len=$($storePassword.Length)  key-pw-len=$($keyPassword.Length)"

# This PC's default Java (OpenJ9) has crashed Gradle during packaging with the project's
# 1.5 GB limit, so prefer Android Studio's Java and give the build more memory.
$studioJava = 'C:\Program Files\Android\Android Studio\jbr'
$savedJavaHome = $env:JAVA_HOME
if (Test-Path -LiteralPath (Join-Path $studioJava 'bin\java.exe')) { $env:JAVA_HOME = $studioJava }

$env:RELEASE_KEYSTORE_FILE = $Keystore
$env:RELEASE_KEYSTORE_ALIAS = $Alias
$env:RELEASE_KEYSTORE_PASSWORD = $storePassword
$env:RELEASE_KEY_PASSWORD = $keyPassword
$storePassword = $null
$keyPassword = $null

Push-Location $repo
try {
    # The process that held the password ends 10 seconds after the build (--no-daemon has hung on this PC).
    # Its odd memory size keeps Gradle from using a process left over from another build, which stays for hours.
    & .\gradlew.bat '-Dorg.gradle.daemon.idletimeout=10000' '-Dorg.gradle.jvmargs=-Xmx4097m -Dfile.encoding=UTF-8' assembleRelease
    $code = $LASTEXITCODE
} finally {
    Pop-Location
    Remove-Item Env:RELEASE_KEYSTORE_PASSWORD, Env:RELEASE_KEY_PASSWORD, Env:RELEASE_KEYSTORE_FILE, Env:RELEASE_KEYSTORE_ALIAS -ErrorAction SilentlyContinue
    $env:JAVA_HOME = $savedJavaHome
}

if ($code -ne 0) {
    Write-Host "Build failed (exit $code). A wrong password shows up as 'Keystore was tampered with, or password was incorrect'." -ForegroundColor Red
    exit $code
}

Write-Host '>> Release APK:'
Get-ChildItem (Join-Path $repo 'app\build\outputs\apk\release') -Filter '*.apk' | ForEach-Object { Write-Host "   $($_.FullName)" }
