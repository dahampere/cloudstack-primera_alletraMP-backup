# Packaging

| Script | Output |
|---|---|
| `build-plugin.sh` | `dist/cloud-plugin-backup-alletra-4.22.2.0.jar` |
| `compile-overlay.sh` | `dist/overlay-classes/` (`BackupManager` / `BackupManagerImpl` `.class`) |
| `build-debs.sh` | `cloudstack-plugin-backup-alletra_4.22.2.0_all.deb` (JAR + overlays) |
| `apply-overlay.sh` | installed in the deb; `postinst` / trigger inject with `jar uf` |

`make dist` runs the plugin build and the deb. `ACS_DIR` defaults to `../cloudstack` (tag 4.22.2.0). Plugin compile: JDK 11. Overlay class compile: JDK 17.

Inserts `<module>backup/alletra</module>` after `backup/nas` in ACS `plugins/pom.xml`. Does not rewrite the fat JAR. There is no KVM package. Overlay sources remain in `overlay/` for git installs (`scripts/install-ms.sh` + `overlay/4.22.2.0/install-overlay.sh`).

Commit `dist/*.deb` and `dist/*.jar` after `make dist`. Do not commit `dist/stage/` or `dist/overlay-classes/`.

GitHub Actions (`.github/workflows/release.yml`) does the same on `main` and `v*` tags.
