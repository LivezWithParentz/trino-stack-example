param(
    [ValidateSet('docker', 'podman')][string] $Engine = 'podman',
    [string] $Api = 'http://127.0.0.1:8081'
)
$ErrorActionPreference = 'Stop'
$enginePath = (Get-Command $Engine -ErrorAction Stop).Source
$studio = '/api/v1/studio'
$name = 'studio_test_' + [Guid]::NewGuid().ToString('N').Substring(0, 8)
$published = "$studio/views/virtual/api_publish/$name"
$data = "/api/v1/data/$name"
$join = 'SELECT w.well_id AS id, w.status, o.operator_name FROM assets.public.wells w LEFT JOIN registry.public.operators o ON w.operator_id = o.operator_id'

function Compose {
    & $enginePath compose @args
    if ($LASTEXITCODE) { throw "Compose failed: $args" }
}
function Assert([bool] $Condition, [string] $Message) {
    if (-not $Condition) { throw $Message }
}
function Call([string] $Path, [string] $Method = 'GET', $Body = $null, [int] $Expected = 200) {
    $options = @{ Uri = "$Api$Path"; Method = $Method; TimeoutSec = 25; UseBasicParsing = $true }
    if ($null -ne $Body) {
        $options.Body = ConvertTo-Json -Depth 10 -Compress -InputObject $Body
        $options.ContentType = 'application/json'
    }
    try {
        $response = Invoke-WebRequest @options
        Assert ([int]$response.StatusCode -eq $Expected) "Expected HTTP $Expected at $Path"
        if ($response.Headers['Content-Type'] -match 'json') { return ConvertFrom-Json $response.Content }
        return $response.Content
    } catch {
        if ($null -eq $_.Exception.Response -or [int]$_.Exception.Response.StatusCode -ne $Expected) { throw }
        Assert ($_.ErrorDetails.Message -notmatch 'java\.sql|io\.trino\.|jdbc:|connection-password') 'Raw upstream details leaked'
    }
}
function WaitReady {
    for ($attempt = 0; $attempt -lt 60; $attempt++) {
        try { Call '/q/health/ready' | Out-Null; return } catch { Start-Sleep -Seconds 2 }
    }
    throw 'Readiness deadline exceeded'
}
function VerifyTimeout {
    $job = Start-Job -ArgumentList $enginePath, (Get-Location).Path -ScriptBlock {
        param($Runtime, $Root)
        Set-Location -LiteralPath $Root
        & $Runtime compose exec -T assets psql -U postgres -d assets -v ON_ERROR_STOP=1 -c 'BEGIN; LOCK TABLE public.wells IN ACCESS EXCLUSIVE MODE; SELECT pg_sleep(23); ROLLBACK;'
        if ($LASTEXITCODE) { throw 'Timeout fixture did not complete' }
    }
    try {
        $locked = $false
        for ($attempt = 0; $attempt -lt 15; $attempt++) {
            $locked = (Compose exec -T assets psql -U postgres -d assets -Atc "SELECT count(*) FROM pg_locks WHERE relation = 'public.wells'::regclass AND mode = 'AccessExclusiveLock' AND granted") -eq '1'
            if ($locked) { break }
            Start-Sleep -Seconds 1
        }
        Assert $locked 'Source lock was not acquired'
        Call "$studio/queries/preview" POST @{sql=$join} 504 | Out-Null
    } finally {
        Wait-Job $job -Timeout 30 | Out-Null
        try { Receive-Job $job -ErrorAction Stop | Out-Null }
        finally { Remove-Job $job -Force }
    }
}
Push-Location (Join-Path $PSScriptRoot '..')
try {
    WaitReady
    Assert ((Call '/studio/') -match '/studio/assets/.*\.js') 'Studio did not load a bundled JavaScript asset'
    $catalogs = @(Call "$studio/catalogs")
    Assert ($catalogs -contains 'assets' -and $catalogs -contains 'registry' -and $catalogs -contains 'virtual') 'Catalog explorer mismatch'
    Assert (@(Call "$studio/catalogs/assets/schemas") -contains 'public') 'Schema explorer mismatch'
    $objects = @(Call "$studio/catalogs/assets/schemas/public/objects")
    Assert (@($objects | Where-Object { $_.name -eq 'wells' -and $_.type -eq 'BASE TABLE' -and -not $_.editable }).Count -eq 1) 'Source table listing mismatch'
    $columns = @(Call "$studio/catalogs/assets/schemas/public/objects/wells/columns")
    Assert ($columns.name -contains 'well_id') 'Source column listing mismatch'
    $existing = Call "$studio/views/virtual/api_publish/wells"
    Assert ($existing.editable -and $existing.ddl -match 'SECURITY INVOKER') 'Existing view could not be opened'
    Assert ((Call "$studio/queries/validate" POST @{sql=$join}).valid) 'Trino did not validate the join'
    $preview = Call "$studio/queries/preview" POST @{sql=$join; limit=2}
    Assert ($preview.rows.Count -eq 2 -and $preview.truncated -and $preview.columns.Count -eq 3) 'Bounded preview mismatch'
    $max = Call "$studio/queries/preview" POST @{sql='SELECT n FROM UNNEST(sequence(1, 600)) AS t(n)'; limit=500}
    Assert ($max.rows.Count -eq 500 -and $max.truncated) '500-row cap did not hold'
    Call "$studio/queries/preview" POST @{sql='SELECT 1'; limit=501} 400 | Out-Null

    $payload = @{catalog='virtual'; schema='api_publish'; name=$name; sql=$join}
    $apiId = Compose ps -q api
    $created = Call "$studio/views" POST $payload
    Assert ($created.endpoint -eq $data -and $created.publicationChecked) 'View was not published'
    Assert ((Call $data).count -eq 5) 'Federated API data mismatch'
    Call "$studio/views" POST $payload 409 | Out-Null
    $updated = Call $published PUT @{sql="$join WHERE w.well_id = 1"; expectedDefinitionHash=$created.definitionHash}
    Assert ($updated.definitionHash -ne $created.definitionHash -and (Call $data).count -eq 1) 'Replacement did not reach the API'
    Call $published PUT @{sql=$join; expectedDefinitionHash=$created.definitionHash} 409 | Out-Null
    Call $published PUT @{sql='SELECT missing_column FROM assets.public.wells'; expectedDefinitionHash=$updated.definitionHash} 400 | Out-Null
    Assert ((Call $data).count -eq 1 -and (Call $published).definitionHash -eq $updated.definitionHash) 'Failed validation replaced the view'
    Assert ((Compose ps -q api) -eq $apiId) 'API container changed during publication'

    $payload.schema = 'workbench'
    $workbench = Call "$studio/views" POST $payload
    Assert ($null -eq $workbench.endpoint) 'Workbench incorrectly published'
    Assert ((Call "$studio/views/virtual/workbench/$name").editable) 'Workbench view could not be reopened'
    foreach ($sql in @('DELETE FROM assets.public.wells', 'SELECT 1; SELECT 2',
        "SELECT * FROM TABLE(assets.system.query(query => 'SELECT 1'))",
        'WITH FUNCTION f(x int) RETURNS int RETURN x SELECT f(1)')) {
        Call "$studio/queries/validate" POST @{sql=$sql} 400 | Out-Null
    }
    Call "$studio/views" POST @{catalog='assets'; schema='public'; name=$name; sql='SELECT 1 AS id'} 403 | Out-Null
    Call "$studio/views" POST @{catalog='virtual'; schema='api_publish'; name='bad;name'; sql='SELECT 1 AS id'} 400 | Out-Null
    VerifyTimeout
    Compose restart trino api | Out-Null
    WaitReady
    Assert ((Call $published).editable -and (Call $data).count -eq 1) 'Saved view did not survive restarts'
    Assert ((Call "$studio/views/virtual/workbench/$name").editable) 'Workbench view did not survive restarts'
    Write-Output 'STUDIO SMOKE PASS: real metadata, preview, publishing, replacement, validation, timeout and persistence'
} finally {
    foreach ($schema in @('api_publish', 'workbench')) {
        Compose exec -T trino trino --user publisher --execute "DROP VIEW IF EXISTS virtual.$schema.$name" | Out-Null
    }
    Pop-Location
}

