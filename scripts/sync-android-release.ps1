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
    $SigningDirectory = Join-Path $env:APPDATA "Jarvis"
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
    $manifest = Get-Content -Raw -LiteralPath $manifestPath | ConvertFrom-Json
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

    $alignedApk = Join-Path $temporaryDirectory "jarvis-aligned.apk"
    $signedApk = Join-Path $temporaryDirectory "jarvis-latest.apk"
    & (Join-Path $buildTools.FullName "zipalign.exe") -f 4 $unsignedApk $alignedApk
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
    & (Join-Path $buildTools.FullName "apksigner.bat") @signArguments
    if ($LASTEXITCODE -ne 0) { throw "APK signing failed." }
    & (Join-Path $buildTools.FullName "apksigner.bat") verify --verbose $signedApk
    if ($LASTEXITCODE -ne 0) { throw "Signed APK verification failed." }

    $manifest.sha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $signedApk).Hash.ToLowerInvariant()
    $manifest.size_bytes = (Get-Item -LiteralPath $signedApk).Length
    $manifest | ConvertTo-Json -Compress | Set-Content -LiteralPath $manifestPath -Encoding utf8NoBOM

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
