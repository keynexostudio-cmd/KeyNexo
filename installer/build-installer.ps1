$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$issPath = Join-Path $PSScriptRoot 'KeyNexo-Windows-Setup.iss'
$publishDir = Join-Path $repoRoot 'Releases\KeyNexo-v1.0.0\windows-receiver-win-x64'

if (-not (Test-Path (Join-Path $publishDir 'AndroidRemote.Receiver.exe'))) {
    Write-Error "Publish output not found at $publishDir. Publish Windows Receiver first."
}

$isccCandidates = @(
    'C:\Program Files (x86)\Inno Setup 6\ISCC.exe',
    'C:\Program Files\Inno Setup 6\ISCC.exe'
)
$iscc = $isccCandidates | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $iscc) {
    $cmd = Get-Command iscc -ErrorAction SilentlyContinue
    if ($cmd) { $iscc = $cmd.Source }
}
if (-not $iscc) {
    Write-Error "Inno Setup 6 (ISCC.exe) is not installed. Install Inno Setup 6 from https://jrsoftware.org/isinfo.php and re-run this script."
}

& $iscc $issPath
Write-Output "Installer built successfully in Releases\KeyNexo-v1.0.0\"
