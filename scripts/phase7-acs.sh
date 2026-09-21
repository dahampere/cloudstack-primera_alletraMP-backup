#!/usr/bin/env bash
# Phase 7 — clone restore (A+). Never promotes the original VM.
#
# Requires the Phase 7 sidecar JAR on every MS (rolling restart). Overlays
# already on the cluster from Stage A do not change.
#
# Usage:
#   ./scripts/phase7-acs.sh list
#   ./scripts/phase7-acs.sh restore-volume [BACKUP_ID] [VOLUME_UUID] [TARGET_VM_ID]
#   ./scripts/phase7-acs.sh create-vm [BACKUP_ID] [NAME]
#   ./scripts/phase7-acs.sh job JOB_ID
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
# shellcheck disable=SC1091
. "${ROOT}/scripts/load-env.sh"
ACS="${ROOT}/scripts/acs-api.sh"

: "${ACS_VM_ID:?set ACS_VM_ID}"
# Optional project scope for list/restore. Empty = account default (no projectid).
PROJ="${ACS_PROJECT_ID:-}"
# DATADISK uuid of the throwaway VM (prefer DATADISK over ROOT).
DEFAULT_VOLUME="${ACS_CLONE_VOLUME_ID:-}"

acs_project_args() {
    if [[ -n "$PROJ" ]]; then
        echo "projectid=${PROJ}"
    fi
}

wait_job() {
    local jobid=$1
    local i st
    for i in $(seq 1 90); do
        job=$("$ACS" queryAsyncJobResult jobid="${jobid}")
        st=$(python3 -c 'import json,sys; print(int((json.loads(sys.stdin.read()).get("queryasyncjobresultresponse") or {}).get("jobstatus") or 0))' <<<"$job")
        # 0 pending 1 success 2 failed
        if [[ "$st" == "1" ]]; then
            echo "$job"
            return 0
        fi
        if [[ "$st" == "2" ]]; then
            echo "$job" >&2
            return 2
        fi
        sleep 4
    done
    echo "timed out waiting for job ${jobid}" >&2
    echo "$job" >&2
    return 1
}

latest_backup() {
    "$ACS" listBackups virtualmachineid="${ACS_VM_ID}" $(acs_project_args) listall=true | python3 -c '
import json,sys
d=json.load(sys.stdin)
bs=(d.get("listbackupsresponse") or {}).get("backup") or []
bs=sorted(bs, key=lambda b: b.get("created") or "")
if not bs:
    raise SystemExit("no backups for VM")
print(bs[-1]["id"])
'
}

cmd=${1:-list}

case "$cmd" in
    list)
        echo "=== backups ==="
        "$ACS" listBackups virtualmachineid="${ACS_VM_ID}" $(acs_project_args) listall=true
        echo "=== volumes ==="
        "$ACS" listVolumes virtualmachineid="${ACS_VM_ID}" $(acs_project_args) listall=true
        echo "Array names: ./scripts/trace-vm.sh"
        ;;
    restore-volume)
        bid=${2:-$(latest_backup)}
        vol=${3:-$DEFAULT_VOLUME}
        : "${vol:?set ACS_CLONE_VOLUME_ID or pass a DATADISK volume uuid}"
        target=${4:-$ACS_VM_ID}
        echo "restoreVolumeFromBackupAndAttachToVM backup=${bid} volume=${vol} vm=${target}"
        echo "Original VVs must stay; dest is a new ac* clone VV."
        raw=$("$ACS" restoreVolumeFromBackupAndAttachToVM backupid="${bid}" volumeid="${vol}" virtualmachineid="${target}")
        echo "$raw"
        jobid=$(python3 -c 'import json,sys; d=json.loads(sys.stdin.read()); print((d.get("restorevolumefrombackupandattachtovmresponse") or {}).get("jobid") or "")' <<<"$raw")
        if [[ -n "$jobid" ]]; then
            echo "--- waiting for job ${jobid} ---"
            wait_job "$jobid"
        fi
        echo "Array: original VVs and snaps of ${bid} must still exist (./scripts/trace-vm.sh)."
        echo "Then: $0 list"
        ;;
    create-vm)
        bid=${2:-$(latest_backup)}
        name=${3:-vm-from-backup}
        zone="${ACS_ZONE_ID:?set ACS_ZONE_ID}"
        so="${ACS_SERVICE_OFFERING_ID:?set ACS_SERVICE_OFFERING_ID}"
        tmpl="${ACS_TEMPLATE_ID:?set ACS_TEMPLATE_ID}"
        echo "createVMFromBackup backup=${bid} name=${name} startvm=false (do not promote original)"
        raw=$("$ACS" createVMFromBackup backupid="${bid}" zoneid="${zone}" name="${name}" displayname="${name}" \
            serviceofferingid="${so}" templateid="${tmpl}" $(acs_project_args) startvm=false)
        echo "$raw"
        jobid=$(python3 -c 'import json,sys; d=json.loads(sys.stdin.read()); r=d.get("createvmfrombackupresponse") or d.get("deployvirtualmachineresponse") or {}; print(r.get("jobid") or "")' <<<"$raw")
        if [[ -n "$jobid" ]]; then
            echo "--- waiting for job ${jobid} ---"
            wait_job "$jobid"
        fi
        echo "Original VM must remain Stopped; production VVs unchanged."
        ;;
    job)
        : "${2:?job id}"
        "$ACS" queryAsyncJobResult jobid="${2}"
        ;;
    *)
        echo "usage: $0 list|restore-volume [backup] [volume] [target-vm]|create-vm [backup] [name]|job <id>" >&2
        exit 2
        ;;
esac
