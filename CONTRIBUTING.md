# Contributing

This repo is a sidecar on Apache CloudStack **4.22.1.1**, not a CloudStack fork.

- Pin stays `4.22.1.1` unless you are deliberately retargeting a new ACS release.
- Do not vendor the CloudStack tree. Clone it as a sibling to build (`docs/BUILD.md`).
- Do not commit `config/environment.local`, API keys, array passwords, site inventory, or `dist/` binaries.
- Do not fold this JAR into [`cloudstack-primera_alletraMP-iscsi`](https://github.com/dahampere/cloudstack-primera_alletraMP-iscsi). Volume create/attach stays there.
- The AlletraMP/Primera storage adapter is not this repo. Do not add a second WSAPI client for attach.
- Overlays are `jar uf` only. Never rewrite `cloudstack-*.jar` with Python `zipfile`.
- Do not export the per-VM VV-set. Export stays per-VV, per-host.
- Crash-consistent CG is the bar. Do not wire `quiescevm` (ACS hardcodes that to NAS).
- Stage C (Veeam off-array) reuses `AlletraVolumeSetClient`. It is not a second `BackupProvider`.
- Do not document A as off-site or disaster backup. It is on-array operational recovery. Array snapshot lock is still bound to that array.

Build with `make dist` and `make overlay-test`. Run `bash -n` on the shell scripts you touch.

Debian/Ubuntu `.deb` is the supported package form unless you are adding RPM on purpose.
