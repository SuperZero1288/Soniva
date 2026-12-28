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

$payloadZip = Join-Path $workDir 'SonivaPayload.zip'
$verFile = Join-Path $workDir 'SonivaVersion.txt'
if (Test-Path $payloadZip) { Remove-Item $payloadZip -Force }

[System.IO.File]::WriteAllText($verFile, $Version.Trim(), [System.Text.UTF8Encoding]::new($false))
Add-Type -AssemblyName System.IO.Compression.FileSystem
[System.IO.Compression.ZipFile]::CreateFromDirectory($AppImageDir, $payloadZip, [System.IO.Compression.CompressionLevel]::Optimal, $true)

$srcCs = Join-Path $PSScriptRoot 'SonivaInstaller.cs'
$icoFile = Join-Path (Split-Path -Parent (Split-Path -Parent $PSScriptRoot)) 'icons\soniva.ico'
$cscArgs = @(
    '/nologo', '/optimize+', '/target:winexe', '/platform:x64',
    "/out:$OutExe",
    "/r:$wpfDir\PresentationFramework.dll",
    "/r:$wpfDir\PresentationCore.dll",
    "/r:$wpfDir\WindowsBase.dll",
    "/r:$fxDir\System.Xaml.dll",
    '/r:System.IO.Compression.dll',
    '/r:System.IO.Compression.FileSystem.dll',
    '/r:Microsoft.CSharp.dll',
    "/resource:$payloadZip,SonivaPayload.zip",
    "/resource:$verFile,SonivaVersion.txt"
)
if (Test-Path $icoFile) {
    $cscArgs += "/win32icon:$icoFile"
    $cscArgs += "/resource:$icoFile,SonivaIcon.ico"
}
$cscArgs += $srcCs
& $csc @cscArgs

if ($LASTEXITCODE -ne 0) { throw "csc.exe failed with exit code $LASTEXITCODE" }
Remove-Item $payloadZip, $verFile -Force -ErrorAction SilentlyContinue
Write-Host "Built custom WPF Soniva Windows installer: $OutExe ($([Math]::Round((Get-Item $OutExe).Length / 1MB, 2)) MB)"
