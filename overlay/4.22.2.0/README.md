# Management overlays: alletramp allow-list + listing Gson (ACS 4.22.2.0)

Pin: Apache CloudStack **4.22.2.0**. Package: **`cloudstack-management`**. Not KVM hosts.

This repo owns two ACS-core overlays. The management deb applies them with `jar uf`. Git installs use `install-overlay.sh`. Rolling MS restart. Never rewrite the fat JAR with Python `zipfile`.

| File | Role |
|---|---|
| `BackupManager.java` | Add `alletramp` to `validateBackupProviderConfig` or the zone setting **will not save** |
| `BackupManagerImpl.java` | `VOLUME_INFO_GSON` so FiberChannel `=` in `backed_volumes` does not blank the Backups tab |
| `*.orig` / `*.diff` | Stock 4.22.2.0 vs patched |
| `test_provider_allowlist.py` | Allow-list regression (no ACS compile) |
| `test_volume_info_json.py` | Gson `=` regression (no ACS compile) |
| `install-overlay.sh` | Compile + `jar uf` on a management node |

```bash
python3 overlay/4.22.2.0/test_provider_allowlist.py
python3 overlay/4.22.2.0/test_volume_info_json.py
```

Deb install: the node needs a **JDK** (`jar`), not only a JRE. Overlay classes are compiled at package build. Git `install-overlay.sh` still needs `javac` and `jar`.

Use `overlay/4.22.1.1/` only on CloudStack **4.22.1.1**. Overlay sources are pin-specific: a 4.22.1.1 `BackupManagerImpl` must not be injected into 4.22.2.0.

## Install (one control node at a time)

Preferred: `sudo apt-get install ./cloudstack-plugin-backup-alletra_4.22.2.0_all.deb` (JAR + overlays). See [docs/INSTALL.md](../../docs/INSTALL.md).

From a checkout of this repository:

```bash
sudo bash overlay/4.22.2.0/install-overlay.sh
# review, then:
sudo systemctl restart cloudstack-management
```

Wait until the node is healthy behind HAProxy, then the next control node. Do **not** restart KVM agents.

### Rollback

Restore the newest `*.bak.*` next to each updated JAR, or:

```bash
sudo apt-get install --reinstall cloudstack-management
sudo systemctl restart cloudstack-management
```

Reinstall **wipes** these overlays. If `cloudstack-plugin-backup-alletra` is configured, its dpkg trigger re-applies them. Git installs must re-run `install-overlay.sh`. Reinstall the sidecar deb as well if the upgrade removed it.

## Out of scope

- `ApiResponseGsonHelper.disableHtmlEscaping()` for every API string
- Rewriting `cloudstack-*.jar` with Python `zipfile`
- KVM agent restarts
