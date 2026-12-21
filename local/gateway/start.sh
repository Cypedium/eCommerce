#!/bin/sh
# Starts the local gateway (ADR 0010). The services run on the host, which containers reach as host.docker.internal.
# Docker Desktop also gives that name an IPv6 address it does not route: nginx would try it for every service, log a
# failed connection and fall back. So the upstreams get the host's IPv4 address, looked up once at start.
set -eu

host=$(getent ahostsv4 host.docker.internal | awk 'NR == 1 { print $1 }')
if [ -z "$host" ]; then
    echo "host.docker.internal has no IPv4 address; is extra_hosts set in docker-compose.yml?" >&2
    exit 1
fi

cat > /etc/nginx/upstreams.conf <<EOF
upstream catalog     { server $host:8101; }
upstream inventory   { server $host:8102; }
upstream orders      { server $host:8103; }
upstream payments    { server $host:8104; }
upstream fulfillment { server $host:8105; }
EOF

echo "gateway: services on the host at $host"
exec nginx -g 'daemon off;'
