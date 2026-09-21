#!/usr/bin/env bash
# Trace an ACS VM to Alletra vvset, member VVs, backup snapsets, and clone VVs.
#
#   ./scripts/trace-vm.sh
#   ./scripts/trace-vm.sh VM-UUID
#   ./scripts/trace-vm.sh --vv <array-vv-name>
#   ./scripts/trace-vm.sh --vvset <vvset-name>
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
# shellcheck disable=SC1091
. "${ROOT}/scripts/load-env.sh"
exec python3 "${ROOT}/scripts/trace_vm.py" "$@"
