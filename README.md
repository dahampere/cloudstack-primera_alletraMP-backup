# CloudStack Primera / AlletraMP backup (Virtual Copy)

Sidecar `BackupProvider` **`alletramp`** for **Apache CloudStack 4.22.2.0** (Debian/Ubuntu). On-array **HPE Primera, 3PAR, Alletra Storage MP, or Alletra 9000** Virtual Copy consistency-group snapshots (WSAPI v1).

Requires [`cloudstack-primera_alletraMP-iscsi`](https://github.com/dahampere/cloudstack-primera_alletraMP-iscsi) for primary storage. This JAR is backup only.

This is **not** NAS, **not** Nimble (Alletra 5000/6000), and **not** off-site backup. CloudStack allows **one** backup provider per zone.

**Install:** [docs/INSTALL.md](docs/INSTALL.md) · **Build:** [docs/BUILD.md](docs/BUILD.md) · **Roadmap:** [docs/plan.md](docs/plan.md)

## Where backups show in the 4.22 UI

| UI page | What you should see |
|---|---|
| Storage → Backups | Virtual Copy generations (`listBackups`) |
| Service Offerings → Backup Offerings | Imported offering `alletra-virtual-copy` |
| Infrastructure → Backup Repositories | Empty for this plugin. That page is NAS NFS/CIFS/Ceph only. |

If Storage → Backups is blank after a take, the Gson overlay is missing on that management node. The management deb applies that overlay; a JAR-only copy does not.

## On-array method

Crash-consistent Virtual Copy, restore in CloudStack (promote or clone). Generations stay on the **same array** as the VM disks. Array HA is not a second copy. Off-array copy is [roadmap Stage C](docs/plan.md).

## Packages

| Piece | Install on | Artifact |
|---|---|---|
| Backup provider JAR + required ACS-core overlays | every management node | `cloudstack-plugin-backup-alletra_4.22.2.0_all.deb` |
| Same, from git | every management node | the `.jar` plus `overlay/4.22.2.0/install-overlay.sh` |

No KVM package. Host attach stays in the iSCSI overlay.

CloudStack **4.22.1.1** packages remain on tag [v4.22.1.1-1](https://github.com/dahampere/cloudstack-primera_alletraMP-backup/releases/tag/v4.22.1.1-1). Use `overlay/4.22.1.1/` only on that pin.

Until a **v4.22.2.0** GitHub Release exists, rebuild with [docs/BUILD.md](docs/BUILD.md). Actions artifacts expire.

## License

[Apache License 2.0](LICENSE). Overlay sources are derived from Apache CloudStack `BackupManager` / `BackupManagerImpl`. See [NOTICE](NOTICE).
