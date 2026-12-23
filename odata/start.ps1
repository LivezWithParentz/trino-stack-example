[CmdletBinding()]
param([ValidateSet('docker', 'podman')][string]$Engine = 'docker')
$ErrorActionPreference = 'Stop'
& $Engine compose -f (Join-Path $PSScriptRoot 'compose.yaml') up --build -d
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
Write-Host 'Trino is available at http://localhost:18080 once it starts.'
