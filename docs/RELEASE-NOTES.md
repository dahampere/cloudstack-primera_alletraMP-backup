# Release notes

Apache CloudStack **4.22.1.1** `BackupProvider` **`alletramp`**: on-array HPE Primera / Alletra Storage MP Virtual Copy consistency-group snapshots.

This is a solid backup **method** (crash-consistent Virtual Copy, restore in CloudStack). Generations stay on the **same array**. Array snapshot lock is not off-site backup. Separate-tier copy is roadmap Stage C.

## Artifacts

| File | Install on |
|---|---|
| `cloudstack-plugin-backup-alletra_4.22.1.1-1_all.deb` | every management node |
| `cloud-plugin-backup-alletra-4.22.1.1.jar` | same as the deb, if you copy the JAR by hand |

Also apply `overlay/4.22.1.1/` on every management node (`jar uf`). Debian/Ubuntu only. See [INSTALL.md](INSTALL.md).

Requires [`cloudstack-primera_alletraMP-iscsi`](https://github.com/dahampere/cloudstack-primera_alletraMP-iscsi). Do not rewrite `cloudstack-*.jar` with Python `zipfile`. Do not export the per-VM VV-set. Do not log out the array iSCSI target.
