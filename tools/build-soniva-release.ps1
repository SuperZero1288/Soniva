# Build the signed Soniva release APK using the current Windows account's DPAPI-protected credential.
# On another build machine, set SONIVA_KEYSTORE and SONIVA_KEYSTORE_PASSWORD explicitly.
$ErrorActionPreference = 'Stop'
$previousPassword = $env:SONIVA_KEYSTORE_PASSWORD
$protectedPassword = $null
Push-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
try {
    if (!$previousPassword) {
        $credentialPath = Join-Path $env:USERPROFILE '.android\soniva-release\storepass.dpapi'
        if (!(Test-Path -LiteralPath $credentialPath -PathType Leaf)) {
            throw "Missing signing credential at $credentialPath. Set SONIVA_KEYSTORE and SONIVA_KEYSTORE_PASSWORD."
        }
        $protectedPassword = Get-Content -Raw -LiteralPath $credentialPath | ConvertTo-SecureString
        $credential = [PSCredential]::new('soniva', $protectedPassword)
        $env:SONIVA_KEYSTORE_PASSWORD = $credential.GetNetworkCredential().Password
    }
    & .\gradlew.bat --non-interactive --no-build-cache :app:testDebugUnitTest :app:verifySonivaReleaseKey :app:assembleRelease :app:printSonivaReleaseInfo @args
    if ($LASTEXITCODE -ne 0) { throw 'Soniva release build failed.' }
} finally {
    $env:SONIVA_KEYSTORE_PASSWORD = $previousPassword
    if ($protectedPassword) { $protectedPassword.Dispose() }
    Pop-Location
}
