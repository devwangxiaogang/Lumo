#!/bin/sh
# Upgrade an existing Lumo gateway only. The independent proxy, HTTPS, and firewall are untouched.
set -eu
fail() { printf '%s\n' "$*" >&2; exit 1; }
[ "$#" -eq 2 ] || fail 'Usage (as root): upgrade-verified.sh /path/to/lumo-gateway-linux-ARCH EXPECTED_SHA256'
[ "$(id -u)" -eq 0 ] || fail 'Run as root from an authenticated SSH session.'
umask 077
bin=$1
expected=$(printf '%s' "$2" | tr 'A-F' 'a-f')
printf '%s' "$expected" | grep -Eq '^[0-9a-f]{64}$' || fail 'Expected authenticated build SHA-256 required.'
[ -f "$bin" ] && [ "$(sha256sum "$bin" | awk '{print $1}')" = "$expected" ] || fail 'Artifact checksum mismatch.'
case "$(uname -m)" in x86_64) arch=amd64 ;; aarch64|arm64) arch=arm64 ;; *) fail 'Unsupported CPU architecture.' ;; esac
[ "$(basename "$bin")" = "lumo-gateway-linux-$arch" ] || fail "Expected lumo-gateway-linux-$arch."
target=/usr/local/bin/lumo-gateway
state=/var/lib/lumo-gateway
[ -f "$target" ] && [ ! -L "$target" ] && [ -d "$state" ] && [ ! -L "$state" ] || fail 'Existing gateway installation missing or unexpectedly linked.'
[ "$(systemctl is-active lumo-gateway.service)" = active ] || fail 'Existing gateway is not active; review before upgrading.'
ports=$(ss -ltnH) || fail 'Cannot verify listeners.'
if printf '%s\n' "$ports" | awk '$4 ~ /:8788$/ {found=1} END {exit !found}'; then
    fail 'Close the temporary private admin session before upgrading, to preserve consistent state.'
fi
available=$(awk '$1=="MemAvailable:" {print $2}' /proc/meminfo)
[ -n "$available" ] && [ "$available" -ge 256000 ] || fail 'Less than 250 MiB available memory. Review first.'
install -d -m 0700 /var/backups/lumo-gateway
backup=$(mktemp -d /var/backups/lumo-gateway/upgrade-XXXXXXXX)
chmod 0700 "$backup"
cp -p "$target" "$backup/lumo-gateway.previous"
new=$(mktemp /usr/local/bin/.lumo-gateway-new-XXXXXXXX)
install -m 0755 "$bin" "$new"
# Stop only the dedicated gateway; nothing else uses its unit or loopback endpoint.
stopped=false
replaced=false
rollback() {
    code=$?
    set +e
    if [ "$code" -ne 0 ]; then
        if [ "$replaced" = true ]; then
            systemctl stop lumo-gateway.service || :
            install -m 0755 "$backup/lumo-gateway.previous" "$new"
            mv -f "$new" "$target"
        fi
        if [ "$stopped" = true ]; then systemctl start lumo-gateway.service || :; fi
        printf 'Upgrade unsuccessful; original executable restored when possible. Private state backup: %s\n' "$backup" >&2
    fi
    if [ -f "$new" ]; then rm -f "$new"; fi
    exit "$code"
}
trap rollback EXIT
trap "exit 1" HUP INT TERM
stopped=true
systemctl stop lumo-gateway.service
ports=$(ss -ltnH) || fail "Cannot verify listeners after stopping."
if printf '%s\n' "$ports" | awk '$4 ~ /:8788$/ {found=1} END {exit !found}'; then fail "Admin session reopened. Upgrade cancelled."; fi
# Both gateway and admin must be stopped to copy the SQLite state and master key coherently.
cp -a "$state" "$backup/state"
mv -f "$new" "$target"
replaced=true
systemctl start lumo-gateway.service
ok=false
for attempt in 1 2 3 4 5; do
    if body=$(curl -fsS --noproxy '*' --connect-timeout 2 --max-time 4 http://127.0.0.1:8787/healthz) && printf '%s' "$body" | grep -Fq '"status":"ok"'; then
        ok=true
        break
    fi
    sleep 1
done
[ "$ok" = true ] || fail 'Updated gateway health check failed.'
trap - EXIT HUP INT TERM
printf 'Gateway upgraded, health OK. Private root-only backup retained: %s\n' "$backup"
