# CloudStack Primera / AlletraMP backup (Virtual Copy)

Sidecar `BackupProvider` **`alletramp`** for **Apache CloudStack 4.22.2.0** (Debian/Ubuntu). On-array **HPE Primera, 3PAR, Alletra Storage MP, or Alletra 9000** Virtual Copy consistency-group snapshots (WSAPI v1).

Requires [`cloudstack-primera_alletraMP-iscsi`](https://github.com/dahampere/cloudstack-primera_alletraMP-iscsi) for primary storage. This JAR is backup only.

This is **not** NAS, **not** Nimble (Alletra 5000/6000), and **not** off-site backup. CloudStack allows **one** backup provider per zone.

**Install:** this README (deb) · [docs/INSTALL.md](docs/INSTALL.md) (full runbook) · **Build:** [docs/BUILD.md](docs/BUILD.md) · **Roadmap:** [docs/plan.md](docs/plan.md)

## Download the deb

Prebuilt package on GitHub Release [v4.22.2.0](https://github.com/dahampere/cloudstack-primera_alletraMP-backup/releases/tag/v4.22.2.0) and on `main`:

| File | Direct download |
|---|---|
| Management deb (JAR + overlays) | [cloudstack-plugin-backup-alletra_4.22.2.0_all.deb](https://raw.githubusercontent.com/dahampere/cloudstack-primera_alletraMP-backup/main/dist/cloudstack-plugin-backup-alletra_4.22.2.0_all.deb) |
| Sidecar JAR (git install only) | [cloud-plugin-backup-alletra-4.22.2.0.jar](https://raw.githubusercontent.com/dahampere/cloudstack-primera_alletraMP-backup/main/dist/cloud-plugin-backup-alletra-4.22.2.0.jar) |

```bash
curl -fL -o cloudstack-plugin-backup-alletra_4.22.2.0_all.deb \
  https://raw.githubusercontent.com/dahampere/cloudstack-primera_alletraMP-backup/main/dist/cloudstack-plugin-backup-alletra_4.22.2.0_all.deb
```

Copy that deb onto each management node. `apt-get install ./file.deb` needs the file on that machine.

## Install from the deb

Pin: CloudStack **4.22.2.0**, Debian/Ubuntu. The iSCSI overlay must already be installed. The deb installs the sidecar JAR **and** applies the required ACS overlays. You do not unpack an overlay tarball.

On **each management node**, one at a time (HAProxy VIP stays up):

1. Download or copy `cloudstack-plugin-backup-alletra_4.22.2.0_all.deb` onto the node.
2. Install the package:

```bash
sudo apt-get install ./cloudstack-plugin-backup-alletra_4.22.2.0_all.deb
```

3. Rolling-restart management on **this** node, then wait until it is healthy on the VIP:

```bash
sudo systemctl restart cloudstack-management
```

4. Repeat on the next management node. Do **not** restart KVM agents.

The node needs a JDK (`jar`), not only a JRE. The package depends on `openjdk-17-jdk-headless` (or 21). `postinst` injects the overlay classes before you restart.

Then finish CloudStack setup in [docs/INSTALL.md](docs/INSTALL.md): zone `backup.framework.provider.plugin=alletramp`, import offering `alletra-virtual-copy`, assign throwaway VMs.

## Already using an older backup deb

If this node already has `cloudstack-plugin-backup-alletra` (JAR-only) and you applied overlays with `install-overlay.sh` or the overlay tarball:

1. Download the current deb from the link above.
2. On each management node, one at a time: `sudo apt-get install ./cloudstack-plugin-backup-alletra_4.22.2.0_all.deb`
3. Rolling-restart `cloudstack-management`.
4. Stop using the overlay tarball. The new deb owns the overlays. Do not re-run `install-overlay.sh` after a successful deb install.

`apt-get remove cloudstack-plugin-backup-alletra` restores the stock ACS JARs saved by the package.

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
| Backup provider JAR + required ACS-core overlays | every management node | `dist/cloudstack-plugin-backup-alletra_4.22.2.0_all.deb` |
| Same, from git | every management node | the `.jar` plus `overlay/4.22.2.0/install-overlay.sh` |

No KVM package. Host attach stays in the iSCSI overlay.

CloudStack **4.22.1.1** packages remain on tag [v4.22.1.1-1](https://github.com/dahampere/cloudstack-primera_alletraMP-backup/releases/tag/v4.22.1.1-1). Use `overlay/4.22.1.1/` only on that pin. Do not install that overlay on a 4.22.2.0 node.

## License

[Apache License 2.0](LICENSE). Overlay sources are derived from Apache CloudStack `BackupManager` / `BackupManagerImpl`. See [NOTICE](NOTICE).
