# Build

Produces a **Debian** package for CloudStack **4.22.2.0**. Needs JDK **11** (plugin), JDK **17** (overlay `--release 17` compile), Maven, `dpkg-deb` (and `fakeroot` if `dpkg-deb` will not run as non-root), and a sibling [Apache CloudStack](https://github.com/apache/cloudstack) tree at tag `4.22.2.0`:

```bash
git clone --branch 4.22.2.0 --depth 1 https://github.com/apache/cloudstack.git ../cloudstack
export JAVA_HOME=/usr/lib/jvm/java-11-openjdk-amd64
make dist
# dist/cloud-plugin-backup-alletra-4.22.2.0.jar
# dist/cloudstack-plugin-backup-alletra_4.22.2.0_all.deb
```

The deb contains the sidecar JAR and the prebuilt overlay classes. `packaging/compile-overlay.sh` uses `/usr/lib/jvm/java-17-openjdk-amd64` when present.

`ACS_DIR` defaults to `../cloudstack`. Override if the ACS tree lives elsewhere:

```bash
make dist ACS_DIR=/path/to/cloudstack
```

`VERSION` and `ACS_REF` are both `4.22.2.0` for this pin. Overlay sources live in `overlay/$ACS_REF/`.

`packaging/build-plugin.sh` copies `plugin/backup-alletra` into that ACS tree, inserts the Maven module after `backup/nas`, and packages. `packaging/build-debs.sh` compiles the overlay classes and builds the single management deb. It does not change a running cluster. There is no KVM package.

Overlay unit checks (no ACS compile):

```bash
make overlay-test
```

GitHub Actions (`.github/workflows/release.yml`) does the same on `main` and `v*` tags and attaches artifacts to the GitHub Release.

Operators should download the prebuilt deb from [`dist/`](../dist/) on `main` (README), not compile on a management node. After `make dist`, commit the updated `dist/*.deb` and `dist/*.jar`. A tagged GitHub Release may also attach those files.
