# Build

Produces a **Debian** sidecar for CloudStack **4.22.2.0**. Needs JDK **11**, Maven, `dpkg-deb` (and `fakeroot` if `dpkg-deb` will not run as non-root), and a sibling [Apache CloudStack](https://github.com/apache/cloudstack) tree at tag `4.22.2.0`:

```bash
git clone --branch 4.22.2.0 --depth 1 https://github.com/apache/cloudstack.git ../cloudstack
export JAVA_HOME=/usr/lib/jvm/java-11-openjdk-amd64
make dist
# dist/cloud-plugin-backup-alletra-4.22.2.0.jar
# dist/cloudstack-plugin-backup-alletra_4.22.2.0-1_all.deb
# dist/cloudstack-plugin-backup-alletra-overlay_4.22.2.0-1.tar.gz
```

`ACS_DIR` defaults to `../cloudstack`. Override if the ACS tree lives elsewhere:

```bash
make dist ACS_DIR=/path/to/cloudstack
```

`VERSION` is the Debian package revision (`4.22.2.0-1`). `ACS_REF` is the CloudStack tag (`4.22.2.0`). Overlay sources live in `overlay/$ACS_REF/`.

`packaging/build-plugin.sh` copies `plugin/backup-alletra` into that ACS tree, inserts the Maven module after `backup/nas`, and packages. It does not change a running cluster. There is no KVM package.

Overlay unit checks (no ACS compile):

```bash
make overlay-test
```

GitHub Actions (`.github/workflows/release.yml`) does the same on `main` and `v*` tags and attaches artifacts to the GitHub Release.

Operators should consume a tagged GitHub Release when one exists, not a compile on a management node. Maintainers: `git tag v4.22.2.0-1 && git push origin v4.22.2.0-1` attaches the deb + JAR + overlay tarball.
