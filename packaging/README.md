# Packaging (cloudstack-primera_alletraMP-backup)

| Script | Output |
|---|---|
| `build-plugin.sh` | `dist/cloud-plugin-backup-alletra-4.22.1.1.jar` |
| `build-debs.sh` | `cloudstack-plugin-backup-alletra_*.deb` (management sidecar only) |

`make dist` runs both. `ACS_DIR` defaults to `../cloudstack` (tag 4.22.1.1). JDK 11.

Inserts `<module>backup/alletra</module>` after `backup/nas` in ACS `plugins/pom.xml`. Does not rewrite the fat JAR.
