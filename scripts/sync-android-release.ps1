param(
    [string]$Repository = "Brian-Mbuya/jarvis",
    [string]$Destination = "",
    [string]$SigningDirectory = ""
)

$ErrorActionPreference = "Stop"

if ([string]::IsNullOrWhiteSpace($Destination)) {
    $Destination = Join-Path (Split-Path -Parent $PSScriptRoot) "docker\updates"
}
if ([string]::IsNullOrWhiteSpace($SigningDirectory)) {
    # Keep signing material beside the repo (gitignored .signing/), resolved from
    # the script's own location. AppData is unreliable here: tooling that runs in
    # an MSIX/AppContainer sandbox virtualizes %APPDATA%, so a keystore written
    # "to AppData" lands in the sandbox and is invisible to this unsandboxed task.
    $SigningDirectory = Join-Path (Split-Path -Parent $PSScriptRoot) ".signing"
}

$temporaryDirectory = Join-Path $env:TEMP ("jarvis-android-release-" + [guid]::NewGuid())
New-Item -ItemType Directory -Path $temporaryDirectory | Out-Null

try {
    & gh release download android-latest --repo $Repository --pattern "jarvis-unsigned.apk" --pattern "version.json" --dir $temporaryDirectory --clobber
    if ($LASTEXITCODE -ne 0) {
        throw "GitHub release download failed."
    }

    $manifestPath = Join-Path $temporaryDirectory "version.json"
    $unsignedApk = Join-Path $temporaryDirectory "jarvis-unsigned.apk"
    # Read as UTF-8 explicitly — PS 5.1's default is the ANSI codepage, which
    # mangles non-ASCII release notes (e.g. the "·" separator) into mojibake.
    $manifest = [System.IO.File]::ReadAllText($manifestPath, [System.Text.Encoding]::UTF8) |
        ConvertFrom-Json
    # Never replace a newer locally published update with an older CI release.
    #
    # This guard returned silently, which made it indistinguishable from a
    # successful sync: a staged manifest with a version_code above anything CI
    # will ever produce freezes /updates permanently, and the only symptom is
    # the phone saying "up to date" forever. Say so instead, loudly enough for
    # the scheduled task's log to show it.
    $installedManifest = Join-Path $Destination "version.json"
    if (Test-Path -LiteralPath $installedManifest) {
        $installed = [System.IO.File]::ReadAllText($installedManifest, [System.Text.Encoding]::UTF8) |
            ConvertFrom-Json
        if ([long]$installed.version_code -gt [long]$manifest.version_code) {
            Write-Warning ("Staged release $($installed.version_code) is newer than the CI " +
                "release $($manifest.version_code); leaving it in place. If this repeats, the " +
                "staged manifest is stuck and /updates will never advance again.")
            return
        }
    }
    $digest = (Get-FileHash -Algorithm SHA256 -LiteralPath $unsignedApk).Hash.ToLowerInvariant()
    $size = (Get-Item -LiteralPath $unsignedApk).Length

    if ($digest -ne [string]$manifest.sha256 -or $size -ne [long]$manifest.size_bytes) {
        throw "Downloaded Android release failed integrity verification."
    }

    $keystore = Join-Path $SigningDirectory "release-key.jks"
    $credentialsPath = Join-Path $SigningDirectory "android-signing.properties"
    if (-not (Test-Path -LiteralPath $keystore) -or -not (Test-Path -LiteralPath $credentialsPath)) {
        throw "Jarvis Android signing credentials are not installed on this Dell."
    }

    $credentials = @{}
    Get-Content -LiteralPath $credentialsPath | ForEach-Object {
        $parts = $_.Split('=', 2)
        if ($parts.Length -eq 2) { $credentials[$parts[0]] = $parts[1] }
    }
    $env:JARVIS_STORE_PASS = $credentials.storePassword
    $env:JARVIS_KEY_PASS = $credentials.keyPassword

    $sdkRoot = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA "Android\Sdk" }
    $buildTools = Get-ChildItem -LiteralPath (Join-Path $sdkRoot "build-tools") -Directory |
        Sort-Object { [version]$_.Name } -Descending |
        Select-Object -First 1
    if ($null -eq $buildTools) { throw "Android SDK Build Tools are not installed." }

    # apksigner needs a JDK. Fall back to the JBR bundled with Android Studio so
    # the scheduled task works without a machine-wide JAVA_HOME.
    if ([string]::IsNullOrWhiteSpace($env:JAVA_HOME) -or -not (Test-Path (Join-Path $env:JAVA_HOME "bin\java.exe"))) {
        $jbrCandidates = @(
            (Join-Path $env:ProgramFiles "Android\Android Studio\jbr"),
            (Join-Path ${env:ProgramFiles(x86)} "Android\Android Studio\jbr"),
            (Join-Path $env:LOCALAPPDATA "Programs\Android Studio\jbr")
        )
        foreach ($candidate in $jbrCandidates) {
            if ($candidate -and (Test-Path (Join-Path $candidate "bin\java.exe"))) {
                $env:JAVA_HOME = $candidate
                break
            }
        }
    }
    if ([string]::IsNullOrWhiteSpace($env:JAVA_HOME)) { throw "No JDK found for apksigner (set JAVA_HOME)." }

    $alignedApk = Join-Path $temporaryDirectory "jarvis-aligned.apk"
    $signedApk = Join-Path $temporaryDirectory "jarvis-latest.apk"
    # zipalign/apksigner (a .bat that spawns a newer JDK) print benign JVM
    # warnings to stderr. Under ErrorActionPreference=Stop in a non-interactive
    # task, PowerShell promotes that native stderr to a terminating error, so
    # relax the preference for just this block. Success is still gated on exit
    # code, and `throw` remains terminating regardless of the preference.
    $previousEap = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        & (Join-Path $buildTools.FullName "zipalign.exe") -f 4 $unsignedApk $alignedApk 2>$null
        if ($LASTEXITCODE -ne 0) { throw "APK alignment failed." }
        $signArguments = @(
            "sign",
            "--ks", $keystore,
            "--ks-key-alias", $credentials.keyAlias,
            "--ks-pass", "env:JARVIS_STORE_PASS",
            "--key-pass", "env:JARVIS_KEY_PASS",
            "--out", $signedApk,
            $alignedApk
        )
        & (Join-Path $buildTools.FullName "apksigner.bat") @signArguments 2>$null
        if ($LASTEXITCODE -ne 0) { throw "APK signing failed." }
        & (Join-Path $buildTools.FullName "apksigner.bat") verify $signedApk 2>$null
        if ($LASTEXITCODE -ne 0) { throw "Signed APK verification failed." }
    } finally {
        $ErrorActionPreference = $previousEap
    }

    $manifest.sha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $signedApk).Hash.ToLowerInvariant()
    $manifest.size_bytes = (Get-Item -LiteralPath $signedApk).Length
    # UTF-8 without BOM, compatible with Windows PowerShell 5.1 (its Set-Content
    # has no utf8NoBOM value, and a BOM would break the server's json.loads).
    $manifestJson = $manifest | ConvertTo-Json -Compress
    [System.IO.File]::WriteAllText($manifestPath, $manifestJson, (New-Object System.Text.UTF8Encoding($false)))

    New-Item -ItemType Directory -Force -Path $Destination | Out-Null
    $stagedApk = Join-Path $Destination "jarvis-latest.apk.new"
    $stagedManifest = Join-Path $Destination "version.json.new"
    Copy-Item -LiteralPath $signedApk -Destination $stagedApk -Force
    Copy-Item -LiteralPath $manifestPath -Destination $stagedManifest -Force
    Move-Item -LiteralPath $stagedApk -Destination (Join-Path $Destination "jarvis-latest.apk") -Force
    Move-Item -LiteralPath $stagedManifest -Destination (Join-Path $Destination "version.json") -Force
} finally {
    Remove-Item -LiteralPath $temporaryDirectory -Recurse -Force -ErrorAction SilentlyContinue
}
