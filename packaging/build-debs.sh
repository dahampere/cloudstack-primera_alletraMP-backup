#!/usr/bin/env bash
# Build the management-node Debian package: sidecar JAR + prebuilt ACS overlays.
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

bash "$ROOT/packaging/compile-overlay.sh" "$ROOT/dist/overlay-classes"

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
PKG_SHARE="$MS/usr/share/cloudstack-plugin-backup-alletra"
mkdir -p "$MS/usr/share/cloudstack-management/lib" "$PKG_SHARE/classes" "$MS/DEBIAN"
cp -a "$JAR" "$MS/usr/share/cloudstack-management/lib/"
cp -a "$ROOT/dist/overlay-classes/." "$PKG_SHARE/classes/"
install -m 0755 "$ROOT/packaging/apply-overlay.sh" "$PKG_SHARE/apply-overlay.sh"

cat > "$MS/DEBIAN/control" <<EOF
Package: cloudstack-plugin-backup-alletra
Version: $VER
Section: admin
Priority: optional
Architecture: all
Depends: cloudstack-management (>= ${ACS_REF}), cloudstack-management (<< 4.22.3), openjdk-17-jdk-headless | openjdk-21-jdk-headless, python3
Maintainer: ACS Alletra backup plugin authors
Description: CloudStack $ACS_REF BackupProvider alletramp (cloudstack-primera_alletraMP-backup)
 HPE Alletra Storage MP / Primera Virtual Copy consistency-group snapshots.
 Install on every management node (with the iscsi module). The package drops
 the sidecar JAR and applies the alletramp / VOLUME_INFO_GSON overlays with
 jar uf. Rolling-restart cloudstack-management. No KVM package.
EOF

# Unquoted so ACS_REF is baked in at build time.
cat > "$MS/DEBIAN/postinst" <<EOF
#!/bin/sh
set -e
ACS_REF=${ACS_REF}
LIB=/usr/share/cloudstack-management/lib
KEEP=cloud-plugin-backup-alletra-\${ACS_REF}.jar
APPLY=/usr/share/cloudstack-plugin-backup-alletra/apply-overlay.sh

move_superseded_jars() {
    # ACS loads every *.jar in LIB. An upgrade changes the versioned filename, and a
    # hand-copied older JAR is not owned by dpkg, so drop superseded plugin JARs.
    if [ -d "\$LIB" ]; then
        for old in "\$LIB"/cloud-plugin-backup-alletra-*.jar; do
            [ -e "\$old" ] || continue
            base=\$(basename "\$old")
            [ "\$base" = "\$KEEP" ] && continue
            bakdir=/var/backups/cloudstack-plugin-backup-alletra
            mkdir -p "\$bakdir"
            mv "\$old" "\$bakdir/\${base}.superseded.\$(date +%Y%m%d%H%M%S)"
            echo "moved superseded \$old out of \$LIB"
        done
    fi
}

apply_package() {
    move_superseded_jars
    ACS_REF="\$ACS_REF" bash "\$APPLY" apply
    echo "cloudstack-plugin-backup-alletra: rolling-restart cloudstack-management on this node (one node at a time)."
    echo "Do not restart KVM agents. Zone provider and offering import are still operator steps."
}

case "\$1" in
    configure)
        apply_package
        ;;
    triggered)
        apply_package
        ;;
esac
exit 0
EOF

cat > "$MS/DEBIAN/postrm" <<'EOF'
#!/bin/sh
set -e
# Stock JARs are restored in prerm while apply-overlay.sh is still present.
if [ "$1" = purge ]; then
    rm -rf /var/lib/cloudstack-plugin-backup-alletra
fi
exit 0
EOF

cat > "$MS/DEBIAN/triggers" <<'EOF'
# Re-apply overlays after cloudstack-management replaces the ACS JARs.
interest /usr/share/cloudstack-management/lib
EOF

cat > "$MS/DEBIAN/prerm" <<'EOF'
#!/bin/sh
set -e
APPLY=/usr/share/cloudstack-plugin-backup-alletra/apply-overlay.sh
# Restore stock ACS JARs while this package's helper is still on disk.
# postrm runs after files are removed, so restore cannot wait until then.
case "$1" in
    remove|deconfigure)
        if [ -x "$APPLY" ]; then
            bash "$APPLY" restore
        fi
        ;;
esac
exit 0
EOF

chmod 0755 "$MS/DEBIAN/postinst" "$MS/DEBIAN/postrm" "$MS/DEBIAN/prerm"
_dpkg_deb "$MS" "$ROOT/dist/cloudstack-plugin-backup-alletra_${VER}_all.deb"

# Operator install is the single deb. Overlay sources stay in git for
# scripts/install-ms.sh + overlay/$ACS_REF/install-overlay.sh.
rm -f "$ROOT/dist/cloudstack-plugin-backup-alletra-overlay_${VER}.tar.gz"

ls -l "$ROOT/dist"/*.deb "$JAR"
dpkg-deb -c "$ROOT/dist/cloudstack-plugin-backup-alletra_${VER}_all.deb"
