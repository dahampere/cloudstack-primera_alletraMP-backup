#!/usr/bin/env bash
# Compile patched BackupManager + BackupManagerImpl and inject them into the
# management JARs that already contain those classes.
# Run as root on a CloudStack 4.22.1.1 management node. Does not restart the service.
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
ROOT="${CS_ROOT:-/usr/share/cloudstack-management}"
LIB="${CS_LIB:-$ROOT/lib}"

if [[ $(id -u) -ne 0 ]]; then
    echo "run as root so the JAR can be updated" >&2
    exit 1
fi

if ! command -v javac >/dev/null 2>&1; then
    for d in /usr/lib/jvm/java-17-openjdk-amd64 /usr/lib/jvm/java-21-openjdk-amd64 \
             /usr/lib/jvm/java-11-openjdk-amd64; do
        if [[ -x "$d/bin/javac" ]]; then
            export PATH="$d/bin:$PATH"
            export JAVA_HOME="$d"
            break
        fi
    done
fi
if ! command -v javac >/dev/null 2>&1; then
    echo "javac not found. On this node: sudo apt-get install -y openjdk-17-jdk-headless" >&2
    exit 1
fi
if ! command -v jar >/dev/null 2>&1; then
    echo "jar not found. Need a JDK, not only a JRE." >&2
    exit 1
fi

find_jar() {
    local class_path=$1
    python3 - "$ROOT" "$class_path" <<'PY'
import os, sys, zipfile
root, needle = sys.argv[1], sys.argv[2]
hits = []
for dirpath, _, files in os.walk(root):
    for name in files:
        if not name.endswith(".jar"):
            continue
        path = os.path.join(dirpath, name)
        try:
            with zipfile.ZipFile(path) as z:
                if needle in z.namelist():
                    hits.append(path)
        except zipfile.BadZipFile:
            continue
if not hits:
    sys.exit(1)
hits.sort(key=lambda p: (0 if os.path.basename(p).startswith("cloudstack-") else 1, p))
print(hits[0])
PY
}

inject() {
    local src=$1
    local simple=$2
    local class_path="org/apache/cloudstack/backup/${simple}.class"
    if [[ ! -f "$src" ]]; then
        echo "missing $src" >&2
        exit 1
    fi
    local jar
    jar=$(find_jar "$class_path") || {
        echo "no JAR under $ROOT contains $class_path" >&2
        exit 1
    }

    local CP
    CP=$(find "$ROOT" -name '*.jar' | paste -sd:)
    local WORKDIR
    WORKDIR=$(mktemp -d)
    mkdir -p "$WORKDIR/src/org/apache/cloudstack/backup" "$WORKDIR/out"
    cp "$src" "$WORKDIR/src/org/apache/cloudstack/backup/${simple}.java"

    echo "compiling $simple with $(command -v javac) against $ROOT"
    echo "target JAR: $jar"
    javac --release 17 -cp "$CP" -d "$WORKDIR/out" \
        "$WORKDIR/src/org/apache/cloudstack/backup/${simple}.java"

    local bak="${jar}.bak.$(date +%Y%m%d%H%M%S)"
    cp -a "$jar" "$bak"
    echo "backup $bak"

    (
        cd "$WORKDIR/out"
        shopt -s nullglob
        classes=(org/apache/cloudstack/backup/${simple}*.class)
        if [[ ${#classes[@]} -eq 0 ]]; then
            echo "javac produced no ${simple}*.class" >&2
            exit 1
        fi
        # Inject only these class files. Do not rewrite the fat JAR with Python zipfile
        # (that produced a 96ms JVM exit: ClassNotFoundException ServerDaemon).
        jar uf "$jar" "${classes[@]}"
        echo "updated class entries:"
        printf '  %s\n' "${classes[@]}"
    )
    rm -rf "$WORKDIR"
    echo "updated $jar"
}

inject "$HERE/BackupManager.java" BackupManager
inject "$HERE/BackupManagerImpl.java" BackupManagerImpl

echo "restart cloudstack-management on this node when ready (rolling, one MS at a time)"
echo "do not restart KVM agents for this overlay"
