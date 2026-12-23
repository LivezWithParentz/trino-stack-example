# Connector handover

## Architecture and supported behavior

The `protocol` Maven module owns YAML settings, OData URL handling, EDMX discovery, OAuth client credentials and bounded HTTP response handling. It has no Trino dependency. The `connector` module contains the Trino 484 SPI adapter, handles, planner rules and page source. It uses the same Trino lifecycle pattern as the [official Example HTTP connector](https://github.com/trinodb/trino/blob/484/docs/src/main/sphinx/develop/example-http.md).

Each table scan uses one worker split. A pooled HTTP client fetches one page at a time. The page source interrupts in-flight requests on close. The scan has limits of 8 MiB and 10,000 rows per response and 100,000 pages. A projection-free count uses one source field when pushdown is enabled. Metadata is cached per catalog and process. Reads are subject to the OData server's consistency semantics across pages.

Pushdown covers physical column selection, single-range or equality predicates on integers, decimals and dates, and conjunctions. Business Central uses one filtered property per request. SQL strings, multi-range predicates, null tests, unsupported expressions, joins, aggregations and ordering remain in Trino. A simple SQL limit directly above an unfiltered scan can use `$top`, with the same limit enforced locally. Unresolved filters remain between the scan and limit. Provider semantics should be validated before enabling pushdown on a new endpoint.

Supported EDM scalars include strings, booleans, signed integer types, byte, fixed decimal, finite floating point, date, millisecond-aligned date-time with offset, GUID and base64 binary. Decimal conversion is exact, including strings returned with `IEEE754Compatible=true`. Column values that overflow, lose precision, or violate declared nullability fail the query. An absent projected property fails explicitly. Complex properties, collections, inherited entity types and navigation queries are unsupported. Use explicit field mappings to exclude unsupported properties. The date-time mapping normalizes to UTC with millisecond precision and fails on finer values.

## Configuration reference

Set `connector.name=odata` and `odata.config=/absolute/path/catalog.yaml` in each Trino catalog file. A catalog represents a single service root and optional company. Create additional catalogs for additional companies or independent credentials. YAML scalar values expand `${UPPER_CASE_NAME}` environment variables on each node.

| Setting | Behavior |
| --- | --- |
| `profile` | `generic` by default. `business-central` requires `company` and OAuth and restricts filter combinations. |
| `mode` | `allowlist` by default. It discovers metadata and exposes explicitly named sets. `automatic` discovers all entity sets. `manual` uses only explicit entities and fields. |
| `schema` | SQL schema name, default `odata`. |
| `service` | OData V4 service root, including any environment path segments. |
| `company` | Optional exact company name. Encoded as an OData company selector. |
| `entities` | SQL alias to source entity mappings. Leave absent in automatic mode. |
| `entities.<alias>.source` | Exact OData entity set name. |
| `entities.<alias>.fields` | Optional SQL column alias to `{source, type, precision, scale, nullable}` mapping. Required and nonempty for manual mode. |
| `pushdown` | Defaults to `false`. Enable after comparing representative queries against a pushdown-disabled catalog. |
| `allowHttp` | Defaults to `false`. Enable for local synthetic fixtures only. |
| `metadataTtlSeconds` | Per-process discovery cache TTL, default 300 seconds. |
| `timeoutSeconds` | Connection and request timeout, default 30 seconds, maximum 120. |
| `oauth` | Omit for anonymous access. Otherwise supply `endpoint`, `clientId`, `secret` and `scope`. |

Automatic SQL identifiers are lowercase and split common camel-case names. Invalid source identifiers and collisions fail discovery. Set explicit SQL aliases for ordinary naming collisions. Manual mappings must declare an EDM type and decimal precision and scale where applicable. Allowlist field mappings validate the source type, use advertised fixed decimal facets when available, and can supply facets when the Page exposes a variable decimal scale. An unsupported source type raises an error when Trino resolves its column metadata.

## Business Central setup

1. In the target Business Central environment, publish each approved Page through **Web Services** and capture the exact service name and OData V4 URL. Confirm that the Page has the intended fields and company scope. [Publish Business Central objects as web services](https://learn.microsoft.com/en-us/dynamics365/business-central/across-how-publish-web-service)
2. Register the application in Microsoft Entra ID and grant the Dynamics 365 Business Central **application** permission `API.ReadWrite.All` with admin consent for API and web service access. The connector uses the Business Central `.default` scope and tenant-specific token endpoint. The automation permission is only relevant when calling automation endpoints. [Microsoft service-to-service authentication](https://learn.microsoft.com/en-us/dynamics365/business-central/dev-itpro/administration/automation-apis-using-s2s-authentication)
3. Enable the client ID under **Microsoft Entra Applications** in Business Central. Apply a dedicated permission set with execute access to approved Page objects and read access to the underlying table data, scoped to the approved companies. Assess Page code and dependent permissions in the target environment. [Microsoft service-to-service authentication](https://learn.microsoft.com/en-us/dynamics365/business-central/dev-itpro/administration/automation-apis-using-s2s-authentication)
4. Populate the template variables through your deployment configuration and secret store. Tenant and environment values used in URLs must be valid URL segments. Supply the exact company and published service names. Configure a second, temporary catalog to compare pushdown behavior before enabling it on the primary catalog. [Business Central OData filter expressions](https://learn.microsoft.com/en-us/dynamics365/business-central/dev-itpro/webservices/use-filter-expressions-in-odata-uris)

### Standalone endpoint validation

Build with Maven, configure the expected environment variables and run the following from `odata/`. The utility shares the production protocol library and prints stage results without source values or credentials.

```powershell
java -cp "connector/target/plugin/*" example.odata.ValidateEndpoint deploy/business-central.example.yaml ledger_entries
```

Run it against a representative Page with enough rows to generate a continuation and at least one populated date or numeric property. A sparse or small Page can pass access while leaving filter or pagination unverified. Perform this check with an authorized application and network connection.

## Existing Trino cluster

Use Trino 484 with a supported 64-bit Java 25 runtime. Copy the connector JAR and each JAR in `connector/target/plugin/` into the same new `plugin/odata/` directory on every coordinator and worker. Alternatively, build and publish the plugin-only image using `docker build --target plugin -f odata/Containerfile -t <approved-image> odata`. The corresponding Kubernetes patch expects that image.

Install the catalog properties and mount the YAML at the same absolute path on all nodes. Provide workload identity to your secret manager and inject the application client secret through the approved external secret integration. Configure company and Page values, outbound DNS and HTTPS, network policy, proxy if applicable, and a JVM trust store if a private CA is required. Validate Trino user authentication and access-control rules before enabling the catalog. Roll out a canary and use the standalone validator and integration queries against authorized test sources. Rebuild and verify the plugin whenever you change the Trino release.

### Kubernetes and OpenShift

The [workload patch](../deploy/cluster/deployment-patch.yaml) and [settings ConfigMap](../deploy/cluster/business-central-settings.example.yaml) are examples for an existing cluster. Replace the image with your registry digest. Merge the patch into both coordinator and worker manifests using the actual workload and container names. Create the `odata-settings` ConfigMap with key `business-central.yaml` from the YAML template, and the `odata-catalog` ConfigMap from [the catalog properties](../deploy/business-central.properties). Add the [non-secret settings](../deploy/cluster/business-central-settings.example.yaml) and provision `business-central-credentials/client-secret` through your approved secret store. If the cluster already projects its catalog directory, add the catalog file to that projection.

The patch uses a non-root pod and leaves UID assignment to OpenShift. Ensure the image and existing Trino data volumes permit the assigned UID to write the configured node data and log directories. Preserve the cluster's startup command, writable volumes, service discovery and existing catalogs. Validate with server-side dry run and check SCC admission, file permissions and query execution with the deployment's service account. Restart the affected pods when the catalog changes or the environment-injected secret rotates.

## Security and troubleshooting

The connector exposes read-only Trino operations. Source data requests use GET. OAuth token requests go to the configured token endpoint. HTTPS is required by default. Redirects are disabled and continuations must match the original collection origin and path. XML parsing rejects DTDs and external entities. Client errors omit OAuth values and response bodies. Keep Trino HTTP and Java HTTP payload or header tracing disabled in enterprise workloads.

A shared Business Central application identity does not carry the individual Trino consumer's permissions. Grant minimal source rights and enforce catalog, schema, table, row and column access through approved Trino access-control policies. Restrict workload egress to approved sources and token endpoints. [Trino security documentation](https://trino.io/docs/current/security.html)

| Symptom | Check |
| --- | --- |
| Connector absent | Verify the matched Trino release, plugin directory, JAR set, service descriptor and startup logs on all nodes. |
| Metadata or table access fails | Run the endpoint validator. Check token audience, expiration, consent, exact Page and company names, privileges, endpoint root and certificate trust. |
| Table appears but column discovery fails | Check for an unsupported EDM type, identifier collision or variable-scale decimal without declared facets. |
| Collection request fails after several pages | Check source throttling, timeouts, response size and continuation origin and path. The client retries selected transient statuses twice and honors Retry-After delays up to five seconds. |
| SQL with a filter differs after enabling pushdown | Disable pushdown and verify the exact provider version's comparison semantics before enabling it again. |
| Local stack never becomes ready | Inspect `compose ps` and `compose logs trino`. Check container CPU and memory, port conflicts and bind mounts. |
