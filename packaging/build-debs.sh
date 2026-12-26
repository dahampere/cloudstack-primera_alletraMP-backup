#!/usr/bin/env bash
# Build the management-node Debian package from dist/ JAR.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
VER=$(tr -d ' \n' < "$ROOT/VERSION")
ACS_REF="${ACS_REF:-4.22.2.0}"
JAR="$ROOT/dist/cloud-plugin-backup-alletra-${ACS_REF}.jar"
if [[ ! -f "$JAR" ]]; then
    echo "missing $JAR — run packaging/build-plugin.sh first" >&2
    exit 1
fi

STAGE="$ROOT/dist/stage"
rm -rf "$STAGE"
mkdir -p "$ROOT/dist"

_dpkg_deb() {
    local tree=$1 out=$2
    if command -v fakeroot >/dev/null 2>&1; then
        fakeroot dpkg-deb --build "$tree" "$out"
    elif dpkg-deb --help 2>&1 | grep -q root-owner-is-group; then
        dpkg-deb --root-owner-is-group --build "$tree" "$out"
    else
        dpkg-deb --build "$tree" "$out"
    fi
}

MS="$STAGE/ms"
mkdir -p "$MS/usr/share/cloudstack-management/lib" "$MS/DEBIAN"
cp -a "$JAR" "$MS/usr/share/cloudstack-management/lib/"
cat > "$MS/DEBIAN/control" <<EOF
Package: cloudstack-plugin-backup-alletra
Version: $VER
Section: admin
Priority: optional
Architecture: all
Depends: cloudstack-management
Maintainer: ACS Alletra backup plugin authors
Description: CloudStack $ACS_REF BackupProvider alletramp (cloudstack-primera_alletraMP-backup)
 HPE Alletra Storage MP / Primera Virtual Copy consistency-group snapshots.
 Install on every management node (with the iscsi module), apply overlay/${ACS_REF},
 then rolling-restart cloudstack-management. No KVM package.
EOF
cat > "$MS/DEBIAN/postinst" <<'EOF'
#!/bin/sh
set -e
echo "cloudstack-plugin-backup-alletra: rolling-restart cloudstack-management on each node (do not restart all at once)."
echo "Also run overlay/${ACS_REF}/install-overlay.sh (adds alletramp allow-list + VOLUME_INFO_GSON) or the zone setting will not save and Backups tab may be blank."
exit 0
EOF
chmod 0755 "$MS/DEBIAN/postinst"
_dpkg_deb "$MS" "$ROOT/dist/cloudstack-plugin-backup-alletra_${VER}_all.deb"

OVERLAY_TGZ="$ROOT/dist/cloudstack-plugin-backup-alletra-overlay_${VER}.tar.gz"
tar -C "$ROOT/overlay" --exclude='__pycache__' --exclude='*.pyc' -czf "$OVERLAY_TGZ" "${ACS_REF}"

ls -l "$ROOT/dist"/*.deb "$JAR" "$OVERLAY_TGZ"
