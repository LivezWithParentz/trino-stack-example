# Validation results

Validation ran on Windows x64 on December 15, 2026, with a Podman WSL 2 machine. The Podman Windows client was 6.2.0, the Linux engine was 6.2.1, and the standalone Compose provider was Docker Compose v2.40.3. The WSL guest reported about 7.7 GiB of RAM.

## Versions

| Component | Observed version |
| --- | --- |
| Windows build JDK | Microsoft OpenJDK 21.0.13.1+2 |
| API container JDK | Red Hat OpenJDK 21.0.13.1+2 |
| Quarkus and Maven Wrapper distribution | 3.40.2 and 3.9.11 |
| Trino and JDBC driver | 484 |
| Trino container JDK | Corretto 25.0.5.1+2, supplied by the official image |
| PostgreSQL fixtures | 17.10 |
| Kubernetes schema checker | kubeconform 0.7.0 |

## Local checks

| Command or check | Result |
| --- | --- |
| `.\mvnw.cmd -B -ntp clean package` from `api` using Java 21 | PASS. Five tests passed, with zero failures, errors, or skips. The Quarkus fast-jar built. |
| `podman compose config --quiet` | PASS. |
| `podman compose up --build -d` | PASS. Both application images built, both PostgreSQL fixtures seeded, Trino became healthy, and the one-shot publisher exited successfully before the API started. |
| `podman compose up -d --no-build` | PASS. Startup ran the publisher again, kept the already-running API, and retained the later facilities view. |
| PostgreSQL privilege checks on `wells` and `operators` | PASS. Both source reader roles had SELECT, and neither had INSERT, UPDATE or DELETE on the tested relation. |
| Direct bootstrap join and HTTP read | PASS. The cross-catalog inner join matched three records. The published left join returned five records through the API, with JSON nulls for the expected unmatched operator and missing status. |
| `.\scripts\smoke.ps1 -Engine podman` | PASS. Swagger UI, OpenAPI, health, metadata, filtered and paged results, invalid input and unknown views passed. The second view appeared through the unchanged API container. Both views survived a Trino restart and coordinator replacement. |
| Source update and timeout in the smoke test | PASS. An operator update appeared immediately and was restored. A PostgreSQL lock caused HTTP 504 and a new Trino `EXCEEDED_TIME_LIMIT` query record. The API recovered after the lock was released. |
| `.\scripts\check-uid.ps1 -Engine podman` | PASS after updating the check to wait for Trino to report `starting=false`. Both images ran as UID 1001230000 and GID 0 with all capabilities dropped. The API was ready with Swagger UI disabled in its production profile. Trino created a schema and view on an isolated volume and queried all five source wells. |
| `kubeconform -strict -summary deploy/openshift` | PASS. Nine resources valid across three files. |

## Deployment boundaries

- Both sources use separate PostgreSQL 17.10 instances. SQL Server and Oracle connectivity were not exercised. The Oracle connector has a disabled template.
- The view catalog is a single-node Hive file metastore. The local named volume held the .trinoSchema files for both views after coordinator replacement. The smoke test queried the surviving views through Trino and the API without running bootstrap. The OpenShift template mounts a PVC at the same path. Storage-class permissions, backups, and pod replacement with the real PVC require validation in the target namespace.
- OpenShift SCC admission, target DNS, registry access, source egress and TLS were not run. No remote cluster was used. Adapt the manifests and check the target-cluster items in the [handover](../deploy/openshift/README.md).
- Docker Compose v2.40.3 was exercised as the provider against Podman. A Docker Engine was not tested independently.

