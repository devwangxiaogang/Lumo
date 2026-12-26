#!/bin/sh
# New local loopback install only. Never modify the existing proxy, TLS or firewall.
set -eu
fail() { printf '%s\n' "$*" >&2; exit 1; }
[ "$#" -eq 2 ] || fail 'Usage (as root): install-first.sh /path/to/lumo-gateway-linux-ARCH EXPECTED_SHA256'
[ "$(id -u)" -eq 0 ] || fail 'Run as root from an authenticated SSH session.'
binary=$1
expected=$(printf '%s' "$2" | tr 'A-F' 'a-f')
[ -f "$binary" ] || fail 'Gateway binary not found.'
printf '%s' "$expected" | grep -Eq '^[0-9a-f]{64}$' || fail 'Expected authenticated build SHA-256 required.'
actual=$(sha256sum "$binary" | awk '{print $1}')
[ "$actual" = "$expected" ] || fail 'Binary SHA-256 mismatch.'
command -v systemctl >/dev/null 2>&1 || fail 'systemd is required.'
[ -d /run/systemd/system ] || fail 'systemd is not running.'
command -v ss >/dev/null 2>&1 || fail 'ss is required for listen port preflight.'
ports=$(ss -ltnH) || fail 'Cannot verify listening ports.'
printf '%s\n' "$ports" | awk '$4 ~ /:8787$/ {found=1} END {exit !found}' && fail 'Port 8787 is already in use. Stop without changes.'
available=$(awk '$1=="MemAvailable:" {print $2}' /proc/meminfo)
[ -n "$available" ] && [ "$available" -ge 256000 ] || fail 'Less than 250 MiB available RAM or memory information missing. Review first.'
disk=$(df -Pk /var | awk 'NR==2 {print $4}')
[ -n "$disk" ] && [ "$disk" -ge 512000 ] || fail 'Less than 500 MiB free on /var.'
case "$(uname -m)" in
  x86_64) arch=amd64 ;;
  aarch64|arm64) arch=arm64 ;;
  *) fail 'Unsupported CPU architecture.' ;;
esac
[ "$(basename "$binary")" = "lumo-gateway-linux-$arch" ] || fail "Expected lumo-gateway-linux-$arch artifact."
if [ -e /usr/local/bin/lumo-gateway ] || [ -L /usr/local/bin/lumo-gateway ] ||
   [ -e /etc/systemd/system/lumo-gateway.service ] || [ -L /etc/systemd/system/lumo-gateway.service ] ||
   [ -e /var/lib/lumo-gateway ] || [ -L /var/lib/lumo-gateway ] ||
   systemctl cat lumo-gateway.service >/dev/null 2>&1 ||
   getent passwd lumo-gateway >/dev/null 2>&1 || getent group lumo-gateway >/dev/null 2>&1; then
    fail 'Existing gateway user, files, or unit detected. Use a reviewed upgrade procedure instead.'
fi
scriptdir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
[ -f "$scriptdir/lumo-gateway.service" ] || fail 'Missing reviewed systemd unit next to installer.'
command -v curl >/dev/null 2>&1 || fail 'curl required for health verification.'
command -v runuser >/dev/null 2>&1 || fail 'runuser required.'
nologin=$(command -v nologin) || fail 'nologin required.'
# No installation of distribution packages, no edits to any other service.
useradd --system --user-group --home-dir /var/lib/lumo-gateway --shell "$nologin" lumo-gateway
install -d -o lumo-gateway -g lumo-gateway -m 0700 /var/lib/lumo-gateway
install -m 0755 "$binary" /usr/local/bin/lumo-gateway
runuser -u lumo-gateway -- /usr/local/bin/lumo-gateway init
install -m 0644 "$scriptdir/lumo-gateway.service" /etc/systemd/system/lumo-gateway.service
systemctl daemon-reload
if ! systemctl start lumo-gateway.service; then
    systemctl stop lumo-gateway.service || :
    fail 'Gateway did not start; dedicated files retained for diagnostics. Existing proxy untouched.'
fi
ok=false
for attempt in 1 2 3 4 5; do
    if curl -fsS --noproxy '*' --connect-timeout 2 --max-time 4 http://127.0.0.1:8787/healthz | grep -Fq '"status":"ok"'; then
        ok=true
        break
    fi
    sleep 1
done
if [ "$ok" != true ]; then
    systemctl stop lumo-gateway.service || :
    fail 'Loopback health failed; gateway stopped, data retained. Existing proxy untouched.'
fi
systemctl enable lumo-gateway.service
printf '%s\n' 'Gateway healthy on loopback. Configure provider keys privately, then configure a separate HTTPS ingress after reviewing existing proxy and ports.'
