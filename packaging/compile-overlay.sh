#!/usr/bin/env bash
# Compile pin-specific BackupManager overlays at package-build time.
# Management nodes then inject the .class files with jar uf; they do not compile.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
ACS_REF="${ACS_REF:-4.22.2.0}"
ACS_DIR="${ACS_DIR:-$ROOT/../cloudstack}"
OVERLAY="$ROOT/overlay/$ACS_REF"
OUT="${1:-$ROOT/dist/overlay-classes}"

if [[ ! -f "$OVERLAY/BackupManager.java" || ! -f "$OVERLAY/BackupManagerImpl.java" ]]; then
    echo "missing overlay sources in $OVERLAY" >&2
    exit 1
fi
if [[ ! -f "$ACS_DIR/api/target/cloud-api-${ACS_REF}.jar" ]]; then
    echo "ACS api JAR missing under $ACS_DIR — run packaging/build-plugin.sh first" >&2
    exit 1
fi
if [[ ! -f "$ACS_DIR/server/target/cloud-server-${ACS_REF}.jar" ]]; then
    echo "ACS server JAR missing under $ACS_DIR — run packaging/build-plugin.sh first" >&2
    exit 1
fi
if ! command -v mvn >/dev/null 2>&1; then
    echo "mvn not found (needed for overlay compile classpath)" >&2
    exit 1
fi

JAVAC=""
for candidate in \
    "${OVERLAY_JAVA_HOME:+$OVERLAY_JAVA_HOME/bin/javac}" \
    /usr/lib/jvm/java-17-openjdk-amd64/bin/javac \
    /usr/lib/jvm/java-21-openjdk-amd64/bin/javac \
    "$(command -v javac || true)"; do
    [[ -n "$candidate" && -x "$candidate" ]] || continue
    JAVAC="$candidate"
    break
done
if [[ -z "$JAVAC" ]]; then
    echo "javac not found. Overlay classes need JDK 17 (javac --release 17)." >&2
    exit 1
fi
if ! "$JAVAC" --help 2>&1 | grep -q -- '--release'; then
    echo "$JAVAC does not support --release 17" >&2
    exit 1
fi

WORKDIR=$(mktemp -d)
trap 'rm -rf "$WORKDIR"' EXIT
mkdir -p "$WORKDIR/src/org/apache/cloudstack/backup" "$WORKDIR/out"
cp "$OVERLAY/BackupManager.java" "$OVERLAY/BackupManagerImpl.java" \
    "$WORKDIR/src/org/apache/cloudstack/backup/"

(
    cd "$ACS_DIR"
    mvn -pl api -q dependency:build-classpath -DincludeScope=compile \
        -Dmdep.outputFile="$WORKDIR/cp-api.txt"
    mvn -pl server -q dependency:build-classpath -DincludeScope=compile \
        -Dmdep.outputFile="$WORKDIR/cp-server.txt"
)

API_JAR="$ACS_DIR/api/target/cloud-api-${ACS_REF}.jar"
SERVER_JAR="$ACS_DIR/server/target/cloud-server-${ACS_REF}.jar"
API_CP="$API_JAR:$(cat "$WORKDIR/cp-api.txt")"
SERVER_CP="$WORKDIR/out:$SERVER_JAR:$API_JAR:$(cat "$WORKDIR/cp-server.txt")"

echo "compiling overlays with $JAVAC --release 17"
"$JAVAC" --release 17 -cp "$API_CP" -d "$WORKDIR/out" \
    "$WORKDIR/src/org/apache/cloudstack/backup/BackupManager.java"
"$JAVAC" --release 17 -cp "$SERVER_CP" -d "$WORKDIR/out" \
    "$WORKDIR/src/org/apache/cloudstack/backup/BackupManagerImpl.java"

shopt -s nullglob
bm=("$WORKDIR/out/org/apache/cloudstack/backup/BackupManager"*.class)
bmi=("$WORKDIR/out/org/apache/cloudstack/backup/BackupManagerImpl"*.class)
if [[ ${#bm[@]} -eq 0 || ${#bmi[@]} -eq 0 ]]; then
    echo "overlay compile produced no BackupManager / BackupManagerImpl classes" >&2
    exit 1
fi
if ! grep -a -q alletramp "$WORKDIR/out/org/apache/cloudstack/backup/BackupManager.class"; then
    echo "compiled BackupManager.class is missing alletramp" >&2
    exit 1
fi
if ! grep -a -q VOLUME_INFO_GSON "$WORKDIR/out/org/apache/cloudstack/backup/BackupManagerImpl.class"; then
    echo "compiled BackupManagerImpl.class is missing VOLUME_INFO_GSON" >&2
    exit 1
fi

rm -rf "$OUT"
mkdir -p "$OUT/org/apache/cloudstack/backup"
cp -a "$WORKDIR/out/org/apache/cloudstack/backup/"*.class \
    "$OUT/org/apache/cloudstack/backup/"
echo "overlay classes:"
printf '  %s\n' "$OUT/org/apache/cloudstack/backup/"*.class
