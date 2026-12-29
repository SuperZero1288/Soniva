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
$payloadCab = Join-Path $workDir 'SonivaPayload.cab'
$verFile = Join-Path $workDir 'SonivaVersion.txt'
foreach ($tmp in @($stubExe, $payloadZip, $payloadCab, $verFile)) {
    if (Test-Path $tmp) { Remove-Item $tmp -Force }
}

[System.IO.File]::WriteAllText($verFile, $Version.Trim(), [System.Text.UTF8Encoding]::new($false))
Add-Type -AssemblyName System.IO.Compression.FileSystem

# Solid LZX:21 CAB over uncompressed ZIP container (preserves full directory tree & exact per-file progress while
# deduplicating across flutter_windows.dll, jvm.dll, app.so, fonts, and runtime DLLs via Windows built-in makecab/expand!)
$makecab = Join-Path $env:SystemRoot 'System32\makecab.exe'
$trailerMagic = 'SNVAPAY2'
$payloadFile = $payloadZip
if (Test-Path $makecab) {
    [System.IO.Compression.ZipFile]::CreateFromDirectory($AppImageDir, $payloadZip, [System.IO.Compression.CompressionLevel]::NoCompression, $true)
    & $makecab /D CompressionType=LZX /D CompressionMemory=21 /D MaxDiskSize=0 /D Cabinet=on /D Compress=on $payloadZip $payloadCab | Out-Null
    if ($LASTEXITCODE -eq 0 -and (Test-Path $payloadCab)) {
        $trailerMagic = 'SNVAPAY3'
        $payloadFile = $payloadCab
    } else {
        if (Test-Path $payloadZip) { Remove-Item $payloadZip -Force }
        [System.IO.Compression.ZipFile]::CreateFromDirectory($AppImageDir, $payloadZip, [System.IO.Compression.CompressionLevel]::Optimal, $true)
    }
} else {
    [System.IO.Compression.ZipFile]::CreateFromDirectory($AppImageDir, $payloadZip, [System.IO.Compression.CompressionLevel]::Optimal, $true)
}

# Compile tiny ~50 KB WPF stub WITHOUT embedding payload inside .NET managed assembly metadata!
# Appending payload as a binary EOF trailer eliminates CLR/Defender scan delay (<0.25s cold launch!).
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

# Combine [stubExe] + [payload] + [int64 offset] + [int64 length] + [8-byte magic] into single $OutExe!
if (Test-Path $OutExe) { Remove-Item $OutExe -Force }
$outStream = [System.IO.File]::Create($OutExe)
try {
    $stubBytes = [System.IO.File]::ReadAllBytes($stubExe)
    $outStream.Write($stubBytes, 0, $stubBytes.Length)
    $payOffset = [int64]$outStream.Position

    $payStream = [System.IO.File]::OpenRead($payloadFile)
    try {
        $payLength = [int64]$payStream.Length
        $payStream.CopyTo($outStream, 262144)
    } finally {
        $payStream.Dispose()
    }

    $bw = New-Object System.IO.BinaryWriter($outStream, [System.Text.Encoding]::ASCII, $true)
    $bw.Write($payOffset)
    $bw.Write($payLength)
    $bw.Write([System.Text.Encoding]::ASCII.GetBytes($trailerMagic))
    $bw.Flush()
} finally {
    $outStream.Dispose()
}

Remove-Item $stubExe, $payloadZip, $payloadCab, $verFile -Force -ErrorAction SilentlyContinue
Write-Host "Built fast-boot single-EXE WPF Soniva Windows installer ($trailerMagic): $OutExe ($([Math]::Round((Get-Item $OutExe).Length / 1MB, 2)) MB)"
