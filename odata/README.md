# Trino OData V4 connector

Query OData entity collections directly from Trino, including company-scoped Business Central published Pages. This reference implementation uses Trino 484 and Java 25 and provides an end-to-end demo with synthetic data. The Trino plugin sends requests directly to the source. A PostgreSQL catalog supplies independent reference data for a federated join.

## Quick start

From the repository root, use Docker Compose v2. Substitute Podman with a Compose provider using `-Engine podman` on Windows or `CONTAINER_ENGINE=podman` on Linux. Start the Podman machine first if it runs in a VM. The first build downloads Maven dependencies and container images.

```powershell
.\odata\start.ps1
python .\odata\demo\check.py
```

```sh
sh ./odata/start.sh
python3 ./odata/demo/check.py
```

Trino listens on `http://localhost:18080`. Connect with a Trino 484 CLI and user `odata-demo`, or use the container's CLI with `docker compose -f odata/compose.yaml exec trino trino`. Run [demo/queries.sql](demo/queries.sql) from top to bottom for a roughly 15-minute walkthrough.

1. Inspect the `finance` schema and `ledger_entries` decimal column.
2. Retrieve a few rows, then use `EXPLAIN` for the numeric range query.
3. Aggregate all 100,000 entries to exercise continuation pages and exact decimal conversion.
4. Query the protected account Page using the local OAuth server.
5. Run the cross-catalog join to group ledger entries by PostgreSQL region.
6. Run the integration and benchmark script to compare results and source traffic with pushdown disabled.

The fixture also includes 250 accounts, 500 vendors and 20 departments. Demo endpoints and synthetic credentials are scoped to the local stack. Stop it with `docker compose -f odata/compose.yaml down`, or the corresponding Podman command.

## Build

The container build runs the Maven tests. For a direct build from the repository root, set `JAVA_HOME` to Java 25 and run `.\api\mvnw.cmd -B -f odata/pom.xml clean package` on Windows or `sh api/mvnw -B -f odata/pom.xml clean package` on Linux. The plugin JAR is `connector/target/trino-odata-1.0.0.jar` and its runtime dependencies are under `connector/target/plugin/`, both relative to this directory.

Start with the [Business Central template](deploy/business-central.example.yaml) and follow the [configuration and deployment guide](docs/HANDOVER.md). See [implementation status and validation evidence](IMPLEMENTATION_STATUS.md), [benchmark results](docs/BENCHMARK.md), and the [dependency and licensing inventory](docs/DEPENDENCIES.md).
