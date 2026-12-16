param([ValidateSet('docker', 'podman')][string] $Engine = 'docker')
$ErrorActionPreference = 'Stop'
$uid = '1001230000:0'
$suffix = [Guid]::NewGuid().ToString('N').Substring(0, 8)
$api = "energy-api-uid-$suffix"
$trino = "energy-trino-uid-$suffix"

function Compose {
    & $Engine compose @args
    if ($LASTEXITCODE -ne 0) { throw "Compose failed: $args" }
}

function Wait-Http([string] $Url) {
    for ($attempt = 0; $attempt -lt 60; $attempt++) {
        & $Engine compose exec -T trino curl --max-time 10 -fsS $Url 2>$null
        if ($LASTEXITCODE -eq 0) { return }
        Start-Sleep -Seconds 2
    }
    throw "Readiness deadline exceeded for $Url"
}

Push-Location (Join-Path $PSScriptRoot '..')
try {
    Compose run -d --no-deps --name $api --user $uid api | Out-Null
    Wait-Http "http://${api}:8080/q/health/ready"
    Compose run -d --no-deps --name $trino --user $uid trino | Out-Null
    Wait-Http "http://${trino}:8080/v1/info"
    Compose exec -T trino trino --server "http://${trino}:8080" --user publisher --execute 'SELECT count(*) FROM virtual.api_publish.wells'
    Write-Output "UID CHECK PASS: both images ran as $uid"
} catch {
    & $Engine logs $api
    & $Engine logs $trino
    throw
} finally {
    foreach ($container in @($api, $trino)) {
        & $Engine container inspect $container 2>$null | Out-Null
        if ($LASTEXITCODE -eq 0) { & $Engine rm -f $container | Out-Null }
    }
    Pop-Location
}

