#!/bin/bash
set -euo pipefail
for (( attempt=1; attempt<=30; attempt++ )); do
    if trino --server http://trino:8080 --user publisher --client-request-timeout 10s --session query_max_run_time=5s \
        --execute 'SELECT count(*) FROM assets.public.wells w JOIN registry.public.operators o ON w.operator_id = o.operator_id'; then
        trino --server http://trino:8080 --user publisher --file /sql/001-publish.sql
        trino --server http://trino:8080 --user publisher --execute 'SHOW CREATE VIEW virtual.api_publish.wells'
        exit 0
    fi
    sleep 2
done
echo 'Federated join did not become ready' >&2
exit 1

