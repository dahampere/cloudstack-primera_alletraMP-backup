#!/usr/bin/env bash
# Phase 2 — one-disk take / list / delete through ACS (throwaway Alletra VM).
# Requires the backup deb (sidecar JAR + overlays) on every MS, then zone plugin=alletramp.
#
# Usage:
#   ./scripts/phase2-acs.sh providers
#   ./scripts/phase2-acs.sh offerings
#   ./scripts/phase2-acs.sh import
#   ./scripts/phase2-acs.sh assign
#   ./scripts/phase2-acs.sh backup
#   ./scripts/phase2-acs.sh list
#   ./scripts/phase2-acs.sh delete BACKUP_ID
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
# shellcheck disable=SC1091
. "${ROOT}/scripts/load-env.sh"
ACS="${ROOT}/scripts/acs-api.sh"

: "${ACS_ZONE_ID:?set ACS_ZONE_ID}"
: "${ACS_VM_ID:?set ACS_VM_ID (throwaway Alletra KVM instance uuid)}"

OFFERING_EXT="${ACS_BACKUP_EXTERNAL_ID:-alletra-virtual-copy}"
OFFERING_NAME="${ACS_BACKUP_OFFERING_NAME:-Alletra Virtual Copy}"

cmd=${1:-providers}

case "$cmd" in
    providers)
        "$ACS" listBackupProviders
        echo "--- zone config (must be alletramp after overlays) ---"
        "$ACS" listConfigurations name=backup.framework.provider.plugin zoneid="${ACS_ZONE_ID}"
        "$ACS" listConfigurations name=backup.framework.enabled zoneid="${ACS_ZONE_ID}"
        ;;
    offerings)
        "$ACS" listBackupProviderOfferings zoneid="${ACS_ZONE_ID}"
        "$ACS" listBackupOfferings zoneid="${ACS_ZONE_ID}"
        ;;
    import)
        raw=$("$ACS" importBackupOffering zoneid="${ACS_ZONE_ID}" \
            externalid="${OFFERING_EXT}" name="${OFFERING_NAME}" \
            description="On-array Alletra Virtual Copy CG snapshots" \
            allowuserdrivenbackups=true)
        echo "$raw"
        jobid=$(python3 -c 'import json,sys; d=json.loads(sys.stdin.read()); print((d.get("importbackupofferingresponse") or {}).get("jobid") or "")' <<<"$raw")
        if [[ -n "$jobid" ]]; then
            echo "--- waiting for job ${jobid} ---"
            for i in $(seq 1 30); do
                job=$("$ACS" queryAsyncJobResult jobid="${jobid}")
                echo "$job"
                python3 -c 'import json,sys
d=json.loads(sys.stdin.read())
r=d.get("queryasyncjobresultresponse") or {}
st=int(r.get("jobstatus") or 0)
# 0 pending 1 success 2 failed
if st==1:
    res=r.get("jobresult") or {}
    off=(res.get("backupoffering") or res)
    uid=off.get("id") if isinstance(off, dict) else None
    print("ACS_BACKUP_OFFERING_ID="+str(uid), file=sys.stderr)
    sys.exit(0)
if st==2:
    sys.exit(2)
sys.exit(1)
' <<<"$job" && break
                sleep 2
            done
            echo "Put ACS_BACKUP_OFFERING_ID in config/environment.local (the uuid, not this jobid)."
            echo "Confirm with: $0 offerings   # provider=alletramp row"
        fi
        ;;
    assign)
        : "${ACS_BACKUP_OFFERING_ID:?set ACS_BACKUP_OFFERING_ID (uuid from import/list)}"
        "$ACS" assignVirtualMachineToBackupOffering virtualmachineid="${ACS_VM_ID}" \
            backupofferingid="${ACS_BACKUP_OFFERING_ID}"
        ;;
    backup)
        "$ACS" createBackup virtualmachineid="${ACS_VM_ID}"
        echo "Then: $0 list"
        ;;
    list)
        "$ACS" listBackups virtualmachineid="${ACS_VM_ID}" listall=true
        ;;
    delete)
        bid=${2:?backup id or uuid}
        "$ACS" deleteBackup id="${bid}"
        echo "Array: snaps of that generation gone; vvset remains."
        ;;
    *)
        echo "usage: $0 providers|offerings|import|assign|backup|list|delete <id>" >&2
        exit 2
        ;;
esac
