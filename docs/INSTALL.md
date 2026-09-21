# Install Alletra Virtual Copy backups for Apache CloudStack 4.22.1.1

**Requires:** the [`cloudstack-primera_alletraMP-iscsi`](https://github.com/dahampere/cloudstack-primera_alletraMP-iscsi) module (primary storage provider + iSCSI overlay).

This repository provides the **`alletramp`** `BackupProvider` (Stage A: on-array HPE Alletra Storage MP / Primera Virtual Copy consistency-group snapshots). It is **not** NAS, not DR, not Veeam, and not for Nimble OS (Alletra 5000/6000).

Management nodes only. No KVM package.

**Install:** From GitHub Release (recommended) or build from source.

## From a GitHub Release (easiest)

Download the release assets (`cloudstack-plugin-backup-alletra_*.deb` and the overlay directory).

On **each management node**, one at a time:

```bash
sudo apt-get install ./cloudstack-plugin-backup-alletra_*.deb
sudo systemctl restart cloudstack-management
# wait until this node is healthy on the VIP, then the next node
```

Then apply the management overlay:

```bash
sudo bash overlay/4.22.1.1/install-overlay.sh
```

Run the unit checks first:

```bash
make overlay-test
```

## From this git tree

```bash
# sibling ACS 4.22.1.1 tree, JDK 11, Maven
export JAVA_HOME=/usr/lib/jvm/java-11-openjdk-amd64
make dist    # ACS_DIR=../cloudstack by default
```

Then install the deb + overlay as above.

## Phase 0 – Array Proof (required before production VMs)

Throwaway **two-disk** Alletra VM with linked writes on both disks, **Running**. Use WSAPI only (`scripts/alletra-wsapi.sh` or `phase0-array-proof.sh`), not ACS backup APIs.

```bash
cp config/environment.example config/environment.local
# fill ALLETRA_* and PHASE0_VV1 / PHASE0_VV2
./scripts/phase0-array-proof.sh status
./scripts/phase0-array-proof.sh 1   # create non-exported vvset
# ... through 8. See [docs/plan.md](docs/plan.md) § Phase 0.
```

**Go/no-go:** if CG snap or live membership fails, stop. Record the member-snap name contract.
VV-set `createSnapshot` `parameters.name` is a **pattern** (`<snapset>-@count@`); a literal name returns WSAPI 137. Use `addToSet` for the snapset you later GET.

Do **not:** `iscsiadm` logout, export the vvset, revert while Running, fill snap CPG, restart `cloudstack-agent`.

## 1. Sidecar JAR

On every management node:

```bash
sudo apt-get install ./cloudstack-plugin-backup-alletra_4.22.1.1-1_all.deb
```

The JAR lands in `/usr/share/cloudstack-management/lib/`.

## 2. Overlays (`jar uf`, rolling)

From `overlay/4.22.1.1/` on **one** MS at a time:

```bash
sudo bash install-overlay.sh
sudo systemctl restart cloudstack-management
```

Wait for the node to be healthy, then the next MS. Do not restart KVM agents.

Without the allow-list overlay, `backup.framework.provider.plugin=alletramp` **will not save**.

## 3. Phase 2 — one-disk take / list / delete (throwaway only)

After Phase 0 go and JAR+overlays on **all** MS nodes:

```
backup.framework.enabled=true
backup.framework.provider.plugin=alletramp
```

That is a **zone** switch (ACS allows one BackupProvider). NFS guests have no ACS backup after this unless they move to Alletra. Keep the NAS plugin JAR on disk until old NAS rows are gone.

```bash
# config/environment.local: ACS_URL, ACS_API_KEY, ACS_SECRET_KEY, ACS_ZONE_ID, ACS_VM_ID
./scripts/phase2-acs.sh providers    # plugin must list alletramp
./scripts/phase2-acs.sh offerings
./scripts/phase2-acs.sh import       # externalid=alletra-virtual-copy
# set ACS_BACKUP_OFFERING_ID from the import uuid
./scripts/phase2-acs.sh assign
./scripts/phase2-acs.sh backup
./scripts/phase2-acs.sh list         # JSON must parse (Gson overlay)
./scripts/phase2-acs.sh delete <backup-uuid>
```

Prefer a **one-disk** throwaway Alletra KVM VM. No restore in Phase 2. Mixed NFS+Alletra VMs must fail the take.

## 4. Phase 6 — schedule and retention

ACS native schedule. Retention calls `deleteBackup`, which must remove **array generations** (snapset then snap VVs). `maxbackups=0` never prunes. Ad-hoc GUI takes are **not** on the schedule and are not pruned.

Do **not** set `quiescevm` (NAS-only; ACS will reject it for `alletramp`).

```bash
./scripts/phase6-acs.sh list
./scripts/phase6-acs.sh create    # HOURLY, maxbackups=2, timezone Australia/Melbourne
```

After **3** scheduled takes: oldest ACS backup row gone, `GET /volumesets/<old-snapset>` is 102, VM vvset still has the disks.

`willDeleteBackupsOnOfferingRemoval` stays **false** until that is boring.

## 4b. Phase 7 — clone restore (A+)

Not in-place promote. New VVs from snaps. Rolling-replace the sidecar JAR on **cs-control-1/2/3** (overlays already applied). Do not restart KVM agents.

```bash
# on each MS, one at a time:
sudo apt-get install ./cloudstack-plugin-backup-alletra_4.22.1.1-1_all.deb
# or: sudo install -m 0644 dist/cloud-plugin-backup-alletra-4.22.1.1.jar /usr/share/cloudstack-management/lib/
sudo systemctl restart cloudstack-management
```

Throwaway **test-vm** only. Prefer restore-volume of the DATADISK onto the same stopped VM (extra disk). `create-vm` builds a new instance and must not promote the original VVs.

```bash
./scripts/phase7-acs.sh list
./scripts/phase7-acs.sh restore-volume   # latest backup, DATADISK, onto ACS_VM_ID
# optional: ./scripts/phase7-acs.sh create-vm   # startvm=false
```

After restore-volume: production `vol-26-16-33-1026` / `vol-26-16-33-1029` and the generation snaps still exist; a new `ac*` VV is present; ACS has a Copying→Ready DATADISK. Detach/delete that clone volume when the proof is done.

## Trace a VM on the array

Names are deterministic (`avs` / `as` / `ac` + uuid fragments). Join ACS disks and `backups.external_id` to WSAPI:

```bash
./scripts/trace-vm.sh                         # ACS_VM_ID
./scripts/trace-vm.sh <vm-uuid>
./scripts/trace-vm.sh --vv vol-26-16-33-1026  # reverse, from a VV
```

Clone VVs (`ac…`) are **not** members of the production vvset.

## 5. NAS cutover (already in effect on this zone)

- Zone plugin is `alletramp`. NFS guests have **no** ACS backup unless they move to Alletra first.
- Keep the NAS plugin JAR on disk until old NAS `backups` rows are gone or you no longer need to list them.
- Old NAS offering `cs-backup-jobs` can stay in the DB; do not assign it to Alletra VMs.
- Do not switch the zone back to `nas` without a rolling overlay still allowing `alletramp` if you need to return.

## Rollback

```bash
sudo apt-get remove cloudstack-plugin-backup-alletra
# restore overlay JARs from *.bak.* or:
sudo apt-get install --reinstall cloudstack-management
sudo systemctl restart cloudstack-management
```
