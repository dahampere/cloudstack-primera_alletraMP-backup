Apache CloudStack **4.22.2.0** BackupProvider **alletramp** for HPE Primera / Alletra Storage MP Virtual Copy (on-array CG snapshots).

## Artifacts

| File | Install on |
|---|---|
| `cloudstack-plugin-backup-alletra_4.22.2.0-1_all.deb` | every management node |
| `cloud-plugin-backup-alletra-4.22.2.0.jar` | same as the deb, if you copy the JAR by hand |
| `cloudstack-plugin-backup-alletra-overlay_4.22.2.0-1.tar.gz` | every management node (required overlays) |

Debian/Ubuntu only. See docs/INSTALL.md. Requires [cloudstack-primera_alletraMP-iscsi](https://github.com/dahampere/cloudstack-primera_alletraMP-iscsi). Do not rewrite `cloudstack-*.jar`. On-array protection, not off-site backup. Do not export the per-VM VV-set. Do not log out the array iSCSI target.

Storage → Backups lists generations. Infrastructure → Backup Repositories is NAS-only and stays empty for this provider.

CloudStack 4.22.1.1 packages remain on tag v4.22.1.1-1. Do not apply the 4.22.1.1 overlay to a 4.22.2.0 management node.
