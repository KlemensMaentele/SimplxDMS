#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
version="${1:-1.0.1}"
version="${version#v}"
jar="${2:-$root/target/SimplxDMS-1.0-SNAPSHOT.jar}"
if [[ ! "$version" =~ ^[0-9][A-Za-z0-9.+~:-]*$ ]]; then
    echo "Invalid Debian version: $version" >&2
    exit 1
fi
if [[ ! -f "$jar" ]]; then
    echo "Build the web JAR first: mvn clean package -Dmain.class=web.WebServer" >&2
    exit 1
fi
case "$(uname -m)" in
    x86_64) arch=amd64 ;;
    aarch64) arch=arm64 ;;
    *) echo "Unsupported architecture: $(uname -m)" >&2; exit 1 ;;
esac

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
stage="$work/package"
source_dir="$root/packaging/linux"
mkdir -p "$stage/DEBIAN" "$stage/etc" "$stage/lib/systemd/system" \
    "$stage/usr/lib/simplxdms-web" "$stage/usr/share/simplxdms-web" "$root/dist"
install -m 0644 "$jar" "$stage/usr/share/simplxdms-web/SimplxDMS.jar"
install -m 0755 "$source_dir/start" "$stage/usr/lib/simplxdms-web/start"
install -m 0644 "$source_dir/simplxdms-web.service" "$stage/lib/systemd/system/simplxdms-web.service"
install -m 0600 "$source_dir/simplxdms-web.conf" "$stage/etc/simplxdms-web.conf"
for script in postinst prerm postrm; do
    install -m 0755 "$source_dir/$script" "$stage/DEBIAN/$script"
done
printf '/etc/simplxdms-web.conf\n' > "$stage/DEBIAN/conffiles"
cat > "$stage/DEBIAN/control" <<EOF
Package: simplxdms-web
Version: $version
Section: web
Priority: optional
Architecture: $arch
Depends: java21-runtime-headless, systemd, passwd
Maintainer: KlemensMaentele <Klemens.m@protonmail.com>
Homepage: https://github.com/KlemensMaentele/SimplxDMS
Description: Self-hosted SimplxDMS swimming team planner
 Web interface and optimizer with per-account data, managed by systemd.
EOF

output="$root/dist/simplxdms-web_${version}_${arch}.deb"
package_file="$work/simplxdms-web_${version}_${arch}.deb"
if command -v dpkg-deb >/dev/null; then
    dpkg-deb --build --root-owner-group "$stage" "$package_file"
else
    # A Debian package is an ar archive with these three members.
    printf '2.0\n' > "$work/debian-binary"
    tar -C "$stage/DEBIAN" --sort=name --owner=0 --group=0 --numeric-owner -czf "$work/control.tar.gz" .
    tar -C "$stage" --sort=name --owner=0 --group=0 --numeric-owner --exclude='./DEBIAN' \
        -czf "$work/data.tar.gz" .
    (cd "$work" && ar qc "$package_file" debian-binary control.tar.gz data.tar.gz)
fi
mv -f "$package_file" "$output"
echo "Built $output"
