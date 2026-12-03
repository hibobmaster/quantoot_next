#!/bin/sh
set -eu

case "${1:-}" in
    ''|--gce) ;;
    *) printf 'Usage: %s [--gce]\n' "$0" >&2; exit 2 ;;
esac

network=quantoot-ci
bridge=$(docker network inspect --format '{{index .Options "com.docker.network.bridge.name"}}' "$network")
if [ -z "$bridge" ]; then
    bridge=$(docker network inspect --format 'br-{{slice .Id 0 12}}' "$network")
fi
case "$bridge" in
    ''|*[!a-zA-Z0-9_.-]*) exit 1 ;;
esac

{
    if nft list table inet quantoot_ci_cache >/dev/null 2>&1; then
        printf 'delete table inet quantoot_ci_cache\n'
    fi
    cat <<EOF
table inet quantoot_ci_cache {
    chain input {
        type filter hook input priority -5; policy accept;
        tcp dport 49232 iifname != "lo" drop
        tcp dport 49231 iifname != { "lo", "$bridge" } drop
EOF
    if [ "${1:-}" = --gce ]; then
        cat <<EOF
        iifname "$bridge" tcp dport 49231 accept
        iifname "$bridge" ct state new drop
    }
    chain forward {
        type filter hook forward priority -5; policy accept;
        iifname "$bridge" ip daddr 169.254.169.254 meta l4proto { tcp, udp } th dport 53 accept
        iifname "$bridge" ip daddr 169.254.169.254 drop
        iifname "$bridge" ip6 daddr fd20:ce::254 meta l4proto { tcp, udp } th dport 53 accept
        iifname "$bridge" ip6 daddr fd20:ce::254 drop
EOF
    fi
    printf '    }\n}\n'
} | nft -f -
