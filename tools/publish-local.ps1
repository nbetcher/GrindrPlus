<#
.SYNOPSIS
Publishes one Grindr version to the GrindrPlus server from this PC, for a version the publish workflow can't
download (APKPure doesn't offer it). Does exactly what the workflow does, with the same checks:

  1. Makes the download from your bundle file: every APK must be signed only with Grindr's own certificate and be
     the version the approved name table is for; the APKs are copied byte for byte, the table goes in next to them.
  2. Reads the live version list and checks its signature with the public key in this repo.
  3. Adds the new version, signs the list with your private key, and checks the new signature and the file.
  4. Uploads the zip and the signed list in one go, over SSH with the deploy key, to the pinned server key only.

Grindr's files never pass through GitHub. Keys are read from the files you name and are never printed.

.EXAMPLE
.\tools\publish-local.ps1 -Bundle "D:\Nearby Sharing\Grindr_26.28.0.aspk" -VersionCode 201109 -DryRun

.EXAMPLE
.\tools\publish-local.ps1 -Bundle "D:\Nearby Sharing\Grindr_26.28.0.aspk" -VersionCode 201109 `
    -SigningKey "$HOME\.grindrplus\index-signing-key.pem" -DeployKey "$HOME\.ssh\grindrplus_deploy"
#>
[CmdletBinding()]
param(
    # The Grindr bundle on this PC (.apkm, .aspk, .xapk, .apks or a single .apk).
    [Parameter(Mandatory)] [string] $Bundle,
    # The version code; its approved table app/src/main/resources/grindrplus/tables/<code>.json must be in the repo.
    [Parameter(Mandatory)] [long] $VersionCode,
    # The index-signing private key (PEM), the same key as the INDEX_SIGNING_KEY secret.
    [string] $SigningKey,
    # The SSH private key that may upload to the server, the same key as the DEPLOY_SSH_KEY secret.
    [string] $DeployKey,
    # Make and check everything, then stop before signing and uploading. Needs no keys.
    [switch] $DryRun
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 3

$Server = 'https://grindrplus.v6.rocks/grindr'
$SshTarget = 'deploy@grindrplus.v6.rocks'
# The server's SSH key, pinned (the same line as the publish workflow). If this ever changes, stop and ask.
$HostKey = 'grindrplus.v6.rocks ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIHmnVbAoxf7CHF7EcNG6i32cZNVNmQ3ZJ1iyX6rYzPJQ'

$Repo = Split-Path -Parent $PSScriptRoot
$Table = Join-Path $Repo "app\src\main\resources\grindrplus\tables\$VersionCode.json"
$PublicKey = Join-Path $Repo 'tools\release\index-signing.pub.pem'
$Bundler = Join-Path $Repo 'tools\bundler\build\install\bundler\bin\bundler.bat'

function Say([string] $Text) { Write-Host $Text }
function Stop-Publish([string] $Text) { throw "Nothing was published. $Text" }

if (-not (Test-Path -LiteralPath $Bundle -PathType Leaf)) { Stop-Publish "No such bundle file: $Bundle" }
if (-not (Test-Path -LiteralPath $Table -PathType Leaf)) { Stop-Publish "There is no approved table for $VersionCode ($Table)" }
if (-not $DryRun) {
    if (-not $SigningKey -or -not (Test-Path -LiteralPath $SigningKey -PathType Leaf)) { Stop-Publish 'Give -SigningKey, the index-signing private key file.' }
    if (-not $DeployKey -or -not (Test-Path -LiteralPath $DeployKey -PathType Leaf)) { Stop-Publish 'Give -DeployKey, the SSH deploy key file.' }
}
$Ssh = Join-Path $env:SystemRoot 'System32\OpenSSH\ssh.exe'
$Tar = Join-Path $env:SystemRoot 'System32\tar.exe'
foreach ($tool in $Ssh, $Tar) { if (-not (Test-Path -LiteralPath $tool)) { Stop-Publish "Windows' own $(Split-Path -Leaf $tool) is missing." } }

# Java for the bundler: Android Studio's own (OpenJ9 builds break Gradle on this PC).
if (-not $env:JAVA_HOME) {
    $jbr = 'C:\Program Files\Android\Android Studio\jbr'
    if (Test-Path -LiteralPath $jbr) { $env:JAVA_HOME = $jbr } else { Stop-Publish 'Set JAVA_HOME to a Java 17 (Android Studio''s jbr folder works).' }
}

function Invoke-Bundler {
    param([Parameter(ValueFromRemainingArguments)] [string[]] $BundlerArgs)
    $output = & $Bundler @BundlerArgs
    if ($LASTEXITCODE -ne 0) { Stop-Publish "The bundler stopped ($($BundlerArgs[0]), exit code $LASTEXITCODE): see the line above." }
    return ($output -join "`n")
}

$work = Join-Path ([IO.Path]::GetTempPath()) ("grindrplus-publish-" + [Guid]::NewGuid().ToString('N').Substring(0, 8))
$zips = Join-Path $work 'zips'
$new = Join-Path $work 'new'
New-Item -ItemType Directory -Force -Path $zips, $new | Out-Null

try {
    Say 'Building the bundler...'
    Push-Location $Repo
    try {
        & .\gradlew.bat --no-daemon -q "-Dorg.gradle.jvmargs=-Xmx4g -Dfile.encoding=UTF-8" :tools:bundler:installDist
        if ($LASTEXITCODE -ne 0) { Stop-Publish 'The bundler could not be built.' }
    } finally { Pop-Location }

    Say "Making the download from $(Split-Path -Leaf $Bundle) (checking it is Grindr's own)..."
    $entryJson = Invoke-Bundler prepare --table $Table --in $Bundle --out $zips
    $entry = $entryJson | ConvertFrom-Json
    if ($entry.versionCode -ne $VersionCode) { Stop-Publish "The bundle is version code $($entry.versionCode), not $VersionCode." }
    $entryFile = Join-Path $work 'entry.json'
    [IO.File]::WriteAllText($entryFile, $entryJson)
    Say "Made $($entry.file) ($([math]::Round($entry.size / 1MB)) MB, Grindr $($entry.versionName))"

    Say 'Reading the live version list...'
    $current = Join-Path $work 'current'
    New-Item -ItemType Directory -Force -Path $current | Out-Null
    $status = @{}
    foreach ($name in 'index.json', 'index.sig.json') {
        try {
            Invoke-WebRequest -Uri "$Server/$name" -OutFile (Join-Path $current $name) -Headers @{ 'Cache-Control' = 'no-cache' } -UseBasicParsing | Out-Null
            $status[$name] = 200
        } catch {
            $code = $null
            if ($_.Exception.PSObject.Properties['Response'] -and $_.Exception.Response) { $code = [int]$_.Exception.Response.StatusCode }
            $status[$name] = $code
        }
    }
    if ($status['index.json'] -eq 404 -and $status['index.sig.json'] -eq 404) {
        Say 'There is no version list on the server yet: this is the first publish.'
        $currentIndex = 'none'
    } elseif ($status['index.json'] -eq 200 -and $status['index.sig.json'] -eq 200) {
        Invoke-Bundler index-verify --index (Join-Path $current 'index.json') --sig (Join-Path $current 'index.sig.json') --pub $PublicKey | Out-Null
        Say 'The live version list is signed correctly.'
        $currentIndex = Join-Path $current 'index.json'
    } else {
        Stop-Publish "The server's version list could not be read (index.json: $($status['index.json']), index.sig.json: $($status['index.sig.json']))."
    }

    $newIndex = Join-Path $new 'index.json'
    Invoke-Bundler index-add --index $currentIndex --entry $entryFile --out $newIndex | Out-Null
    Say "Listed $($entry.file) in the new version list."

    if ($DryRun) {
        Say ''
        Say 'Dry run: everything checks out. Nothing was signed or uploaded.'
        Say "Would upload: grindr/$($entry.file), grindr/index.json, grindr/index.sig.json"
        return
    }

    Say 'Signing the version list...'
    $env:INDEX_SIGNING_KEY = [IO.File]::ReadAllText((Resolve-Path -LiteralPath $SigningKey))
    try {
        Invoke-Bundler index-sign --index $newIndex --key-env INDEX_SIGNING_KEY --out (Join-Path $new 'index.sig.json') | Out-Null
    } finally {
        Remove-Item Env:INDEX_SIGNING_KEY -ErrorAction SilentlyContinue
    }
    Invoke-Bundler index-verify --index $newIndex --sig (Join-Path $new 'index.sig.json') --pub $PublicKey --files $zips | Out-Null
    Say 'The new version list is signed with the key in this repo, and the zip matches it.'

    # One gzipped tar with a top-level "grindr" folder (no "./" names), exactly like the workflow's upload.
    $out = Join-Path $work 'out'
    $grindr = Join-Path $out 'grindr'
    New-Item -ItemType Directory -Force -Path $grindr | Out-Null
    Move-Item -LiteralPath (Join-Path $zips $entry.file) -Destination $grindr
    Copy-Item -LiteralPath $newIndex, (Join-Path $new 'index.sig.json') -Destination $grindr
    $tgz = Join-Path $work 'upload.tgz'
    & $Tar --format ustar -C $out -czf $tgz grindr
    if ($LASTEXITCODE -ne 0) { Stop-Publish 'Could not pack the upload.' }

    $knownHosts = Join-Path $work 'known_hosts'
    [IO.File]::WriteAllText($knownHosts, $HostKey + "`n")
    Say "Uploading to $SshTarget..."
    $sshArgs = @(
        '-T', '-i', "`"$DeployKey`"",
        '-o', 'IdentitiesOnly=yes', '-o', 'StrictHostKeyChecking=yes', '-o', "UserKnownHostsFile=`"$knownHosts`"",
        '-o', 'BatchMode=yes', '-o', 'ConnectTimeout=20', '-o', 'ServerAliveInterval=15', $SshTarget
    )
    $ssh = Start-Process -FilePath $Ssh -ArgumentList $sshArgs -RedirectStandardInput $tgz -NoNewWindow -Wait -PassThru
    if ($ssh.ExitCode -ne 0) { Stop-Publish "The upload failed (ssh exit code $($ssh.ExitCode)); the live version list is unchanged." }

    Say "Published Grindr $($entry.versionName) ($VersionCode)."
} finally {
    # The zips are large and hold Grindr's files: never leave them behind.
    Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction SilentlyContinue
}
