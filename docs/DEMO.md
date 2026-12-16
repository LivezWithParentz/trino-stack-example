# Five-minute demo

Start the stack from the repository root using the [README](../README.md). The commands use Podman Compose. Substitute `docker compose` for Docker.

## 1. Inspect the federated view

```powershell
podman compose exec -T trino trino --user publisher --execute 'SHOW CATALOGS'
podman compose exec -T trino trino --user publisher --execute 'SHOW CREATE VIEW virtual.api_publish.wells'
podman compose exec -T trino trino --user publisher --execute "SELECT * FROM virtual.api_publish.wells ORDER BY id"
```

Wells 1 through 5 appear. Well 1 joins to Synthetic North Energy. Wells 4 and 5 have no matching operator, and well 4 also has a null status.

## 2. Query through Swagger UI

Open [Swagger UI](http://127.0.0.1:8081/q/swagger-ui/) and run `GET /api/v1/datasets`. On a fresh stack it lists `wells`. Expand `GET /api/v1/data/{name}`, select **Try it out**, enter `wells`, and set `status` to `Active`. The response returns IDs 1, 3 and 5. Clear the filter, set `limit=2` and `offset=2`, and run again to see IDs 3 and 4.

## 3. Publish a second view with SQL

```powershell
$apiBefore = podman compose ps -q api
podman compose run --rm --no-deps --entrypoint /usr/bin/trino publish --server http://trino:8080 --user publisher --file /sql/002-add-view.sql
Invoke-RestMethod http://127.0.0.1:8081/api/v1/datasets
(Invoke-RestMethod http://127.0.0.1:8081/api/v1/data/facilities).data
$apiBefore -eq (podman compose ps -q api)
```

The list now includes `facilities`. The three facility IDs are 101, 102 and 103. The last command confirms the API container stayed in place while the metadata changed.

## 4. Check persistence and a live source update

```powershell
podman compose up -d --force-recreate --no-deps trino
```

When [readiness](http://127.0.0.1:8081/q/health/ready) responds with 200, run the following. The Trino replacement does not run the publisher. Both views should still be present.

```powershell
podman compose exec -T trino trino --user publisher --execute "SELECT table_name FROM virtual.information_schema.views WHERE table_schema = 'api_publish' ORDER BY table_name"
Invoke-RestMethod http://127.0.0.1:8081/api/v1/data/facilities
```

Update and restore a synthetic operator directly in its source database. The API immediately reflects the edit.

```powershell
try {
    podman compose exec -T registry psql -U postgres -d registry -v ON_ERROR_STOP=1 -c "UPDATE operators SET operator_name = 'Synthetic North Energy Updated' WHERE operator_id = 10"
    (Invoke-RestMethod 'http://127.0.0.1:8081/api/v1/data/wells?limit=1').data
} finally {
    podman compose exec -T registry psql -U postgres -d registry -v ON_ERROR_STOP=1 -c "UPDATE operators SET operator_name = 'Synthetic North Energy' WHERE operator_id = 10"
}
```

