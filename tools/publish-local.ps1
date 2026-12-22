<#
.SYNOPSIS
Publishes one Grindr version to the GrindrPlus server from this PC, for a version the publish workflow can't
download (APKPure doesn't offer it). Does exactly what the workflow does, with the same checks:

  0. Checks that the name table is the approved one: the same as on master at GitHub.
  1. Makes the download from your bundle file: every APK must be signed only with Grindr's own certificate and be
     the version the approved name table is for; the APKs are copied byte for byte, the table goes in next to them.
  2. Reads the live version list and checks its signature with the public key in this repo.
  3. Adds the new version, signs the list with your private key, and checks the new signature and the file.
  4. Checks that nobody else published in the meantime.
  5. Uploads the zip and the signed list in one go, over SSH with the deploy key, to the pinned server key only.

Grindr's files never pass through GitHub. Keys are read from the files you name and are never printed.

.EXAMPLE
.\tools\publish-local.ps1 -Bundle "D:\Nearby Sharing\Grindr_26.0.1.apkm" -VersionCode 149389 -DryRun

.EXAMPLE
.\tools\publish-local.ps1 -Bundle "D:\Nearby Sharing\Grindr_26.0.1.apkm" -VersionCode 149389 `
    -SigningKey "$HOME\.grindrplus\index-signing-key.pem" -DeployKey "$HOME\.grindrplus\deploy_key"
#>
[CmdletBinding()]
param(
    # The Grindr bundle on this PC (.apkm, .aspk, .xapk, .apks or a single .apk).
    [Parameter(Mandatory)] [string] $Bundle,
    # The version code; its table app/src/main/resources/grindrplus/tables/<code>.json must be in the repo and on master.
    [Parameter(Mandatory)] [long] $VersionCode,
    # The index-signing private key (PEM), the same key as the INDEX_SIGNING_KEY secret.
    [string] $SigningKey,
    # The SSH private key that may upload to the server, the same key as the DEPLOY_SSH_KEY secret.
    [string] $DeployKey,
    # Make and check everything, then stop before signing and uploading. Needs no keys.
    [switch] $DryRun,
    # Only for a new, empty server: allow starting a new version list.
    [switch] $FirstPublish,
    # Publish a version that can't start with the mod (26.28.0 and newer). Phones will then offer it.
    [switch] $EvenIfItCantStart
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 3

$Server = 'https://grindrplus.v6.rocks/grindr'
$SshTarget = 'deploy@grindrplus.v6.rocks'
# The server's SSH key, pinned (the same line as the publish workflow). If this ever changes, stop and ask.
$HostKey = 'grindrplus.v6.rocks ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIHmnVbAoxf7CHF7EcNG6i32cZNVNmQ3ZJ1iyX6rYzPJQ'
# Grindr 26.28.0, the first version that can't start when patched (docs/grindr-26.28.0-pairip.md). The same number is
# in the two grindr-*.yml workflows and the manager's BundleIndex.kt.
$FirstNotStarting = 201109

$Repo = Split-Path -Parent $PSScriptRoot
$TablePath = "app/src/main/resources/grindrplus/tables/$VersionCode.json"
$Table = Join-Path $Repo "app\src\main\resources\grindrplus\tables\$VersionCode.json"
$PublicKey = Join-Path $Repo 'tools\release\index-signing.pub.pem'
$Bundler = Join-Path $Repo 'tools\bundler\build\install\bundler\bin\bundler.bat'

function Say([string] $Text) { Write-Host $Text }
function Stop-Publish([string] $Text) { throw "Nothing was published. $Text" }

if (-not (Test-Path -LiteralPath $Bundle -PathType Leaf)) { Stop-Publish "No such bundle file: $Bundle" }
if (-not (Test-Path -LiteralPath $Table -PathType Leaf)) { Stop-Publish "There is no table for $VersionCode ($Table)" }
if ($VersionCode -ge $FirstNotStarting -and -not $EvenIfItCantStart) {
    $cantStart = "Grindr $VersionCode can't start with the mod (see docs/grindr-26.28.0-pairip.md), so phones shouldn't be offered it."
    if ($DryRun) { Say "Note: $cantStart" } else { Stop-Publish "$cantStart To publish it anyway, add -EvenIfItCantStart." }
}
if (-not $DryRun) {
    if (-not $SigningKey -or -not (Test-Path -LiteralPath $SigningKey -PathType Leaf)) { Stop-Publish 'Give -SigningKey, the index-signing private key file.' }
    if (-not $DeployKey -or -not (Test-Path -LiteralPath $DeployKey -PathType Leaf)) { Stop-Publish 'Give -DeployKey, the SSH deploy key file.' }
}
$Ssh = Join-Path $env:SystemRoot 'System32\OpenSSH\ssh.exe'
$Tar = Join-Path $env:SystemRoot 'System32\tar.exe'
foreach ($tool in $Ssh, $Tar) { if (-not (Test-Path -LiteralPath $tool)) { Stop-Publish "Windows' own $(Split-Path -Leaf $tool) is missing." } }

# The HTTP status of a failed web request, or $null when there was no answer at all.
function Get-FailedStatus($Failure) {
    if ($Failure.Exception.PSObject.Properties['Response'] -and $Failure.Exception.Response) { return [int]$Failure.Exception.Response.StatusCode }
    return $null
}

# SHA-256 of the version list that is live now, or 'none' when the server has none. Throws when it can't be read.
function Get-LiveIndexHash {
    $file = Join-Path $work 'live-index.json'
    try {
        Invoke-WebRequest -Uri "$Server/index.json" -OutFile $file -Headers @{ 'Cache-Control' = 'no-cache' } -UseBasicParsing | Out-Null
    } catch {
        if ((Get-FailedStatus $_) -eq 404) { return 'none' }
        throw
    }
    return (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash
}

# The merge to master is what approves a table, so the file here must be the one on master.
function Test-TableIsOnMaster {
    & git -C $Repo fetch --quiet origin master
    if ($LASTEXITCODE -ne 0) { Stop-Publish 'Could not get the newest master from GitHub, to check that the table is approved.' }
    $approved = & git -C $Repo rev-parse --verify --quiet "refs/remotes/origin/master:$TablePath"
    $here = & git -C $Repo hash-object --path $TablePath $Table
    if ($LASTEXITCODE -ne 0) { Stop-Publish 'Git could not read the table.' }
    return ($approved -and $approved -eq $here)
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
$savedJavaHome = $env:JAVA_HOME

try {
    if (-not (Test-TableIsOnMaster)) {
        $notApproved = "The table for $VersionCode isn't the approved one on master."
        if ($DryRun) { Say "Note: $notApproved Merge it before you publish." } else { Stop-Publish "$notApproved Merge it first." }
    }

    # Java for the bundler: Android Studio's own when it is there (this PC's default Java, OpenJ9, has crashed Gradle).
    $jbr = 'C:\Program Files\Android\Android Studio\jbr'
    if (Test-Path -LiteralPath (Join-Path $jbr 'bin\java.exe')) {
        $env:JAVA_HOME = $jbr
    } elseif (-not $env:JAVA_HOME) {
        Stop-Publish 'Set JAVA_HOME to a Java 17 (Android Studio''s jbr folder works).'
    }

    Say 'Building the bundler...'
    Push-Location $Repo
    try {
        & .\gradlew.bat -q "-Dorg.gradle.jvmargs=-Xmx4g -Dfile.encoding=UTF-8" :tools:bundler:installDist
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
            $status[$name] = Get-FailedStatus $_
        }
    }
    if ($status['index.json'] -eq 404 -and $status['index.sig.json'] -eq 404) {
        if (-not $FirstPublish) { Stop-Publish 'The server has no version list. If this is really a new server, add -FirstPublish.' }
        Say 'There is no version list on the server yet: this is the first publish.'
        $currentIndex = 'none'
        $startHash = 'none'
    } elseif ($status['index.json'] -eq 200 -and $status['index.sig.json'] -eq 200) {
        Invoke-Bundler index-verify --index (Join-Path $current 'index.json') --sig (Join-Path $current 'index.sig.json') --pub $PublicKey | Out-Null
        Say 'The live version list is signed correctly.'
        $currentIndex = Join-Path $current 'index.json'
        $startHash = (Get-FileHash -LiteralPath $currentIndex -Algorithm SHA256).Hash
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
    # GitHub may have published since the list was read; uploading now would drop that version from it.
    try { $liveHash = Get-LiveIndexHash } catch { Stop-Publish "The server's version list could not be read again: $($_.Exception.Message)" }
    if ($liveHash -ne $startHash) { Stop-Publish 'Another version was published in the meantime. Run this again.' }
    Say "Uploading to $SshTarget..."
    $sshArgs = @(
        '-T', '-i', "`"$DeployKey`"",
        '-o', 'IdentitiesOnly=yes', '-o', 'StrictHostKeyChecking=yes', '-o', "UserKnownHostsFile=`"$knownHosts`"",
        '-o', 'BatchMode=yes', '-o', 'ConnectTimeout=20', '-o', 'ServerAliveInterval=15', $SshTarget
    )
    $ssh = Start-Process -FilePath $Ssh -ArgumentList $sshArgs -RedirectStandardInput $tgz -NoNewWindow -Wait -PassThru
    if ($ssh.ExitCode -eq 0) {
        Say "Published Grindr $($entry.versionName) ($VersionCode)."
    } else {
        # ssh also fails when the connection drops after the server took everything, so look at what is live.
        $liveHash = $null
        try { $liveHash = Get-LiveIndexHash } catch { Say "The server's version list could not be read: $($_.Exception.Message)" }
        if ($liveHash -eq (Get-FileHash -LiteralPath $newIndex -Algorithm SHA256).Hash) {
            Say "The connection dropped, but the upload arrived: Grindr $($entry.versionName) ($VersionCode) is live."
        } elseif ($liveHash -and $liveHash -eq $startHash) {
            Stop-Publish "The upload failed (ssh exit code $($ssh.ExitCode)); the live version list is unchanged."
        } else {
            throw "The upload failed (ssh exit code $($ssh.ExitCode)), and it could not be checked whether it arrived. Look at $Server/index.json."
        }
    }
} finally {
    $env:JAVA_HOME = $savedJavaHome
    # The zips are large and hold Grindr's files: never leave them behind.
    Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction SilentlyContinue
}
