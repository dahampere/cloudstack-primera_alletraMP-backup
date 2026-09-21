# Management overlays for cloudstack-primera_alletraMP-backup (ACS 4.22.1.1)

Pin: Apache CloudStack **4.22.1.1**. Package: **`cloudstack-management`**. Not KVM hosts.

This repo owns two ACS-core overlays. Apply with `jar uf` and a rolling MS restart. Never rewrite the fat JAR with Python `zipfile`.

| File | Role |
|---|---|
| `BackupManager.java` | Add `alletramp` to `validateBackupProviderConfig` or the zone setting **will not save** |
| `BackupManagerImpl.java` | `VOLUME_INFO_GSON` so FiberChannel `=` in `backed_volumes` does not blank the Backups tab |
| `*.orig` / `*.diff` | Stock 4.22.1.1 vs patched |
| `test_provider_allowlist.py` | Allow-list regression (no ACS compile) |
| `test_volume_info_json.py` | Gson `=` regression (no ACS compile) |
| `install-overlay.sh` | Compile + `jar uf` on a management node |

```bash
python3 overlay/4.22.1.1/test_provider_allowlist.py
python3 overlay/4.22.1.1/test_volume_info_json.py
```

## Install (one control node at a time)

On the node, as root, from a copy of this directory:

```bash
sudo bash install-overlay.sh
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

Reinstall **wipes** these overlays. Restore them in the same play as the package upgrade.

## Out of scope

- `ApiResponseGsonHelper.disableHtmlEscaping()` for every API string
- Rewriting `cloudstack-*.jar` with Python `zipfile`
- KVM agent restarts
