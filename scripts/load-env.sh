#!/usr/bin/env bash
# Source config/environment.local (copy of environment.example).
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
LOCAL="${ROOT}/config/environment.local"
if [[ ! -f "$LOCAL" ]]; then
    echo "missing $LOCAL — copy config/environment.example" >&2
    return 1 2>/dev/null || exit 1
fi
# shellcheck disable=SC1090
set -a
. "$LOCAL"
set +a
