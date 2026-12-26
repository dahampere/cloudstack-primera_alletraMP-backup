#!/usr/bin/env bash
# Inject prebuilt BackupManager overlay classes into the ACS management JARs.
# Used by the Debian package. Does not compile. Does not restart the service.
# Never rewrite cloudstack-*.jar with Python zipfile.
set -euo pipefail

ACS_REF="${ACS_REF:-4.22.2.0}"
CS_ROOT="${CS_ROOT:-/usr/share/cloudstack-management}"
CLASS_DIR="${CLASS_DIR:-/usr/share/cloudstack-plugin-backup-alletra/classes}"
STATE_DIR="${STATE_DIR:-/var/lib/cloudstack-plugin-backup-alletra}"
STOCK_DIR="$STATE_DIR/stock"
MANIFEST="$STATE_DIR/jars.manifest"

if [[ $(id -u) -ne 0 ]]; then
    echo "run as root so the ACS JARs can be updated" >&2
    exit 1
fi

need_jar() {
    if command -v jar >/dev/null 2>&1; then
        return 0
    fi
    local d
    for d in /usr/lib/jvm/java-17-openjdk-amd64 /usr/lib/jvm/java-21-openjdk-amd64 \
             /usr/lib/jvm/java-11-openjdk-amd64; do
        if [[ -x "$d/bin/jar" ]]; then
            export PATH="$d/bin:$PATH"
            return 0
        fi
    done
    echo "jar not found. Install a JDK (openjdk-17-jdk-headless), not only a JRE." >&2
    exit 1
}

check_acs_pin() {
    local ver
    ver=$(dpkg-query -W -f='${Version}' cloudstack-management 2>/dev/null || true)
    if [[ -z "$ver" ]]; then
        echo "cloudstack-management is not installed" >&2
        exit 1
    fi
    ver=${ver#*:}
    case "$ver" in
        "$ACS_REF"|"$ACS_REF"-*) ;;
        *)
            echo "cloudstack-plugin-backup-alletra needs cloudstack-management $ACS_REF (found $ver)" >&2
            exit 1
            ;;
    esac
}

find_jar() {
    local class_path=$1
    python3 - "$CS_ROOT" "$class_path" <<'PY'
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

jar_has_marker() {
    local jar=$1 class_path=$2 marker=$3
    python3 - "$jar" "$class_path" "$marker" <<'PY'
import sys, zipfile
jar, class_path, marker = sys.argv[1], sys.argv[2], sys.argv[3]
try:
    with zipfile.ZipFile(jar) as z:
        data = z.read(class_path)
except (KeyError, zipfile.BadZipFile, FileNotFoundError):
    sys.exit(1)
sys.exit(0 if marker.encode("utf-8") in data else 1)
PY
}

stock_path_for() {
    local jar=$1
    echo "$STOCK_DIR/$(basename "$jar")"
}

newest_overlay_bak() {
    local jar=$1
    local bak
    bak=$(ls -1t "${jar}.bak."* 2>/dev/null | head -n 1 || true)
    if [[ -n "$bak" && -f "$bak" ]]; then
        echo "$bak"
    fi
}

save_stock() {
    local jar=$1 class_path=$2 marker=$3
    local stock bak
    stock=$(stock_path_for "$jar")
    mkdir -p "$STOCK_DIR"
    if jar_has_marker "$jar" "$class_path" "$marker"; then
        if [[ -f "$stock" ]]; then
            return 0
        fi
        bak=$(newest_overlay_bak "$jar")
        if [[ -n "$bak" ]] && ! jar_has_marker "$bak" "$class_path" "$marker"; then
            cp -a "$bak" "$stock"
            echo "saved stock $jar from $bak"
            return 0
        fi
        echo "cannot save stock $jar: overlay already applied and no stock backup exists" >&2
        echo "reinstall cloudstack-management, then reconfigure this package" >&2
        exit 1
    fi
    cp -a "$jar" "$stock"
    echo "saved stock $jar"
}

restore_stock_jar() {
    local jar=$1
    local stock
    stock=$(stock_path_for "$jar")
    if [[ ! -f "$stock" ]]; then
        echo "missing stock copy for $jar" >&2
        exit 1
    fi
    cp -a "$stock" "$jar"
}

inject_classes() {
    local jar=$1
    shift
    local classes=("$@")
    if [[ ${#classes[@]} -eq 0 ]]; then
        echo "no overlay classes to inject into $jar" >&2
        exit 1
    fi
    (
        cd "$CLASS_DIR"
        # Inject only these class files. Do not rewrite the fat JAR with Python zipfile
        # (that produced a 96ms JVM exit: ClassNotFoundException ServerDaemon).
        jar uf "$jar" "${classes[@]}"
    )
    echo "updated $jar"
    printf '  %s\n' "${classes[@]}"
}

write_manifest() {
    mkdir -p "$STATE_DIR"
    printf '%s\n' "$@" > "$MANIFEST"
}

cmd_apply() {
    need_jar
    check_acs_pin
    if [[ ! -d "$CS_ROOT" ]]; then
        echo "not a CloudStack management node ($CS_ROOT missing)" >&2
        exit 1
    fi
    if [[ ! -f "$CLASS_DIR/org/apache/cloudstack/backup/BackupManager.class" ]]; then
        echo "missing prebuilt overlay classes in $CLASS_DIR" >&2
        exit 1
    fi

    local bm_jar bmi_jar
    bm_jar=$(find_jar "org/apache/cloudstack/backup/BackupManager.class") || {
        echo "no JAR under $CS_ROOT contains BackupManager.class" >&2
        exit 1
    }
    bmi_jar=$(find_jar "org/apache/cloudstack/backup/BackupManagerImpl.class") || {
        echo "no JAR under $CS_ROOT contains BackupManagerImpl.class" >&2
        exit 1
    }

    save_stock "$bm_jar" "org/apache/cloudstack/backup/BackupManager.class" "alletramp"
    if [[ "$bmi_jar" != "$bm_jar" ]]; then
        save_stock "$bmi_jar" "org/apache/cloudstack/backup/BackupManagerImpl.class" "VOLUME_INFO_GSON"
    fi

    restore_stock_jar "$bm_jar"
    if [[ "$bmi_jar" != "$bm_jar" ]]; then
        restore_stock_jar "$bmi_jar"
    fi

    shopt -s nullglob
    local c filtered_bm=() bmi_classes=()
    for c in "$CLASS_DIR"/org/apache/cloudstack/backup/BackupManager*.class; do
        c=${c#"$CLASS_DIR"/}
        case "$c" in
            org/apache/cloudstack/backup/BackupManagerImpl*) bmi_classes+=("$c") ;;
            *) filtered_bm+=("$c") ;;
        esac
    done
    inject_classes "$bm_jar" "${filtered_bm[@]}"
    inject_classes "$bmi_jar" "${bmi_classes[@]}"

    if [[ "$bmi_jar" != "$bm_jar" ]]; then
        write_manifest "$bm_jar" "$bmi_jar"
    else
        write_manifest "$bm_jar"
    fi
    echo "overlay applied (alletramp allow-list + VOLUME_INFO_GSON)"
}

cmd_restore() {
    if [[ ! -f "$MANIFEST" ]]; then
        echo "no overlay manifest; nothing to restore"
        return 0
    fi
    local jar stock
    while IFS= read -r jar; do
        [[ -n "$jar" ]] || continue
        stock=$(stock_path_for "$jar")
        if [[ -f "$stock" && -e "$jar" ]]; then
            cp -a "$stock" "$jar"
            echo "restored stock $jar"
        fi
    done < "$MANIFEST"
}

cmd_purge_state() {
    rm -rf "$STATE_DIR"
}

case "${1:-apply}" in
    apply) cmd_apply ;;
    restore) cmd_restore ;;
    purge-state) cmd_purge_state ;;
    *)
        echo "usage: $0 [apply|restore|purge-state]" >&2
        exit 1
        ;;
esac
