# Trino Data Studio

The studio runs at [http://127.0.0.1:8081/studio/](http://127.0.0.1:8081/studio/) after `podman compose up --build -d` from the repository root. It uses the existing Quarkus container, Trino coordinator, PostgreSQL fixtures and view volume. Compose enables it for the loopback demo. Set `STUDIO_ENABLED=false` in the local `.env` and rerun `podman compose up -d api` to hide the studio and its API. The Quarkus runtime default is disabled.

## Walkthrough

1. In **Explorer**, expand `assets` → `public` → `wells`. Inspect its columns and select **Preview** to read source rows.
2. Expand `virtual` → `api_publish` → `wells`. Select **Show DDL** to see Trino’s canonical statement, and **Query** to return to the editable SELECT. The existing view is editable and published.
3. Select **New view**, choose `virtual.api_publish`, and enter `operator_wells`. The starting query joins the two independent synthetic sources and exposes an integer `id`.
4. Select **Validate** and then **Preview**. Five wells should appear. Select **Save view**. The REST endpoint appears in **Object details** after fresh discovery through the publication API. Select **Test endpoint** to see the JSON response. You can copy the URL field into another client.
5. Reopen `operator_wells` from Explorer, append `WHERE w.well_id = 1`, and validate, preview, and save again. **Test endpoint** now returns one row. Ctrl+Enter previews, and Ctrl+S saves. Editing an already published projection can affect API consumers.
6. To experiment privately, use `virtual.workbench` as the destination. This schema persists on the same Trino volume. It stays outside dataset discovery. To remove a demo view, use the local publisher identity and an explicit CLI statement, for example `podman compose exec -T trino trino --user publisher --execute 'DROP VIEW virtual.api_publish.operator_wells'`.

## Build and validation

The container builds the lockfile-pinned Vite app in a Node 24 stage and includes it in the Java 21 fast-jar. For an equivalent workstation build with Node 24 and Java 21 installed, run from `api`:

```powershell
.\mvnw.cmd -B -ntp -Pstudio '-Dstudio.npm=npm.cmd' clean package
```

On Linux run `sh ./mvnw -B -ntp -Pstudio clean package` from `api`. To develop the frontend against the running demo, run `npm ci` and `npm run dev` from `api/studio`, then go to [http://127.0.0.1:5173/studio/](http://127.0.0.1:5173/studio/). Vite proxies `/api` to the Compose API at port 8081. The deployed frontend uses same-origin requests.

Run live tests from the root after starting Compose:

```powershell
.\scripts\studio-smoke.ps1 -Engine podman
.\scripts\smoke.ps1 -Engine podman
.\scripts\check-uid.ps1 -Engine podman
```

The Studio smoke test creates uniquely named fixtures, replaces one, checks publication, exercises a source lock, restarts the two application services and drops its own views.

| Validation | Result |
| --- | --- |
| Prerequisite view lifecycle | PASS. On Trino 484, a disposable view supported CREATE, SHOW CREATE and CREATE OR REPLACE. Its revised result survived a coordinator restart and its endpoint returned 404 after DROP. |
| Frontend and Maven packaging | PASS. Vite 8.4.4, React 19.3.1, TypeScript 5.9.3 and Monaco 0.55.1 built via npm; eight Maven tests passed and the Java 21 fast-jar included Studio assets. Vite reported a large Monaco bundle. |
| Podman Compose integration | PASS. Real metadata and rows, a 500-row cap and truncation, automatic publication and replacement, stale and duplicate conflicts, validation failures, unauthorized destinations, SQL and identifier rejection, source-lock timeout and persistence across Trino and API restart. A view saved to workbench remained unpublished. |
| Trino privileges | PASS. Direct SQL allowed the studio identity to create an invoker view in workbench, denied create to the API identity, denied studio inserts against a source, and denied source pass-through function execution. |
| Existing publishing regression | PASS. The original smoke suite confirmed filtering, paging, source updates, timeout handling and restart/recreation persistence under the new Trino rules. |
| Browser smoke | PASS. Headless Chrome 158 with Playwright opened live source metadata and canonical DDL, created and validated a SQL view in Monaco, previewed and published five rows, then reopened and edited it with keyboard shortcuts and verified a one-row REST response. The temporary view was removed. |
| Arbitrary UID and feature flag | PASS. Both images ran as UID 1001230000 and GID 0 with dropped capabilities. The production-profile API with Studio disabled returned 404 for both the UI and studio API. A second Trino instance wrote a view to an isolated volume. |
| OpenShift templates | PASS for strict Kubernetes schema validation, nine resources. Target-cluster deployment was not run. |

## Boundaries

- Studio uses the Trino 446 parser because it runs on Java 21. Trino 484 uses Java 25 for its parser. Studio accepts the tested common SQL subset and Trino 484 performs final semantic validation. Some syntax introduced after 446 may be rejected or only available as read-only canonical DDL.
- Studio generates DDL, supports invoker views, preserves supported view comments, and rejects unsupported for editing definitions such as definer views. Optimistic save hashes coordinate edits in one API instance. The browser does not provide a drop workflow.
- Trino file rules separate the nominated `studio_writer`, `datasets_api`, and local `publisher` identities. The two sources use read-only PostgreSQL accounts. Local Trino has no authentication and a direct client can choose its user name. These rules and loopback binding support the synthetic demo. If the publishing catalog or schema is changed, align the Trino file rules and bootstrap SQL with the new target. Keep Studio disabled outside that trusted demo until the target environment has authenticated identities, operator authorization, appropriate browser request protections, and a security review.
- A preview fetches at most one extra row to detect truncation. Trino and JDBC enforce query limits and the API bounds concurrent work. The limits do not guarantee small scans, and the demo has no production workload performance results.
- No licensed OpenShift environment was used. See the [OpenShift handover](../deploy/openshift/README.md) for storage permissions, SCC admission, network and source TLS checks.

