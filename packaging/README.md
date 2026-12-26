# Packaging

| Script | Output |
|---|---|
| `build-plugin.sh` | `dist/cloud-plugin-backup-alletra-4.22.2.0.jar` |
| `build-debs.sh` | `cloudstack-plugin-backup-alletra_4.22.2.0-1_all.deb` and `cloudstack-plugin-backup-alletra-overlay_4.22.2.0-1.tar.gz` |

`make dist` runs both. `ACS_DIR` defaults to `../cloudstack` (tag 4.22.2.0). JDK 11.

Inserts `<module>backup/alletra</module>` after `backup/nas` in ACS `plugins/pom.xml`. Does not rewrite the fat JAR. There is no KVM package.

GitHub Actions (`.github/workflows/release.yml`) does the same on `main` and `v*` tags.
