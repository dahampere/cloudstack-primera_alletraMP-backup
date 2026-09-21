#!/usr/bin/env bash
# Build cloud-plugin-backup-alletra against Apache CloudStack 4.22.1.1.
# Copies the module into the ACS tree and compiles with Maven (-am), same as
# the iSCSI overlay. Then runs this module's unit tests. Does not modify a
# running cluster.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
ACS_REF="${ACS_REF:-4.22.1.1}"
ACS_DIR="${ACS_DIR:-$ROOT/../cloudstack}"
if [[ -z "${JAVA_HOME:-}" || ! -x "${JAVA_HOME}/bin/java" ]]; then
    if [[ -x /usr/lib/jvm/java-11-openjdk-amd64/bin/java ]]; then
        JAVA_HOME=/usr/lib/jvm/java-11-openjdk-amd64
    fi
fi
if [[ -n "${JAVA_HOME:-}" ]]; then
    export JAVA_HOME
    export PATH="$JAVA_HOME/bin:${PATH:-/usr/bin}"
fi

if [[ ! -f "$ROOT/plugin/backup-alletra/pom.xml" ]]; then
    echo "missing $ROOT/plugin/backup-alletra" >&2
    exit 1
fi

if [[ ! -f "$ACS_DIR/plugins/pom.xml" ]]; then
    echo "ACS tree not found at $ACS_DIR" >&2
    echo "Clone: git clone --branch $ACS_REF --depth 1 https://github.com/apache/cloudstack.git $ACS_DIR" >&2
    exit 1
fi

if ! command -v mvn >/dev/null 2>&1; then
    echo "mvn not found" >&2
    exit 1
fi

rm -rf "$ACS_DIR/plugins/backup/alletra"
cp -a "$ROOT/plugin/backup-alletra" "$ACS_DIR/plugins/backup/alletra"
python3 "$ROOT/packaging/insert-acs-module.py" "$ACS_DIR/plugins/pom.xml"

(
    cd "$ACS_DIR"
    # Same reactor as the iSCSI overlay. Skip ACS-core tests (33 modules).
    mvn -pl plugins/backup/alletra -am install -DskipTests -Dcheckstyle.skip=true
    mvn -pl plugins/backup/alletra test -Dcheckstyle.skip=true
)

mkdir -p "$ROOT/dist"
cp -a "$ACS_DIR/plugins/backup/alletra/target/cloud-plugin-backup-alletra-${ACS_REF}.jar" \
    "$ROOT/dist/"
ls -l "$ROOT/dist/cloud-plugin-backup-alletra-${ACS_REF}.jar"
