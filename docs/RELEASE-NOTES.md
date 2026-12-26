Apache CloudStack **4.22.2.0** BackupProvider **alletramp** for HPE Primera / Alletra Storage MP Virtual Copy (on-array CG snapshots).

## Artifacts

| File | Install on |
|---|---|
| `cloudstack-plugin-backup-alletra_4.22.2.0_all.deb` | every management node |
| `cloud-plugin-backup-alletra-4.22.2.0.jar` | same as the deb, if you copy the JAR by hand from git |

Debian/Ubuntu only. Download the deb from this release, from `dist/` on `main`, or follow the README. See docs/INSTALL.md. The deb installs the sidecar JAR and applies the `alletramp` allow-list and `VOLUME_INFO_GSON` overlays with `jar uf`. Requires [cloudstack-primera_alletraMP-iscsi](https://github.com/dahampere/cloudstack-primera_alletraMP-iscsi). Do not rewrite `cloudstack-*.jar`. On-array protection, not off-site backup. Do not export the per-VM VV-set. Do not log out the array iSCSI target.

Storage → Backups lists generations. Infrastructure → Backup Repositories is NAS-only and stays empty for this provider.

CloudStack 4.22.1.1 packages remain on tag v4.22.1.1-1. Do not apply the 4.22.1.1 overlay to a 4.22.2.0 management node.
