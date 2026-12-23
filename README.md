# Trino Data Virtualization Stack

Trino presents data from independent databases through a single SQL engine. Quarkus serves Trino Data Studio and a REST API for published datasets. Studio lets operators browse source metadata, validate and preview SQL, save views, and test their REST endpoints from the browser.

The [Trino OData V4 connector](odata/README.md) includes a separate Compose demo for live queries against synthetic Business Central Pages and a PostgreSQL reference catalog. Start it with `./odata/start.ps1` or `sh ./odata/start.sh`. The connector guide includes [example SQL](odata/demo/queries.sql) and [Business Central setup and cluster deployment](odata/docs/HANDOVER.md).

## Architecture

![BCER architecture diagram showing Trino Data Studio, REST data services, federated SQL, source databases, and persistent view storage](docs/architecture-overview.png)

The diagram shows SQL Server as the second source in the proposed architecture. The current Compose stack uses two independent PostgreSQL databases.

```mermaid
flowchart LR
    Browser["Browser · Trino Data Studio"] --> API["Quarkus · Studio and REST API"]
    Clients["REST clients"] --> API
    API -->|JDBC| Trino["Trino coordinator"]
    Trino --> Assets["assets · PostgreSQL"]
    Trino --> Registry["registry · PostgreSQL"]
    Trino --> Virtual["virtual · Hive file metastore"]
    Virtual --> Volume["Persistent view storage"]
```

| Component | Responsibility |
| --- | --- |
| Quarkus and Studio | The Java 25 application serves the React and Monaco frontend, runs JDBC queries, and exposes REST endpoints, OpenAPI, and health probes. |
| Trino | The coordinator uses read-only source credentials to query PostgreSQL. Views join source data at query time. |
| Source catalogs | `assets` contains wells and facilities. `registry` contains operators and permits. Local Compose seeds both databases with synthetic energy-sector data. |
| View catalog | `virtual` stores SQL view definitions in a Hive file metastore. The local `view-store` volume keeps definitions across coordinator replacements. |
| Startup publisher | The one-shot `publish` service checks cross-source queries and initializes the publishing and workbench schemas and the `wells` view. |

Views run with `SECURITY INVOKER`. The REST API discovers eligible views in `virtual.api_publish` on each request, so saving a view there can publish it without rebuilding Quarkus. Views saved in `virtual.workbench` stay available for SQL use. Studio and the public dataset API use separate JDBC identities with different Trino privileges.

## Run locally

Use a Linux container engine with Docker Compose v2, or Podman with the Docker Compose v2 provider. On Windows or macOS, start the Podman machine first if you use Podman. Allow around 6 GB of VM memory for the two PostgreSQL instances and at least 8 GB of free disk space for image pulls, build layers and volumes. The API builds inside a container, so the host needs Java 25 only for direct Maven builds.

From the repository root, create `.env` once from the sample and replace the four placeholder passwords.

```powershell
Copy-Item .env.example .env
podman compose up --build -d
```

For Docker, run `docker compose up --build -d` after the same configuration step. If Podman reports a missing Compose provider, install Docker Compose v2 as a standalone provider or point `PODMAN_COMPOSE_PROVIDER` at its executable. `podman compose config --quiet` validates the Compose configuration without printing credentials.

| URL | Purpose |
| --- | --- |
| [Trino Data Studio](http://127.0.0.1:8081/studio/) | Browse catalogs and publish or edit SQL views |
| [Swagger UI](http://127.0.0.1:8081/q/swagger-ui/) | Run the generic API from a browser |
| [Datasets](http://127.0.0.1:8081/api/v1/datasets) | List views with eligible paging keys |
| [Wells](http://127.0.0.1:8081/api/v1/data/wells) | Read the initial published dataset |
| [OpenAPI](http://127.0.0.1:8081/q/openapi) | Generic API specification |
| [Liveness](http://127.0.0.1:8081/q/health/live) and [readiness](http://127.0.0.1:8081/q/health/ready) | Check the API process and upstream publishing schema |
| [Trino UI](http://127.0.0.1:8080/ui/) | Inspect query history, using a local Trino username |

The databases have internal ports only. Trino and Quarkus bind to loopback on the host. Local Trino HTTP access is unauthenticated. On first boot, database health checks wait for each fixture to initialize. Trino must become healthy and the bootstrap service must verify source federation and publish `wells` before the API starts. An exited `publish` container with code 0 is expected. If startup fails, inspect `podman compose ps -a` and `podman compose logs assets registry trino publish api`. An existing database volume retains its original credentials. Changing `.env` for an existing fixture requires updating the database credentials or performing a fixture reset.

## Trino Data Studio

Open [Trino Data Studio](http://127.0.0.1:8081/studio/) to browse real Trino objects, edit views in Monaco, validate and preview SQL, and test published REST endpoints. The Compose API service explicitly enables Studio for the loopback demo. Studio is disabled by default outside the local Compose configuration. See the [walkthrough and validation record](docs/UI_DEMO.md) for the workflow, local frontend builds and access boundaries.

## Publish and query

- `GET /api/v1/datasets` lists published datasets with their column names and Trino types.
- `GET /api/v1/datasets/{name}` returns a single dataset definition.
- `GET /api/v1/data/{name}?limit=2&offset=0&status=Active` returns a page with `dataset`, `limit`, `offset`, `count` and `data`. The count is for that page.

Use lowercase letters, digits and underscores for view names, starting with a letter. The view must expose a unique, non-null integer `id`. The API checks the column type. The publisher is responsible for uniqueness and non-nullability, which the fixture enforces using source primary keys and many-to-one joins. Each page is ordered by `id`. Limit defaults to 100 and accepts 1 through 1000. Offset defaults to 0 and accepts up to 100,000. A text `status` column enables exact equality filtering. Invalid input returns 400, an unknown dataset returns 404, upstream failures return 503 and a Trino query deadline returns 504. Nulls stay null, decimal values retain their precision in the JSON response, and temporal values use Trino's string representation.

Follow the [demo walkthrough](docs/DEMO.md) to add the facilities view with SQL and query it through the existing API container. The Hive metastore stores the view definitions on disk. See [validation results](docs/RESULTS.md) for the checks performed against that storage.

## Test and shut down

```powershell
Push-Location api
.\mvnw.cmd -B clean package
Pop-Location

.\scripts\smoke.ps1 -Engine podman
.\scripts\check-uid.ps1 -Engine podman
podman compose down
```

The smoke test uses the synthetic stack, republishes the facilities fixture and temporarily updates a source row. Use `-Engine docker` with Docker Compose. On Linux, `cd api && sh ./mvnw -B clean package` runs the build. To deliberately delete the two database volumes and all published views, use `.\scripts\reset.ps1 -Engine podman -DeleteFixtureVolumes`.

## Deploying to OpenShift

The [OpenShift templates and deployment guide](deploy/openshift/README.md) provide internal Services, a single Trino coordinator, a Quarkus Deployment, health probes, and a PVC. Adapt them for the target namespace.

- **Images and data sources.** Push the API and Trino images to an approved registry and use their published digests in the manifests. Replace the Compose database fixtures with reachable source databases. Configure JDBC endpoints, TLS trust, read-only credentials in a Secret, and any source schema differences in the view SQL.
- **Persistent views.** Select a StorageClass and verify that the namespace-assigned UID and GID can write to the PVC. Apply the reviewed publishing SQL after Trino starts. Test that views survive a coordinator replacement and arrange backups. A multi-node deployment needs a supported shared metastore and storage design.
- **Access and networking.** Adjust NetworkPolicies for cluster DNS and source egress. Keep Studio disabled for shared access until authenticated identities and authorization are in place. Use port-forwarding for controlled validation.
- **Cluster verification.** Confirm image pulls, restricted-v2 admission, PVC permissions, probes, and source reachability in the target namespace. The current [validation results](docs/RESULTS.md) cover local execution and manifest schema checks.
