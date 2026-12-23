#!/bin/sh
set -eu
cd "$(dirname "$0")"
"${CONTAINER_ENGINE:-docker}" compose -f compose.yaml up --build -d
printf '%s\n' 'Trino is available at http://localhost:18080 once it starts.'
