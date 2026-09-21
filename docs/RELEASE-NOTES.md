Apache CloudStack **4.22.1.1** BackupProvider **alletramp** for HPE Primera / Alletra Storage MP Virtual Copy (on-array CG snapshots).

## Artifacts

| File | Install on |
|---|---|
| `cloudstack-plugin-backup-alletra_4.22.1.1-1_all.deb` | every management node |
| `cloud-plugin-backup-alletra-4.22.1.1.jar` | same as the deb, if you copy the JAR by hand |
| `cloudstack-plugin-backup-alletra-overlay_4.22.1.1-1.tar.gz` | every management node (required overlays) |

Debian/Ubuntu only. See docs/INSTALL.md. Requires [cloudstack-primera_alletraMP-iscsi](https://github.com/dahampere/cloudstack-primera_alletraMP-iscsi). Do not rewrite `cloudstack-*.jar`. On-array protection, not off-site backup. Do not export the per-VM VV-set. Do not log out the array iSCSI target.
