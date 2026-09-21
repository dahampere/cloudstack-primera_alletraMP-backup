#!/usr/bin/env bash
# Phase 6 — ACS backup schedule + retention (array generations must be deleted).
# Retention only runs on *scheduled* takes (not GUI ad-hoc). maxbackups=0 means never prune.
#
# Usage:
#   ./scripts/phase6-acs.sh list
#   ./scripts/phase6-acs.sh create          # HOURLY, maxbackups=2, no quiesce
#   ./scripts/phase6-acs.sh delete [id]     # schedule id, or all for ACS_VM_ID
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
# shellcheck disable=SC1091
. "${ROOT}/scripts/load-env.sh"
ACS="${ROOT}/scripts/acs-api.sh"

: "${ACS_VM_ID:?set ACS_VM_ID}"
TZ_NAME="${ACS_BACKUP_TZ:-Australia/Melbourne}"
MAX="${ACS_BACKUP_MAX:-2}"
# HOURLY format is MM (minute of the hour)
MINUTE="${ACS_BACKUP_MINUTE:-00}"

cmd=${1:-list}

case "$cmd" in
    list)
        "$ACS" listBackupSchedule virtualmachineid="${ACS_VM_ID}" listall=true
        ;;
    create)
        echo "HOURLY at minute ${MINUTE} ${TZ_NAME}, keep ${MAX} generations. Do not set quiescevm (NAS-only)."
        "$ACS" createBackupSchedule virtualmachineid="${ACS_VM_ID}" \
            intervaltype=HOURLY schedule="${MINUTE}" timezone="${TZ_NAME}" \
            maxbackups="${MAX}"
        echo "After ${MAX}+1 scheduled takes: oldest ACS row gone AND GET /volumesets/<old-snapset> is 102."
        echo "vvset for the VM must remain. Ad-hoc GUI backups are not pruned by this schedule."
        ;;
    delete)
        if [[ -n "${2:-}" ]]; then
            "$ACS" deleteBackupSchedule id="${2}"
        else
            "$ACS" deleteBackupSchedule virtualmachineid="${ACS_VM_ID}"
        fi
        ;;
    *)
        echo "usage: $0 list|create|delete [schedule-id]" >&2
        exit 2
        ;;
esac
