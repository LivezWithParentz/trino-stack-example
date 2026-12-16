param(
    [ValidateSet('docker', 'podman')][string] $Engine = 'docker',
    [Parameter(Mandatory)][switch] $DeleteFixtureVolumes
)
if (-not $DeleteFixtureVolumes) { throw 'Pass -DeleteFixtureVolumes to delete fixture data and published views' }
Push-Location (Join-Path $PSScriptRoot '..')
try {
    & $Engine compose down --volumes
    if ($LASTEXITCODE -ne 0) { throw 'Compose reset failed' }
} finally {
    Pop-Location
}
