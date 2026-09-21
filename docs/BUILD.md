# Build

Produces a **Debian** sidecar JAR + management overlay for CloudStack **4.22.1.1**. Needs JDK **11**, Maven, `dpkg-deb` (and `fakeroot` if `dpkg-deb` will not run as non-root), and a sibling [Apache CloudStack](https://github.com/apache/cloudstack) tree at tag `4.22.1.1`:

```bash
git clone --branch 4.22.1.1 --depth 1 https://github.com/apache/cloudstack.git ../cloudstack
export JAVA_HOME=/usr/lib/jvm/java-11-openjdk-amd64
make dist
# dist/cloud-plugin-backup-alletra-4.22.1.1.jar
# dist/cloudstack-plugin-backup-alletra_4.22.1.1-1_all.deb
```

`ACS_DIR` defaults to `../cloudstack`:

```bash
make dist ACS_DIR=/path/to/cloudstack
```

`packaging/build-plugin.sh` copies `plugin/backup-alletra` into that ACS tree, inserts the Maven module after `backup/nas`, and packages. It does not change a running cluster. There is no KVM package.

Overlay unit checks (no ACS compile):

```bash
make overlay-test
```
