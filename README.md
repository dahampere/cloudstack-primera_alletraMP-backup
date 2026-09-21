# CloudStack Primera / AlletraMP Backup (cloudstack-primera_alletraMP-backup)

Sidecar `BackupProvider` **`alletramp`** for Apache CloudStack **4.22.1.1**. Implements **Stage A** on-array HPE Alletra Storage MP / Primera Virtual Copy consistency-group snapshots (VV-set CG snap + in-place revert).

Requires the companion [`cloudstack-primera_alletraMP-iscsi`](https://github.com/dahampere/cloudstack-primera_alletraMP-iscsi) module for primary storage (per-VM VVs over iSCSI).

**Install:** [docs/INSTALL.md](docs/INSTALL.md)  
**Build:** [docs/BUILD.md](docs/BUILD.md)  
**Roadmap:** [docs/plan.md](docs/plan.md)

This is the public, cleaned, and production-tested version of the Alletra backup module. It is published to sit next to https://github.com/dahampere/cloudstack-primera_alletraMP-iscsi.
