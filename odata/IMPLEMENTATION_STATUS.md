# Implementation status

| Work package | Implementation and evidence |
| --- | --- |
| 1. Connector foundation | Java 25 Maven reactor, independent protocol module, Trino 484 native plugin, one split per scan and packaged runtime dependencies. Trino loaded three OData catalogs in the local Compose demonstration. |
| 2. Mock service | Deterministic financial ledger, accounts, vendors and departments. Service document, EDMX, company paths, selection, comparisons, top, continuation links, OAuth checks and configurable transient errors. |
| 3. Authentication | Anonymous and client credentials modes. Cached token expiry, coordinated refresh, one retry after an unauthorized response, and mock issuer. Concurrent refresh and throttling checked by JUnit. |
| 4. Metadata | Manual, allowlist and automatic modes, exact source field names, normalized SQL aliases, collision checking, metadata cache and secure XML processing. |
| 5. Query execution | Incremental async page source, bounded responses, cancellation, exact decimals and explicit conversion errors. Handle round-trips verified with Jackson and local Trino task dispatch. A direct CREATE TABLE probe returned NOT_SUPPORTED. |
| 6. Pushdown | Projection, verified integer/decimal/date comparisons, provider-aware conjunctions, and limited `$top` for unfiltered scans. The integration script checks result equivalence with residual expressions and pushdown disabled. |
| 7. Demo | Isolated Compose environment and Windows/Linux launchers. Demo SQL exercises the PostgreSQL reference join. |
| 8. Enterprise adaptation | Business Central template, standalone validator, configuration guide, and Kubernetes/OpenShift workload patch. The validator passed against the protected mock. Trino started under a non-root arbitrary UID with dropped capabilities. Target access and OpenShift admission still require authorized environments. |
| 9. Testing and performance | Ten connector JUnit tests and the Compose integration suite passed under Java 25. All three benchmark pairs returned the same 2,500 SQL rows. Pushdown reduced collection requests from 100 to 3 per query. See [benchmark evidence](docs/BENCHMARK.md). |
| 10. Handover | [Quick start](README.md), [configuration and deployment](docs/HANDOVER.md), and [dependency and licensing inventory](docs/DEPENDENCIES.md). |

The repository's existing Quarkus API now targets Java 25 and uses the Trino 484 SQL parser. Eight existing Maven tests passed, and the Studio frontend and fast-jar built in the Java 25 container image. On the original Compose stack, Studio returned HTTP 200, application readiness was UP, and the wells REST endpoint returned data.

The demo validates a single Trino node acting as coordinator and worker. A separate multi-node deployment, target Business Central environments, and target OpenShift admission remain unverified. There is no source snapshot guarantee across continuation pages or source-side write support.
