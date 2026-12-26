#!/bin/sh
# Intended to be run on the destination VPS before deploying. No state changes.
set -eu
echo '=== OS and architecture ==='
uname -srm
if [ -r /etc/os-release ]; then
    grep -E '^(ID|VERSION_ID)=' /etc/os-release || :
fi
echo '=== CPU / memory / disk ==='
getconf _NPROCESSORS_ONLN
if [ -r /proc/meminfo ]; then
    awk '/^(MemTotal|MemAvailable|SwapTotal|SwapFree):/ {printf "%s %d MiB\n", $1, $2/1024}' /proc/meminfo
    available_kb=$(awk '$1=="MemAvailable:" {print $2}' /proc/meminfo)
    if [ -n "$available_kb" ] && [ "$available_kb" -lt 256000 ]; then
        echo 'WARNING: less than 250 MiB available; do not deploy before reviewing memory use.'
    fi
fi
df -hP / /var 2>/dev/null || :
echo '=== Relevant listen ports (no process arguments) ==='
if command -v ss >/dev/null 2>&1; then
    if listeners=$(ss -ltnH 2>/dev/null); then
        printf '%s\n' "$listeners" | awk '$4 ~ /:(80|443|8443|8787|8788)$/ {print $4}'
    else
        echo 'Unable to list TCP listeners; verify the proposed port separately.'
    fi
else
    echo 'ss not available; check the proposed listen port manually.'
fi
echo '=== Running services (names only) ==='
if command -v systemctl >/dev/null 2>&1; then
    systemctl is-system-running 2>/dev/null || :
    systemctl list-units --type=service --state=running --no-legend --no-pager 2>/dev/null |
        awk 'tolower($1) ~ /(nginx|caddy|apache|httpd|sing-box|xray|v2ray|hysteria|trojan|docker|haproxy|traefik|lumo)/ { print $1 }' || :
fi
echo 'Preflight only: no files, firewall, proxy or service settings changed.'
