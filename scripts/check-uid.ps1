param([ValidateSet('docker', 'podman')][string] $Engine = 'docker')
$ErrorActionPreference = 'Stop'
$uid = '1001230000:0'
$suffix = [Guid]::NewGuid().ToString('N').Substring(0, 8)
$api = "energy-api-uid-$suffix"
$trino = "energy-trino-uid-$suffix"
$store = "energy-view-uid-$suffix"

function Compose {
    & $Engine compose @args
    if ($LASTEXITCODE -ne 0) { throw "Compose failed: $args" }
}

function Wait-Http([string] $Url, [switch] $TrinoStartingCheck) {
    for ($attempt = 0; $attempt -lt 60; $attempt++) {
        $body = & $Engine compose exec -T trino curl --max-time 10 -fsS $Url 2>$null
        if ($LASTEXITCODE -eq 0) {
            if (-not $TrinoStartingCheck -or (($body -join '') | ConvertFrom-Json).starting -eq $false) {
                return
            }
        }
        Start-Sleep -Seconds 2
    }
    throw "Readiness deadline exceeded for $Url"
}

Push-Location (Join-Path $PSScriptRoot '..')
try {
    & $Engine volume create $store | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not create an isolated UID-check volume' }
    Compose run -d --no-deps --name $api --user $uid --cap-drop ALL -e QUARKUS_PROFILE=prod -e STUDIO_ENABLED=false api | Out-Null
    Wait-Http "http://${api}:8080/q/health/ready"
    $swaggerStatus = Compose exec -T trino curl --max-time 10 -sS -o /dev/null -w '%{http_code}' "http://${api}:8080/q/swagger-ui/"
    if ($swaggerStatus -ne '404') { throw 'Swagger UI was exposed in the production profile' }
    foreach ($path in @('/studio/', '/api/v1/studio/catalogs')) {
        $status = Compose exec -T trino curl --max-time 10 -sS -o /dev/null -w '%{http_code}' "http://${api}:8080$path"
        if ($status -ne '404') { throw "Studio feature flag failed to hide $path" }
    }
    Compose run -d --no-deps --name $trino --user $uid --cap-drop ALL --volume "${store}:/data/trino/warehouse" trino | Out-Null
    Wait-Http "http://${trino}:8080/v1/info" -TrinoStartingCheck
    $server = "http://${trino}:8080"
    Compose exec -T trino trino --server $server --user publisher --execute 'CREATE SCHEMA virtual.api_publish'
    Compose exec -T trino trino --server $server --user publisher --execute 'CREATE VIEW virtual.api_publish.uid_check SECURITY INVOKER AS SELECT well_id AS id FROM assets.public.wells'
    $rows = Compose exec -T trino trino --server $server --user publisher --output-format TSV --execute 'SELECT count(*) FROM virtual.api_publish.uid_check'
    if ($rows -ne '5') { throw 'Arbitrary-UID Trino did not read the view it wrote' }
    Write-Output "UID CHECK PASS: both images ran as $uid"
} catch {
    & $Engine logs --tail 20 $api
    & $Engine logs --tail 30 $trino
    throw
} finally {
    foreach ($container in @($api, $trino)) {
        & $Engine container inspect $container 2>$null | Out-Null
        if ($LASTEXITCODE -eq 0) { & $Engine rm -f $container | Out-Null }
    }
    & $Engine volume inspect $store 2>$null | Out-Null
    if ($LASTEXITCODE -eq 0) { & $Engine volume rm $store | Out-Null }
    Pop-Location
}

