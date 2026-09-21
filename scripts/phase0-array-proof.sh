#!/usr/bin/env bash
# Phase 0 — array proof for Stage A. No ACS plugin. Throwaway two-disk Alletra VM,
# linked writes on both, VM Running.
#
# Usage:
#   cp config/environment.example config/environment.local   # fill WSAPI + PHASE0_VV*
#   ./scripts/phase0-array-proof.sh status
#   ./scripts/phase0-array-proof.sh 1
#   ...
#   ./scripts/phase0-array-proof.sh 8
#
# Do not: iscsiadm logout, export the vvset, revert while Running, fill snap CPG,
# restart cloudstack-agent.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
# shellcheck disable=SC1091
. "${ROOT}/scripts/load-env.sh"
WSAPI="${ROOT}/scripts/alletra-wsapi.sh"
LOG="${PHASE0_LOG:-$ROOT/dist/phase0-log.txt}"
mkdir -p "$(dirname "$LOG")"

: "${PHASE0_VV1:?set PHASE0_VV1 (array VV name of disk 1)}"
: "${PHASE0_VV2:?set PHASE0_VV2 (array VV name of disk 2)}"
: "${PHASE0_VVSET:=avs-phase0}"
: "${PHASE0_SNAPSET:=as-phase0-1}"
# WSAPI 137 unless the snapshot *name* is a pattern (@count@ or @vvname@).
PHASE0_PATTERN="${PHASE0_SNAPSET}-@count@"

step=${1:-status}

ws() {
    echo ">> $*" | tee -a "$LOG"
    "$WSAPI" "$@" | tee -a "$LOG"
}

hdr() {
    echo
    echo "=== $* ===" | tee -a "$LOG"
}

# DELETE snapset first (members stay), then member snaps. Lab: DELETE snap while
# it is still a set member returns 34 IN_USE.
delete_generation() {
    local snapset=$1
    local members
    members=$(python3 -c 'import json,sys; d=json.loads(sys.stdin.read() or "{}"); print("\n".join(d.get("setmembers") or []))' \
        <<<"$("$WSAPI" GET "/volumesets/${snapset}" 2>/dev/null || true)")
    if [[ -z "${members}" ]]; then
        echo "no setmembers on ${snapset}; deleting -0/-1 anyway" | tee -a "$LOG"
        members="${snapset}-0"$'\n'"${snapset}-1"
    fi
    ws DELETE "/volumesets/${snapset}"
    while IFS= read -r m; do
        [[ -z "$m" ]] && continue
        ws DELETE "/volumes/${m}"
    done <<<"${members}"
}

wait_task() {
    local id=$1
    local i
    for i in $(seq 1 60); do
        echo "--- GET /tasks/${id} (${i}) ---" | tee -a "$LOG"
        local body
        body=$("$WSAPI" GET "/tasks/${id}?view=excludeDetail")
        echo "$body" | tee -a "$LOG"
        python3 -c 'import json,sys
d=json.loads(sys.stdin.read() or "{}")
st=d.get("status", -1)
# 1=DONE 2=ACTIVE 3=CANCELLED 4=FAILED
sys.exit(0 if st==1 else 2 if st in (3,4) else 1)
' <<<"$body" && return 0
        python3 -c 'import json,sys; d=json.loads(sys.stdin.read() or "{}"); sys.exit(0 if d.get("status") in (3,4) else 1)' <<<"$body" && return 2
        sleep 5
    done
    echo "task ${id} still not done" >&2
    return 1
}

# PUT /volumes/{snap} action 4 (PROMOTE_VIRTUAL_COPY), same as PrimeraAdapter.revert().
promote_snap() {
    local snap=$1
    echo "promote ${snap} (action 4, online, priority 2)" | tee -a "$LOG"
    local body
    body=$("$WSAPI" PUT "/volumes/${snap}" '{"action":4,"online":true,"priority":2}')
    echo "$body" | tee -a "$LOG"
    local task
    task=$(python3 -c 'import json,sys; print(json.loads(sys.stdin.read() or "{}").get("taskid") or "")' <<<"$body")
    if [[ -n "$task" ]]; then
        wait_task "$task" || {
            echo "promote task ${task} did not complete successfully" >&2
            return 1
        }
    fi
}

case "$step" in
    status)
        hdr "WSAPI /system (connectivity)"
        ws GET /system
        hdr "current VVs"
        ws GET "/volumes/${PHASE0_VV1}"
        ws GET "/volumes/${PHASE0_VV2}"
        hdr "vvset ${PHASE0_VVSET} (404 is ok before step 1)"
        ws GET "/volumesets/${PHASE0_VVSET}" || true
        echo
        echo "Guest I/O check is on you: both disks writing, VM Running, mapper paths stable."
        echo "Do not export ${PHASE0_VVSET}. Do not iscsiadm logout. Do not revert while Running."
        ;;
    1)
        hdr "1. Create vvset; add both VVs; do not export the set"
        ws POST /volumesets "{\"name\":\"${PHASE0_VVSET}\",\"setmembers\":[],\"comment\":\"ACS phase0 throwaway\"}"
        ws PUT "/volumesets/${PHASE0_VVSET}" "{\"action\":1,\"setmembers\":[\"${PHASE0_VV1}\"]}"
        ws PUT "/volumesets/${PHASE0_VVSET}" "{\"action\":1,\"setmembers\":[\"${PHASE0_VV2}\"]}"
        ws GET "/volumesets/${PHASE0_VVSET}"
        echo "Confirm the set is NOT exported (no VLUN for set:${PHASE0_VVSET}). Per-host VLUNs for the two VVs stay as they are."
        ;;
    2)
        hdr "2. Confirm per-host VLUNs and mapper paths unchanged (operator)"
        ws GET "/vluns?query=%22volumeName%20EQ%20${PHASE0_VV1}%22"
        ws GET "/vluns?query=%22volumeName%20EQ%20${PHASE0_VV2}%22"
        echo "On the KVM host, confirm ${PHASE0_MAPPER1:-/dev/mapper/3<wwn>} and ${PHASE0_MAPPER2:-/dev/mapper/3<wwn>} still present."
        echo "Guest I/O still clean. Record that in $LOG yourself."
        ;;
    3)
        hdr "3. Add/remove a member while I/O runs"
        echo "Removing ${PHASE0_VV2} from the set (VV itself stays mapped)."
        ws PUT "/volumesets/${PHASE0_VVSET}" "{\"action\":2,\"setmembers\":[\"${PHASE0_VV2}\"]}"
        ws GET "/volumesets/${PHASE0_VVSET}"
        echo "Re-adding ${PHASE0_VV2}."
        ws PUT "/volumesets/${PHASE0_VVSET}" "{\"action\":1,\"setmembers\":[\"${PHASE0_VV2}\"]}"
        ws GET "/volumesets/${PHASE0_VVSET}"
        echo "Confirm VM still running, same mapper paths."
        ;;
    4)
        hdr "4. Sequential per-VV snap then restore — show the app CAN be torn"
        echo "This is the anti-pattern. Take ${PHASE0_VV1} snap, then ${PHASE0_VV2} snap, separately."
        ws POST "/volumes/${PHASE0_VV1}" "{\"action\":\"createSnapshot\",\"parameters\":{\"name\":\"p0seq1\"}}"
        sleep 2
        ws POST "/volumes/${PHASE0_VV2}" "{\"action\":\"createSnapshot\",\"parameters\":{\"name\":\"p0seq2\"}}"
        echo "Record that these are NOT one point in time. Delete these snaps when done:"
        echo "  $0 cleanup-seq"
        ;;
    5)
        hdr "5. VV-set createSnapshot then revert both — crash-consistent bar"
        echo "Name is a PATTERN (Alletra 137 if literal). Cinder: <snapset>-@count@ plus addToSet."
        echo "pattern=${PHASE0_PATTERN} addToSet=${PHASE0_SNAPSET}"
        ws POST "/volumesets/${PHASE0_VVSET}" "{\"action\":\"createSnapshot\",\"parameters\":{\"name\":\"${PHASE0_PATTERN}\",\"addToSet\":\"${PHASE0_SNAPSET}\"}}"
        echo "--- GET snapset (addToSet) ---"
        ws GET "/volumesets/${PHASE0_SNAPSET}"
        echo "--- probe expanded member names ${PHASE0_SNAPSET}-0 / -1 ---"
        ws GET "/volumes/${PHASE0_SNAPSET}-0" || true
        ws GET "/volumes/${PHASE0_SNAPSET}-1" || true
        echo "Record setmembers, copyOf, and actual snap names in $LOG. Discover; do not guess."
        echo "Then STOP the VM and revert each member snap (step 8). Do not revert while Running."
        ;;
    6)
        hdr "6. Fake sequential partial failure — leftover snap deleted; no half backup"
        FAILSET="${PHASE0_SNAPSET}-fail"
        FAILPAT="${FAILSET}-@count@"
        ws POST "/volumesets/${PHASE0_VVSET}" "{\"action\":\"createSnapshot\",\"parameters\":{\"name\":\"${FAILPAT}\",\"addToSet\":\"${FAILSET}\"}}"
        ws GET "/volumesets/${FAILSET}"
        echo "Plugin takeBackup failure path: delete every member snap, then the snapset."
        delete_generation "${FAILSET}"
        echo "--- confirm gone ---"
        ws GET "/volumesets/${FAILSET}" || true
        ws GET "/volumes/${FAILSET}-0" || true
        echo "Keep ${PHASE0_SNAPSET} for step 8. Do not start the VM yet."
        ;;
    7)
        hdr "7. Revert disk 1, fail disk 2 — do not start the VM"
        echo "Policy (coded, not executed here): stop at first promote failure; leave Stopped;"
        echo "never mix T0 and Tnow disks. Skip a live partial promote unless PHASE0_DO_PARTIAL=1."
        if [[ "${PHASE0_DO_PARTIAL:-}" == "1" ]]; then
            echo "PHASE0_DO_PARTIAL=1: promoting only ${PHASE0_SNAPSET}-0 (${PHASE0_VV1}). VM must stay Stopped."
            promote_snap "${PHASE0_SNAPSET}-0"
        fi
        ;;
    8)
        hdr "8. Promote with VLUNs still mapped and VM Stopped"
        echo "VM MUST already be Stopped. Promoting every member of ${PHASE0_SNAPSET}."
        ws GET "/vluns?query=%22volumeName%20EQ%20${PHASE0_VV1}%22"
        promote_snap "${PHASE0_SNAPSET}-0"
        promote_snap "${PHASE0_SNAPSET}-1"
        echo "--- parents after promote ---"
        ws GET "/volumes/${PHASE0_VV1}"
        ws GET "/volumes/${PHASE0_VV2}"
        echo "--- production VLUNs still present? ---"
        ws GET "/vluns?query=%22volumeName%20EQ%20${PHASE0_VV1}%22"
        ws GET "/vluns?query=%22volumeName%20EQ%20${PHASE0_VV2}%22"
        echo "If promote returned an error, paste it. Do not iscsiadm logout."
        echo "If both PUTs succeeded, start the VM in CloudStack and check guest data."
        ;;
    cleanup-seq)
        ws DELETE /volumes/p0seq1
        ws DELETE /volumes/p0seq2
        ;;
    cleanup-fail)
        delete_generation "${PHASE0_SNAPSET}-fail"
        ;;
    wait-promote)
        hdr "Wait for promote tasks (do not start the VM until DONE)"
        wait_task "${2:-19279}"
        wait_task "${3:-19280}"
        echo "--- parents ---"
        ws GET "/volumes/${PHASE0_VV1}"
        ws GET "/volumes/${PHASE0_VV2}"
        echo "additionalStates must not contain 12 (PROMOTING). Then start the VM in ACS."
        ;;
    ws)
        shift
        ws "$@"
        ;;
    *)
        echo "usage: $0 status|1|2|3|4|5|6|7|8|cleanup-seq|cleanup-fail|wait-promote [task1] [task2]|ws GET|PUT|POST|DELETE <path> [json]" >&2
        exit 2
        ;;
esac
