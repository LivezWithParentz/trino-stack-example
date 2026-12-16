param(
    [ValidateSet('docker', 'podman')][string] $Engine = 'docker',
    [string] $Api = 'http://127.0.0.1:8081'
)

$ErrorActionPreference = 'Stop'
$enginePath = (Get-Command $Engine -ErrorAction Stop).Source

function Compose {
    & $enginePath compose @args
    if ($LASTEXITCODE -ne 0) { throw "Compose failed: $args" }
}

function Sql([string] $Query) {
    Compose exec -T trino trino --server http://localhost:8080 --user publisher --output-format TSV --execute $Query
}

function Assert([bool] $Condition, [string] $Message) {
    if (-not $Condition) { throw $Message }
}

function Status([string] $Path) {
    try {
        [int](Invoke-WebRequest -UseBasicParsing -Uri "$Api$Path" -TimeoutSec 20).StatusCode
    } catch {
        if (-not $_.Exception.Response) { throw }
        [int]$_.Exception.Response.StatusCode
    }
}

function Wait-Ready {
    for ($attempt = 0; $attempt -lt 60; $attempt++) {
        try {
            if ((Status '/q/health/ready') -eq 200) { return }
        } catch {
            # The service may be restarting.
        }
        Start-Sleep -Seconds 2
    }
    throw 'Readiness deadline exceeded'
}

function ApiGet([string] $Path) {
    Invoke-RestMethod -Uri "$Api$Path" -TimeoutSec 20
}

function CheckTimeout {
    $timeoutCount = "SELECT count(*) FROM system.runtime.queries WHERE state = 'FAILED' AND error_code = 'EXCEEDED_TIME_LIMIT'"
    $beforeTimeout = [int](Sql $timeoutCount)
    $job = Start-Job -ArgumentList $enginePath, (Get-Location).Path -ScriptBlock {
        param($Runtime, $Root)
        Set-Location -LiteralPath $Root
        & $Runtime compose exec -T assets psql -U postgres -d assets -v ON_ERROR_STOP=1 -c 'BEGIN; LOCK TABLE public.wells IN ACCESS EXCLUSIVE MODE; SELECT pg_sleep(25); ROLLBACK;'
        if ($LASTEXITCODE -ne 0) { throw 'PostgreSQL lock fixture failed' }
    }
    try {
        $locked = $false
        for ($attempt = 0; $attempt -lt 15; $attempt++) {
            $result = Compose exec -T assets psql -U postgres -d assets -Atc "SELECT count(*) FROM pg_locks WHERE relation = 'public.wells'::regclass AND mode = 'AccessExclusiveLock' AND granted"
            if ($result -eq '1') { $locked = $true; break }
            Start-Sleep -Seconds 1
        }
        Assert $locked 'PostgreSQL lock fixture did not acquire its lock'
        Assert ((Status '/api/v1/data/wells') -eq 504) 'Expected HTTP 504 while the source table was locked'
        Assert ([int](Sql $timeoutCount) -gt $beforeTimeout) 'Trino did not report a terminated timed-out query'
    } finally {
        Wait-Job $job -Timeout 30 | Out-Null
        try { Receive-Job $job -ErrorAction Stop | Out-Null }
        finally { Remove-Job $job -Force }
    }
    Assert ((ApiGet '/api/v1/data/wells').count -eq 5) 'API did not recover after lock release'
}

Push-Location (Join-Path $PSScriptRoot '..')
try {
    Wait-Ready
    Assert ((Status '/q/health/live') -eq 200) 'Liveness failed'
    Assert ((Status '/q/openapi') -eq 200) 'OpenAPI failed'
    Assert ((Status '/q/swagger-ui/') -eq 200) 'Swagger UI failed'
    $catalogs = @(Sql 'SHOW CATALOGS')
    foreach ($catalog in @('assets', 'registry', 'virtual')) {
        Assert ($catalogs -contains $catalog) "Missing Trino catalog $catalog"
    }
    $join = Sql 'SELECT count(*) FROM assets.public.wells w JOIN registry.public.operators o ON w.operator_id = o.operator_id'
    Assert ($join -eq '3') 'Unexpected direct federated join count'
    $definition = (Sql 'SHOW CREATE VIEW virtual.api_publish.wells') -join ' '
    Assert ($definition -match '(?i)SECURITY INVOKER' -and $definition -match 'assets' -and $definition -match 'registry') 'Unexpected wells view definition'
    $metadata = ApiGet '/api/v1/datasets/wells'
    Assert (($metadata.columns.name -join ',') -eq 'id,well_name,status,operator_name') 'Unexpected wells metadata'
    $wells = ApiGet '/api/v1/data/wells'
    Assert ($wells.limit -eq 100 -and $wells.offset -eq 0 -and $wells.count -eq 5) 'Unexpected page envelope'
    Assert (($wells.data.id -join ',') -eq '1,2,3,4,5') 'Unexpected seeded IDs'
    Assert ($wells.data[0].operator_name -eq 'Synthetic North Energy') 'Wrong joined operator'
    Assert ($null -eq $wells.data[3].operator_name -and $null -eq $wells.data[3].status) 'Expected JSON null fields'
    Assert (((ApiGet '/api/v1/data/wells?status=Active').data.id -join ',') -eq '1,3,5') 'Filter mismatch'
    Assert (((ApiGet '/api/v1/data/wells?limit=2&offset=2').data.id -join ',') -eq '3,4') 'Pagination mismatch'
    Assert ((ApiGet '/api/v1/data/wells?offset=5').count -eq 0) 'Out-of-range page should be empty'
    Assert ((ApiGet '/api/v1/data/wells?status=Active%27%20OR%20%271%27%3D%271').count -eq 0) 'Filter was not treated as a literal'
    Assert ((Status '/api/v1/data/unknown_well') -eq 404) 'Unknown view should return 404'
    foreach ($path in @('/api/v1/data/wells%3Bdrop', '/api/v1/data/wells?limit=1001',
            '/api/v1/data/wells?offset=-1', '/api/v1/data/wells?limit=1&limit=2',
            '/api/v1/data/wells?sort=id')) {
        Assert ((Status $path) -eq 400) "Expected HTTP 400 for $path"
    }

    Sql 'DROP VIEW IF EXISTS virtual.api_publish.facilities' | Out-Null
    Assert ((Status '/api/v1/datasets/facilities') -eq 404) 'Facilities already published'
    $apiId = Compose ps -q api
    Assert (-not [string]::IsNullOrWhiteSpace($apiId)) 'API container ID is missing'
    Compose run --rm --no-deps --entrypoint /usr/bin/trino publish --server http://trino:8080 --user publisher --file /sql/002-add-view.sql
    Assert (((ApiGet '/api/v1/datasets').name -join ',') -eq 'facilities,wells') 'New view not discovered'
    Assert (((ApiGet '/api/v1/data/facilities').data.id -join ',') -eq '101,102,103') 'New view output mismatch'
    Assert ((Status '/api/v1/data/facilities?status=Active') -eq 400) 'Unsupported filter should return 400'

    Compose restart trino
    Wait-Ready
    Assert ((ApiGet '/api/v1/data/facilities').count -eq 3) 'View did not survive Trino restart'
    Compose up -d --force-recreate --no-deps trino
    Wait-Ready
    Assert ((Compose ps -q api) -eq $apiId) 'API container changed'
    Assert (((Sql "SELECT table_name FROM virtual.information_schema.views WHERE table_schema = 'api_publish' ORDER BY table_name") -join ',') -eq 'facilities,wells') 'Views missing after coordinator recreation'
    Assert (((Sql 'SHOW CREATE VIEW virtual.api_publish.facilities') -join ' ') -match 'SECURITY INVOKER') 'View DDL lost on recreation'
    Assert ((ApiGet '/api/v1/data/facilities').count -eq 3) 'Persisted view did not return data'
    Assert ((ApiGet '/api/v1/data/wells').count -eq 5) 'Initial view lost on recreation'

    try {
        Compose exec -T registry psql -U postgres -d registry -v ON_ERROR_STOP=1 -c "UPDATE operators SET operator_name = 'Synthetic North Energy Updated' WHERE operator_id = 10"
        Assert ((ApiGet '/api/v1/data/wells?limit=1').data[0].operator_name -eq 'Synthetic North Energy Updated') 'Source update did not reach the API'
    } finally {
        Compose exec -T registry psql -U postgres -d registry -v ON_ERROR_STOP=1 -c "UPDATE operators SET operator_name = 'Synthetic North Energy' WHERE operator_id = 10"
    }

    CheckTimeout
    Write-Output 'SMOKE PASS: federation, API, live publication, view persistence, source update and timeout'
} finally {
    Pop-Location
}

