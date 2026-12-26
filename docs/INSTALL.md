# Install Alletra Virtual Copy backups

**Pin:** Apache CloudStack **4.22.2.0** packages (not “any 4.22”). **Debian/Ubuntu** management nodes (the artifact is one `.deb`). There is no RPM and no KVM package. CloudStack **4.22.1.1** remains on tag `v4.22.1.1-1`.

**Requires:** [`cloudstack-primera_alletraMP-iscsi`](https://github.com/dahampere/cloudstack-primera_alletraMP-iscsi) already installed (KVM iSCSI overlay + Provider = Primera or AlletraMP). Guests to protect must already have disks on that primary.

HPE Primera / 3PAR / Alletra Storage MP / Alletra 9000 over **WSAPI v1**. This is **not** NAS, not off-site DR, not Veeam, and **not** Nimble Alletra 5k/6k.

The method is solid (array Virtual Copy, crash-consistent, restore in CloudStack). The copy still lives on **this array**. Array snapshot lock is not a second site. See **On-array vs off-site** below.

Provider name **`alletramp`**. Offering external id **`alletra-virtual-copy`**. ACS allows **one** `BackupProvider` per zone.

Do **not** rewrite `cloudstack-*.jar` with Python `zipfile`. Overlays use `jar uf` only. Do **not** fold this JAR into the storage plugin.

## 0. Get the package

Download the prebuilt deb from `main`:

- [cloudstack-plugin-backup-alletra_4.22.2.0_all.deb](https://raw.githubusercontent.com/dahampere/cloudstack-primera_alletraMP-backup/main/dist/cloudstack-plugin-backup-alletra_4.22.2.0_all.deb)

```bash
curl -fL -o cloudstack-plugin-backup-alletra_4.22.2.0_all.deb \
  https://raw.githubusercontent.com/dahampere/cloudstack-primera_alletraMP-backup/main/dist/cloudstack-plugin-backup-alletra_4.22.2.0_all.deb
```

Copy the deb onto each management node. `apt-get install ./file.deb` needs the file present on that machine. Step-by-step deb install is also on the [README](../README.md).

Download the 4.22.2.0 package from GitHub Release [v4.22.2.0](https://github.com/dahampere/cloudstack-primera_alletraMP-backup/releases/tag/v4.22.2.0), or from `dist/` on `main`. CloudStack **4.22.1.1** packages remain on tag [v4.22.1.1-1](https://github.com/dahampere/cloudstack-primera_alletraMP-backup/releases/tag/v4.22.1.1-1). Do not install that overlay on a 4.22.2.0 node.

If you already installed an older backup deb (JAR only) and applied overlays by hand, install this deb on each management node and rolling-restart. Do not unpack an overlay tarball.

To rebuild on a workstation (not on a management node):

```bash
git clone https://github.com/dahampere/cloudstack-primera_alletraMP-backup.git
cd cloudstack-primera_alletraMP-backup
# sibling ACS 4.22.2.0 + JDK 11 for the plugin, JDK 17 to compile overlay classes — see docs/BUILD.md
make dist
# dist/*.deb and dist/*.jar
```

## 1. What this does

On take, the plugin reconciles a **non-exported VV-set** (one per VM) from the instance’s Ready ROOT + DATADISK VVs, then `POST /volumesets/<vvset>` `createSnapshot`. That is one crash-consistent Virtual Copy generation. Live I/O stays QEMU → `/dev/mapper/3<wwn>` → per-host VLUN. The set is metadata; **do not export it** (HPE will auto-VLUN members to every host in the set).

| In this package | Not in this package |
|---|---|
| Take / list / delete backup | NAS / libvirt dump to NFS |
| In-place restore (VM **Stopped**, promote onto the same VVs) | Restore while Running |
| Clone restore (new VVs; extra disk or create-instance-from-backup) | qemu-ga quiesce (`quiescevm` is NAS-only) |
| ACS native schedule + retention of **array** generations | Off-array / cold-tier / immutable-tier copy (roadmap Stage C) |
| Mixed NFS+Alletra VM → take **fails** | Multi-provider in one zone; array or site disaster recovery |
| Listed under **Storage → Backups** | **Infrastructure → Backup Repositories** (NAS NFS/CIFS/Ceph only) |

### On-array vs off-site

This plugin is a **backup method**, not a second storage system. Each CloudStack backup is a Virtual Copy generation on the same Alletra/Primera array as the VM disks.

| Need | This plugin | Traditional backup (separate tier) |
|---|---|---|
| Bad guest write, bad patch, restore yesterday | Yes — promote or clone on the array | Unneeded if this restore works |
| Ransomware that wipes the VM, not the array | Yes, stronger if snaps are locked on the array | Extra |
| Array or site disaster | **No** — snaps die with the array | Yes — copy on other storage |
| Snap CPG full | Can hurt **live** writes | Off-array repo does not share that CPG |

Immutability on the array (snapshot lock / retention) only answers “can someone delete this snap while the array is still up?” Locked snaps on a dead array are still dead. Array HA (two controllers, RAID) is not a second copy.

Until Stage C (off-array repository) exists, tell operators: **on-array protection, not off-site backup.** NAS was the opposite: off-array (TrueNAS) but a bad method for raw Alletra LUNs. This plugin fixed the method and stays on the array.

## 2. Array (already done if primary works)

WSAPI (`https://array/api/v1`, port **443**) from **management** nodes, same credentials as the storage pool `details` (`api_username` / `api_password`). KVM hosts do not need WSAPI.

Snap space comes from the pool’s snap CPG. Exhausting it can fail **guest writes**, not only backups. Size the snap CPG before production schedules.

Optional but recommended before production VMs: prove CG snapshot and live membership on a **throwaway two-disk** Alletra VM with [docs/plan.md](plan.md) Phase 0 (`scripts/phase0-array-proof.sh`). VV-set `createSnapshot` `parameters.name` is a **pattern** (`<snapset>-@count@`); a literal name returns WSAPI 137.

**Never** `iscsiadm` logout of the Alletra/Primera target. One IQN carries many VLUNs. Do not restart `cloudstack-agent` for this plugin.

## 3. Management package (every control node)

The deb installs the sidecar JAR **and** applies the required ACS-core overlays (`jar uf`). Without those overlays the zone setting **will not save** and listing FiberChannel backups can go blank.

| Overlay | Role |
|---|---|
| `BackupManager` | Add `alletramp` to `validateBackupProviderConfig` |
| `BackupManagerImpl` | `VOLUME_INFO_GSON` so `=` in `backed_volumes` is not HTML-escaped |

The node needs a **JDK** (`jar`), not only a JRE. The package depends on `openjdk-17-jdk-headless` (or 21). Overlay classes are compiled at `make dist`; the management node does not need `javac`.

On **each management node**, one at a time (HAProxy VIP stays up):

```bash
sudo apt-get install ./cloudstack-plugin-backup-alletra_4.22.2.0_all.deb
sudo systemctl restart cloudstack-management
# wait until this node is healthy on the VIP, then the next node
```

The JAR lands in `/usr/share/cloudstack-management/lib/`. `postinst` injects the overlay classes before you restart. Ubuntu `needrestart` may restart `cloudstack-management` during `apt-get install`; that restart already sees the overlays.

Do **not** restart KVM agents.

From git instead of a deb (after `make dist`):

```bash
sudo bash scripts/install-ms.sh dist/cloud-plugin-backup-alletra-4.22.2.0.jar
sudo bash overlay/4.22.2.0/install-overlay.sh
sudo systemctl restart cloudstack-management
```

The git overlay path still compiles on the node (`javac` + `jar`). See `overlay/4.22.2.0/README.md`.

A `cloudstack-management` upgrade replaces the ACS JARs and would wipe `jar uf`. This package registers a dpkg trigger on `/usr/share/cloudstack-management/lib` and re-applies the overlays. Still rolling-restart management after that upgrade.

## 4. Zone backup provider

ACS has **one** backup plugin per zone. After this switch, NFS guests in the zone have **no** ACS backup unless they move to Alletra first. Keep the NAS plugin JAR on disk until old NAS `backups` rows are gone or you no longer need to list them.

```
backup.framework.enabled=true
backup.framework.provider.plugin=alletramp
```

Root-admin API keys in `config/environment.local` (copy from `config/environment.example`):

```bash
./scripts/acs-api.sh listBackupProviders
# must include alletramp

./scripts/acs-api.sh listConfigurations name=backup.framework.provider.plugin zoneid=ZONE_UUID
./scripts/acs-api.sh listConfigurations name=backup.framework.enabled zoneid=ZONE_UUID
```

Do not set `quiescevm` on takes or schedules (NAS-only; ACS will reject it for `alletramp`).

## 5. Import offering and assign

`createBackup` needs an imported offering. External id is **`alletra-virtual-copy`** (not a display name).

```bash
cp config/environment.example config/environment.local
# set ACS_URL, ACS_API_KEY, ACS_SECRET_KEY, ACS_ZONE_ID
# throwaway Alletra KVM instance uuid → ACS_VM_ID

./scripts/phase2-acs.sh providers
./scripts/phase2-acs.sh offerings
./scripts/phase2-acs.sh import
# put ACS_BACKUP_OFFERING_ID (the uuid) into environment.local
./scripts/phase2-acs.sh assign
```

Assign **throwaway** Alletra KVM VMs first. Mixed NFS+Alletra disks must fail the take. Prefer a one-disk VM for the first take.

## 6. Take, list, delete

```bash
./scripts/phase2-acs.sh backup
./scripts/phase2-acs.sh list
./scripts/phase2-acs.sh delete <backup-uuid>
```

`listBackups` must return parseable JSON (Gson overlay). The UI page is **Storage → Backups**, not **Infrastructure → Backup Repositories**. `deleteBackup` removes **that generation** on the array (snapset then snap VVs). The VM’s VV-set remains.

Backup size is snap copy-on-write when WSAPI reports it, else 0. It is never the provisioned TiB of the LUN.

## 7. Restore

**In-place** (`restoreBackup`): VM must be **Stopped**. The plugin promotes every snap in the generation onto the same parent VVs (all-or-nothing). Disk-count mismatch (disk added/removed since the point) cannot restore in place; the point must still be deletable.

**Clone** (`restoreBackedUpVolume` / create-instance-from-backup): new VVs (`ac…`) via physical copy. Does **not** promote the original VM. Prefer restore-volume of a DATADISK onto a stopped throwaway as an extra disk. Clone VVs are **not** members of the production vvset.

```bash
./scripts/phase7-acs.sh list
./scripts/phase7-acs.sh restore-volume   # latest backup, DATADISK, onto ACS_VM_ID
# optional: ./scripts/phase7-acs.sh create-vm   # startvm=false
```

Detach/delete clone volumes when the proof is done.

## 8. Schedule and retention

ACS native schedule. Retention calls `deleteBackup`, which must remove **array** generations. `maxbackups=0` never prunes. Ad-hoc GUI takes are **not** on the schedule and are not pruned.

```bash
# optional: ACS_BACKUP_TZ, ACS_BACKUP_MAX, ACS_BACKUP_MINUTE in environment.local
./scripts/phase6-acs.sh list
./scripts/phase6-acs.sh create
```

After `maxbackups+1` **scheduled** takes: oldest ACS backup row gone, `GET /volumesets/<old-snapset>` is 102 (not found), VM vvset still has the disks.

`willDeleteBackupsOnOfferingRemoval` is **false**. Removing the offering does not wipe array snaps.

## 9. Names on the array

Names are deterministic and ≤ 31 characters (`avs` / `as` / `ac` + uuid fragments). Join ACS disks and `backups.external_id` to WSAPI:

```bash
./scripts/trace-vm.sh                         # ACS_VM_ID
./scripts/trace-vm.sh <vm-uuid>
./scripts/trace-vm.sh --vv <array-vv-name>    # reverse, from a VV
```

## 10. Upgrades

| ACS package upgrade | Restore |
|---|---|
| `cloudstack-management` | trigger re-applies overlays; rolling-restart. Reinstall `cloudstack-plugin-backup-alletra` if the sidecar JAR was removed |
| `cloudstack-common` | no change in this repo (KVM overlay is the iSCSI package) |

The management deb moves any older `cloud-plugin-backup-alletra-*.jar` out of `/usr/share/cloudstack-management/lib/` so CloudStack does not load two versions of the plugin. After upgrade, that directory should contain exactly one `cloud-plugin-backup-alletra-4.22.2.0.jar`.

Rolling-restart management only. Do not restart KVM agents. Do not `iscsiadm` logout.

## Rollback

```bash
sudo apt-get remove cloudstack-plugin-backup-alletra
# prerm restores the stock ACS JARs saved on first overlay apply
sudo systemctl restart cloudstack-management
```

If the saved stock copies are gone:

```bash
sudo apt-get install --reinstall cloudstack-management
sudo systemctl restart cloudstack-management
```

Reinstall of `cloudstack-management` without this package installed **wipes** the overlays. Switch the zone plugin back to `nas` only if you still have the NAS JAR and still need NFS backups.

## Troubleshooting

| Symptom | Check |
|---|---|
| Cannot save `backup.framework.provider.plugin=alletramp` | Allow-list overlay missing on **that** node; HAProxy can hit another MS |
| Backups tab blank / listing fails | Gson overlay (`VOLUME_INFO_GSON`) on **that** node; FiberChannel `=` in `backed_volumes`. Confirm you are on Storage → Backups, not Backup Repositories |
| Provider `alletramp` missing | JAR in `/usr/share/cloudstack-management/lib/`, management restarted on **that** node |
| Two `cloud-plugin-backup-alletra-*.jar` files | Reinstall the current deb; postinst moves superseded JARs to `/var/backups/cloudstack-plugin-backup-alletra/` |
| Take fails on mixed disks | All Ready ROOT/DATADISK must be Primera/AlletraMP on the **same** WSAPI URL |
| Take fails WSAPI 137 | Snap name is a pattern (`-@count@`), not a literal |
| Attach path unchanged but snap missing | VV-set exported by mistake; do not export the set |
| In-place restore refused | VM not Stopped; or disk count changed since the point |
| Clone restore created `ac*` VV, ACS volume missing | Persist failed; plugin deletes the clone VV; see management log |
| Snap CPG full / guest write errors | Size snap CPG; retention not deleting generations; `maxbackups=0` |
| “Backup” gone after array/site loss | Expected — generations are on this array; off-site copy is Stage C |
| `ensure-iscsi-sessions` / logout | Wrong repo — that is the iSCSI overlay; never logout the array target |
| Overlay gone after ACS upgrade | Confirm `cloudstack-plugin-backup-alletra` is still configured (`dpkg -l`); trigger should have re-applied `jar uf` |
| Package configure cannot run `jar` | JDK on the management node (`openjdk-17-jdk-headless`), not only a JRE |
| Git `install-overlay.sh` cannot compile | JDK (`javac`/`jar`) on the management node, not only a JRE |
