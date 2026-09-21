# cloudstack-primera_alletraMP-backup — Alletra Virtual Copy Backups for Apache CloudStack

Sidecar backup work for ACS **4.22.1.1**. Volume create/attach stays in the companion [`cloudstack-primera_alletraMP-iscsi`](https://github.com/dahampere/cloudstack-primera_alletraMP-iscsi). Do not fold this into that storage JAR.

Two stages, in order:

| Stage | Phases | What | When |
| --- | --- | --- | --- |
| **A** | 0–6 | ACS BackupProvider `alletramp`: Alletra **Virtual Copy CG snapshots** replace NAS in the zone | Now. Shippable product. |
| **A+** | 7   | Clone restore into ACS (restore-volume / create-instance-from-backup) | After A. Also the ACS landing path for C restores. |
| **C** | 8   | **Veeam off-array copy**: same CG snap → export snap VVs to a Veeam proxy → repository → delete array snap | After A (and 7 if restores must land in ACS). Complements A; does not replace it. |

Not in this plan: forking ACS 4.23 UHAPI/Veeam-KVM to swap the NBD data path (qcow2-only, not iSCSI/Alletra, breaks Veeam certification). Stock ACS `provider=veeam` on 4.22 is VMware-only.

## Decisions (pinned)

1.  **v1 restore is in-place only** (promote/revert onto the same VVs). Clone paths are phase 7, not the A ship bar.
2.  **One synthetic offering** (“Alletra Virtual Copy”). The array is implied by the VM’s Primera/AlletraMP disks. No NAS-style backup repository.
3.  **This repo owns two ACS-core overlays** (`jar uf`, rolling MS restart, never a Python zip rewrite of the fat JAR):
    - `BackupManager.validateBackupProviderConfig` — add `alletramp` to `{dummy, veeam, networker, nas}` or the zone setting **will not save**.
    - `BackupManagerImpl` `VOLUME_INFO_GSON` — FiberChannel `=` in `backed_volumes` (already proven on the cluster).
4.  **Crash-consistent CG is the A ship bar.** qemu-ga quiesce is out (ACS hardcodes it to `"nas"`).
5.  **Stage C uses A’s VV-set client.** Do not re-implement snap/reconcile for Veeam. C is extra: export-to-proxy, copy, unexport, delete snap.
6.  **C is not stock Veeam HPE “Backup from Storage Snapshots.”** That feature is VMware + VMFS + CBT. CloudStack Alletra is one RAW VV per disk. C is custom glue plus Veeam as the **repository**.

## Why A then C

NAS dumps `/dev/mapper/3<wwn>` to NFS. A is the honest replacement: array CG snap, ACS UI unchanged.

A is **on-array** (snap CPG, same failure domain, snap CPG exhaustion can fail guest writes). C is the **off-array** complement (Veeam retention, immutability, ransomware isolation). Together:

```
ACS createBackup / schedule          Veeam backup job (later)
        │                                    │
        ▼                                    ▼
 AlletraBackupProvider              same AlletraVolumeSetClient
        │                                    │
        ├─ CG snap (generation) ─────────────┤
        │                                    │
        ├─ keep snaps on array               ├─ export snap VVs to proxy host
        │   (A restore = promote)            ├─ proxy reads raw LUNs → Veeam repo
        │                                    └─ unexport + delete array snaps
        ▼
 live I/O unchanged: QEMU → /dev/mapper/3<wwn> → per-host VLUN
```

ACS still allows **one** `BackupProvider` per zone. A occupies that slot (`alletramp`). C is Veeam-driven and does **not** need to be a second BackupProvider. UHAPI (4.23) is a different switch and is irrelevant to Alletra until ACS adds block image-transfer.

* * *

# Stage A — ACS native Alletra snapshots (phases 0–6)

## Goal

Replace the zone NAS provider so that:

- Admins import one offering and assign Alletra-backed KVM instances (stock UI).
- Ad-hoc and scheduled `createBackup` take an **array CG snapshot** of the VM’s disks.
- `listBackups` / `deleteBackup` / schedules work unchanged.
- `restoreBackup` (VM stopped) **reverts** that generation onto the same VVs.

This is on-array protection. It is not DR, Remote Copy, or a TrueNAS dump.

## Architecture

```
ACS UI / API  (offering, createBackup, listBackups, restore, schedule)
        │
        ▼
AlletraBackupProvider   (sidecar JAR on management nodes)
        │  WSAPI only — take / delete / in-place restore
        ▼
Alletra MP / Primera / Alletra 9000  (WSAPI v1)
  VV        — one ACS volume (unchanged create/attach)
  VV-set    — one per VM on the offering; NEVER exported
  Virtual Copy (snaps) — one generation = one CG snapshot of the set
```

### VV-set rules (non-negotiable)

1.  **One VV-set per VM** on the offering. Members = Ready ROOT + DATADISK VVs. Not ISOs.
2.  Create VVs as today (`POST /volumes` via the storage plugin). **Then** add them to the set.
3.  **Do not export** the VV-set. Export stays **per-VV, per-host** so live migrate works. Set membership is metadata. HPE will auto-export members if the set is exported.
4.  The **backup plugin** owns the set. Do not teach `PrimeraAdapter.create()` to put every new VV in a VM set.
5.  At `takeBackup`, ACS disk list is source of truth → reconcile set → snap. Stale or extra members is a bug.
6.  Mixed pools (NFS/Ceph + Alletra) or different WSAPI URLs → **fail** the backup.
7.  Names ~31 characters. Persist `{vvset, snaps[]}` on the backup row (`externalId` / details). Set-snapshot APIs typically name members with a `-@count@` pattern (Cinder); discover generated names after the call, do not guess.

WSAPI:

```http
POST /volumesets/<vvset>
{ "action": "createSnapshot", "parameters": { "name": "…" } }
```

Backup plugin has its own WSAPI client (session, skip TLS). Do not reuse host-set `cs-nodes`. Do not depend on the storage plugin JAR at runtime; copy a small session helper. Credentials from `storage_pool_details` (same as the storage plugin). VV name from volume details `external_name`, WWN fallback `GET /volumes?query="wwn EQ …"`.

### Why not snap each disk in a loop

Sequential per-VV `createSnapshot` on a **running** multi-disk VM is not one point in time. VV-set CG snap is the requirement. Stopped VMs are consistent either way; the UI backup runs on running instances.

### BackupProvider SPI (A)

| Method | A behaviour |
| --- | --- |
| `getName()` | `alletramp` |
| `listBackupOfferings` / `isValidProviderOffering` | One synthetic offering |
| `assignVMToBackupOffering` | KVM only; all Ready disks on Primera/AlletraMP same array; create empty vvset (or lazy on first take) |
| `removeVMFromBackupOffering` | Do **not** delete snaps unless `forced`; delete empty vvset only if no remaining generations |
| `willDeleteBackupsOnOfferingRemoval` | `false` until retention (phase 6) is proven |
| `takeBackup` | Reconcile → CG snap → `BackupVO` `BackedUp`. Ignore `quiesceVM`. |
| `deleteBackup` | Delete **all** snaps of that generation; fail if any remain |
| `restoreVMFromBackup` | VM **Stopped** (enforced in code); revert every snap onto parent VVs; all-or-nothing |
| `restoreBackupToVM` / `restoreBackedUpVolume` | Unsupported until phase 7 |
| `supportsInstanceFromBackup` | `false` until phase 7 |
| `crossZoneInstanceCreationEnabled` | `false` |
| Metrics | Backup size = snap CoW if WSAPI gives it, else 0. Never report provisioned TiB as backup size. Protected size = sum of disk sizes. Stats = snap CPG used/limit across Alletra pools. |

In-place restore: promote (`PUT /volumes/{snap}` action 4, already in `PrimeraAdapter.revert()`). If revert N of M fails: do not start the VM; compensating revert or leave Stopped. Never leave disk 1 at T0 and disk 2 at Tnow. Revert while Running is forbidden in code.

Framework restore requires matching disk **count**. Add/remove a disk and that older point cannot restore in place; it must still be deletable.

## Repo layout (this workspace)

```text
plugin/backup-alletra/
  pom.xml                                 # cloud-plugin-backup-alletra
  src/main/java/.../backup/alletra/
    AlletraBackupProvider.java
    AlletraBackupOffering.java
    AlletraWsapiClient.java               # session + GET/POST/PUT/DELETE
    AlletraVolumeSetClient.java           # volumesets, CG snap, member reconcile
    AlletraBackupGeneration.java          # vvset + snap names JSON
    AlletraNaming.java                    # 31-char names
  src/main/resources/META-INF/cloudstack/backup-alletra/
    module.properties                     # name=backup-alletra, parent=backup
    spring-backup-alletra-context.xml
  src/test/java/...

overlay/4.22.1.1/                         # jar uf, rolling MS restart
  BackupManager.java                      # allow-list: add alletramp
  BackupManagerImpl.java                  # VOLUME_INFO_GSON
  *.diff / *.orig / README.md / install-overlay.sh

packaging/                                # insert after <module>backup/nas</module>
docs/BUILD.md  docs/INSTALL.md
scripts/                                  # alletra-wsapi.sh for phase 0
Makefile                                  # ACS_DIR=../cloudstack ACS_REF=4.22.1.1
```

Artifact: `cloudstack-plugin-backup-alletra_4.22.1.1-1_all.deb` → `/usr/share/cloudstack-management/lib/`. No KVM package.

## Stage A phases

### Phase 0 — array proof (no plugin)

Throwaway two-disk Alletra VM, linked writes on both, VM **Running**. WSAPI via `scripts/alletra-wsapi.sh`, not ACS APIs.

1.  Create vvset; add both VVs; **do not** export the set.
2.  Existing per-host VLUNs and `/dev/mapper/3<wwn>` unchanged; guest I/O clean.
3.  Add/remove a member while I/O runs — still running, same mapper paths.
4.  Sequential per-VV snap then restore — show the app **can** be torn.
5.  VV-set `createSnapshot` then revert both — crash-consistent bar. Record the **name contract** (`-@count@` or response links).
6.  Fake sequential partial failure — leftover snap deleted; no half backup.
7.  Revert disk 1, fail disk 2 — do not start the VM; define compensating rollback.
8.  Confirm promote with VLUNs still mapped and VM Stopped (unexport not required, or document if it is).

**Do not:** `iscsiadm` logout, export the vvset, revert while Running, fill snap CPG, restart `cloudstack-agent`.

**Go/no-go for A.** If CG snap or live membership fails, stop.

### Phase 1 — module + tests + overlays

Maven module, Spring bean, unit tests (naming, reconcile, mixed-pool, generation atomicity, restore refuses Running / disk-count mismatch). Capture both overlays under `overlay/4.22.1.1/`. No prod JAR.

### Phase 2 — one-disk take / list / delete

Throwaway single-disk Alletra VM. Refuse non-Alletra/Primera or mixed array. CG snap of a set of one. `externalId` = `{vvset, snaps[]}`. `listBackups` parses (Gson overlay). `deleteBackup` removes snaps; vvset remains. No restore yet.

### Phase 3 — multi-disk take

Two-disk throwaway. One set snapshot. Partial failure: no `BackedUp` row; no leftover snaps. Add a third disk; next take includes it; previous generation still two snaps and deletable. Live mapper paths unchanged.

### Phase 4 — in-place restore

VM **Stopped**. Revert every snap in the generation. All-or-nothing. Guest data matches two-disk linked writes. Disk-count mismatch → framework error (acceptable).

### Phase 5 — package, zone cutover on throwaway

Deb + sidecar JAR on management nodes. Both overlays. Zone: `backup.framework.enabled=true`, `backup.framework.provider.plugin=alletramp`. Import synthetic offering. Assign **throwaway** VM only. Ad-hoc backup → Backups tab lists the point. Delete. Restore (stopped). Keep NAS plugin JAR on disk until old NAS rows are gone. Remaining NFS guests have **no** ACS backup after cutover unless migrated to Alletra first.

### Phase 6 — schedule and retention

ACS backup schedule; retention deletes **generations** on the array (snap CPG must not grow unbounded). `willDeleteBackupsOnOfferingRemoval` stays false until that is boring. Document NAS cutover.

**A is done** when phases 0–6 pass on throwaway VMs and the JAR+overlays are on all management nodes. Prod VMs only after that.

## A tests (no array)

- Name length ≤ 31; uniqueness; uuid fragment; `@count@` mapping.
- Reconcile Ready ROOT/DATADISK vs set members; ISO skipped; add/remove.
- Mixed pool / different WSAPI URL → error.
- Generation: N uuids ↔ N snap names; delete all-or-nothing.
- Restore refuses if disk count mismatches or VM Running.
- `getName()` is `alletramp`.

## A safety

| Safe | Not safe |
| --- | --- |
| Non-exported vvset; add/remove members | Export vvset to host or host-set |
| CG snapshot of a running throwaway | Revert while Running |
| Rolling MS restart + backup JAR + overlays | Restart KVM agents for this work |
| Throwaway Alletra VMs | Prod VMs until phase 4+ |
|     | `iscsiadm` logout; filling snap CPG; rewriting the fat JAR for the **provider** (overlays are `jar uf` only) |

* * *

# Phase 7 — ACS clone restore (A+)

Not the A ship bar. Needed for ACS `restoreBackedUpVolume` / create-instance-from-backup, and for **landing a C restore in CloudStack**.

- `POST /volumes/{snap}` `createPhysicalCopy`. **Never** promote (`action` 4) the original VM.
- `restoreBackedUpVolume`: online copy of the matching snap (via `copyOf`) to a **new** VV (`ac` + 12 hex). Persist ACS `VolumeVO` Copying with FiberChannel path + `external_name`. KVM attach overlay on start (existing storage plugin).
- `restoreBackupToVM` (create-instance-from-backup): ACS already prepared empty dest VVs. Offline copy each snap onto those dest VVs (deviceId order). Refuse if dest is a member of the production vvset.
- `supportsInstanceFromBackup` → true after this.
- Space-efficient until the clone diverges; still a capacity event.

Can slip after C’s first copy-only milestone if the first C goal is “bytes in Veeam,” not “VM back in ACS from Veeam.”

* * *

# Stage C — Veeam off-array copy (phase 8)

Complements A. Does not replace A. A remains the ACS self-service on-array restore. C copies a generation off the array into a Veeam repository, then deletes the **temporary** array snaps used for the copy (A’s retained generations are a separate policy).

## What C is not

- Not stock Veeam HPE Backup from Storage Snapshots (that is VMware VMFS + CBT + vCenter).
- Not a fork of ACS 4.23 UHAPI (libvirt NBD / qcow2 / not iSCSI).
- Not a second ACS `BackupProvider` in the same zone.
- Not Remote Copy / Peer Persistence (out of scope unless added later as 8b).

## Architecture

```
Veeam job (or ACS hook that starts C after A take)
        │
        ▼
C orchestrator (same sidecar, or small companion)
        │  reuses AlletraVolumeSetClient
        ├─ CG snap (or reuse an A generation, see policy below)
        ├─ online copy or VLUN-export of *snap* VVs — not production VVs —
        │    to a dedicated array host object = Veeam proxy (iSCSI)
        ├─ proxy reads raw LUNs into Veeam repository
        └─ unexport + delete the copy-snaps (and clone VVs if used)
```

Proxy is an array **host** (IQN registered, like KVM nodes). Per-VV VLUNs only. Never export the VV-set. Never `iscsiadm` logout of the Alletra target on the proxy if it holds multiple VLUNs.

## Policy to pin at start of C (not A)

- **Snap source:** (1) take a dedicated short-lived CG snap for the copy, or (2) export an existing A generation. Recommend **(1)** so A retention and C copy cannot delete each other’s snaps. Map Veeam restore point ↔ ACS VM uuid in C’s own metadata (Veeam job notes / a small table), not by overloading `backups.externalId` of A.
- **Incrementals:** Primera does not give Veeam CBT for CloudStack raw VVs. First C ship is **full** (or Veeam synthetic-full). Changed-block is a later 8b.
- **Restore from Veeam:** write into **new** VVs (phase 7 clone path or proxy writes to newly created VVs) + ACS attach. Do not promote A snaps from a Veeam restore. Do not overwrite production VVs in place from the proxy while the VM is mapped to KVM.
- **Who schedules C:** Veeam job (independent of ACS schedule) is simpler and matches “Veeam as repository.” Optional later: ACS schedule triggers C after A take.

## C phases (inside 8)

| 8.0 | Proof: export a **snap** VV (not production) to a throwaway proxy host; read it; unexport; production mapper paths unchanged. |  
| 8.1 | Orchestrate: CG snap → export all members → signal proxy → wait copy → unexport → delete copy-snaps. Failure leaves no leaked exports. |  
| 8.2 | Veeam job wrapper (script or Veeam-supported agent/volume job against the presented LUNs). Record restore-point metadata. |  
| 8.3 | Restore lab: Veeam → new VVs → ACS volumes (needs phase 7). Throwaway VM only. |  
| 8.4 | Runbooks: proxy host on the array, IQN, iSCSI sessions, no logout; capacity of clone-during-copy; Veeam retention vs A snap retention. |

## C safety (extra)

| Safe | Not safe |
| --- | --- |
| Export **snapshot/clone** VVs to the proxy | Export production VVs or the VV-set to the proxy |
| Delete **copy-snaps** after Veeam confirms | Delete A generations from a Veeam job |
| Proxy as its own array host object | Sharing the KVM host-set with the proxy |
|     | Filling snap CPG with C copies that never get deleted |

* * *

# Out of scope

- NAS / libvirt `backup-begin` / qemu-img to NFS (A replaces this for Alletra VMs).
- Forking ACS 4.23 UHAPI to inject Alletra snaps.
- Stock Veeam HPE+VMware BfSS as-is.
- Off-array DR via Remote Copy / replication (possible later 8b, not C v1).
- API-wide `disableHtmlEscaping`.
- Instance (memory) snapshots / qemu-ga quiesce.
- Primera volume plugin rewrite; changing live `volumes.path`.
- Multi-provider in one zone.
- Alletra 5000/6000 (Nimble OS).

# Upstream (later)

Apache PRs: provider, allow-list, Gson volume-info. Until the distro package contains them, sidecar JAR + overlays, same as the storage plugin.

# Done when

**Stage A**

- [ ] Phase 0 array proof (non-exported set; CG vs sequential; name contract; I/O uninterrupted).
- [ ] Module + tests + both overlays.
- [ ] One-disk take / list / delete; `listBackups` parses.
- [ ] Two-disk CG take; partial failure leaves no `BackedUp` generation.
- [ ] In-place restore all-or-nothing; VM stopped.
- [ ] JAR + overlays on all MS; throwaway VM in GUI.
- [ ] Schedule deletes array generations.

**Stage C** (after A)

- [ ] Phase 7 if restores must land in ACS.
- [ ] 8.0 snap-VV export to proxy does not touch production maps.
- [ ] 8.1–8.2 copy to Veeam + no leaked exports/snaps.
- [ ] 8.3 restore lab via new VVs.
- [ ] A generations and C copy-snaps cannot delete each other.

# Pinned Decisions

1.  **A restore is in-place only** (promote onto the same VVs). Clone restore is phase 7, not the A ship bar.
2.  **One synthetic offering** (“Alletra Virtual Copy”). Array comes from the VM’s Primera/AlletraMP disks.
3.  **This repo owns two ACS overlays** (`jar uf`, not a fat-JAR rewrite): allow-list `alletramp` in `BackupManager.validateBackupProviderConfig`, and `VOLUME_INFO_GSON` for FiberChannel `=` in `backed_volumes`.
4.  **Crash-consistent CG** is the A bar. qemu-ga quiesce is out.
5.  **C reuses A’s VV-set client.** It is not a second BackupProvider and not a UHAPI fork.
6.  **C is not stock Veeam HPE BfSS** (that is VMware + VMFS + CBT). C is custom: snap → export to proxy → Veeam repo → delete copy-snaps.

## Two stages

| Stage | Phases | What |
| --- | --- | --- |
| **A** | 0–6 | ACS provider `alletramp`: VV-set CG snapshots replace NAS in the zone |
| **A+** | 7   | Clone restore into ACS (also the landing path for C restores) |
| **C** | 8   | Veeam off-array copy on top of A; does not replace A |

A is on-array (fast promote). C is off-array (Veeam retention/immutability). Do not fork ACS 4.23 UHAPI to inject Alletra snaps.

## Stage A (ship this first)

- Sidecar JAR, provider name `alletramp`, ACS 4.22.1.1.
- One non-exported VV-set per VM; reconcile from ACS disks; `POST /volumesets/<vvset>` `createSnapshot`.
- Mixed pools fail. Names ≤ 31 chars. Persist `{vvset, snaps[]}` on the backup row.
- Take / list / delete / schedule / in-place restore (VM stopped, all-or-nothing revert).
- Phase 0 is go/no-go on the array (membership while I/O runs, CG vs sequential, name contract, promote with VM stopped).
- Phase 5 cutover: overlays + JAR, zone `backup.framework.provider.plugin=alletramp`. NFS guests have no ACS backup after that unless they move to Alletra.

## Stage C (later, phase 8)

Same `AlletraVolumeSetClient`. Dedicated short-lived CG snap for the copy (do not let Veeam delete A generations). Export **snap** VVs (not production, not the set) to a Veeam proxy host on the array. Proxy reads raw LUNs into Veeam. Unexport and delete copy-snaps. First C ship is full copies (no CBT). Restore into ACS uses phase 7 (new VVs + attach).

* * *

When you want implementation, say so and we start at **Phase 0** (array proof) or **Phase 1** (module + tests + overlays) without going through `exit_plan_mode`.
