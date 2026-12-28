param(
    [Parameter(Mandatory = $true)][string]$AppImageDir,
    [Parameter(Mandatory = $true)][string]$Version,
    [Parameter(Mandatory = $true)][string]$OutExe
)
$ErrorActionPreference = 'Stop'

$fxDir = 'C:\Windows\Microsoft.NET\Framework64\v4.0.30319'
$csc = Join-Path $fxDir 'csc.exe'
$wpfDir = Join-Path $fxDir 'WPF'
if (-not (Test-Path $csc)) { throw "Windows .NET Framework csc.exe not found at $csc" }
if (-not (Test-Path $AppImageDir)) { throw "App image directory not found: $AppImageDir" }

$workDir = Split-Path -Parent $OutExe
if (-not (Test-Path $workDir)) { New-Item -ItemType Directory -Path $workDir -Force | Out-Null }

$stubExe = Join-Path $workDir 'SonivaInstallerStub.exe'
$payloadZip = Join-Path $workDir 'SonivaPayload.zip'
$verFile = Join-Path $workDir 'SonivaVersion.txt'
if (Test-Path $stubExe) { Remove-Item $stubExe -Force }
if (Test-Path $payloadZip) { Remove-Item $payloadZip -Force }

[System.IO.File]::WriteAllText($verFile, $Version.Trim(), [System.Text.UTF8Encoding]::new($false))
Add-Type -AssemblyName System.IO.Compression.FileSystem
[System.IO.Compression.ZipFile]::CreateFromDirectory($AppImageDir, $payloadZip, [System.IO.Compression.CompressionLevel]::Optimal, $true)

# Compile tiny ~50 KB WPF stub WITHOUT embedding 90+ MB zip inside .NET managed assembly metadata!
# Appending the zip as a binary EOF trailer eliminates CLR/Defender 90 MB assembly scan delay (<0.25s cold launch!).
$srcCs = Join-Path $PSScriptRoot 'SonivaInstaller.cs'
$icoFile = Join-Path (Split-Path -Parent (Split-Path -Parent $PSScriptRoot)) 'icons\soniva.ico'
$cscArgs = @(
    '/nologo', '/optimize+', '/target:winexe', '/platform:x64',
    "/out:$stubExe",
    "/r:$wpfDir\PresentationFramework.dll",
    "/r:$wpfDir\PresentationCore.dll",
    "/r:$wpfDir\WindowsBase.dll",
    "/r:$fxDir\System.Xaml.dll",
    '/r:System.IO.Compression.dll',
    '/r:System.IO.Compression.FileSystem.dll',
    '/r:Microsoft.CSharp.dll',
    "/resource:$verFile,SonivaVersion.txt"
)
if (Test-Path $icoFile) {
    $cscArgs += "/win32icon:$icoFile"
    $cscArgs += "/resource:$icoFile,SonivaIcon.ico"
}
$cscArgs += $srcCs
& $csc @cscArgs
if ($LASTEXITCODE -ne 0) { throw "csc.exe failed with exit code $LASTEXITCODE" }

# Combine [stubExe] + [payloadZip] + [int64 zipOffset] + [int64 zipLength] + [8-byte magic "SNVAPAY2"] into single $OutExe!
if (Test-Path $OutExe) { Remove-Item $OutExe -Force }
$outStream = [System.IO.File]::Create($OutExe)
try {
    $stubBytes = [System.IO.File]::ReadAllBytes($stubExe)
    $outStream.Write($stubBytes, 0, $stubBytes.Length)
    $zipOffset = [int64]$outStream.Position

    $zipStream = [System.IO.File]::OpenRead($payloadZip)
    try {
        $zipLength = [int64]$zipStream.Length
        $zipStream.CopyTo($outStream, 262144)
    } finally {
        $zipStream.Dispose()
    }

    $bw = New-Object System.IO.BinaryWriter($outStream, [System.Text.Encoding]::ASCII, $true)
    $bw.Write($zipOffset)
    $bw.Write($zipLength)
    $bw.Write([System.Text.Encoding]::ASCII.GetBytes('SNVAPAY2'))
    $bw.Flush()
} finally {
    $outStream.Dispose()
}

Remove-Item $stubExe, $payloadZip, $verFile -Force -ErrorAction SilentlyContinue
Write-Host "Built fast-boot single-EXE WPF Soniva Windows installer: $OutExe ($([Math]::Round((Get-Item $OutExe).Length / 1MB, 2)) MB)"
