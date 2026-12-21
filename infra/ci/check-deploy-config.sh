#!/usr/bin/env bash
# Static checks of the production deployment files (CI job `deploy-config`; also runnable locally with Docker).
#   check-deploy-config.sh compose   renders infra/ec2/bundle/compose.yaml with dummy values and checks exposure rules
#   check-deploy-config.sh nginx     builds the edge image and runs `nginx -t` on the HTTP-only and HTTPS variants
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
SHA=0123456789abcdef0123456789abcdef01234567

case "${1:?compose|nginx}" in
compose)
  # compose.yaml reads its secret env files from /srv/unavora/config (absolute). Create dummies if absent (CI only).
  if [ ! -d /srv/unavora/config ]; then
    SUDO=""; [ "$(id -u)" = 0 ] || SUDO=sudo
    $SUDO mkdir -p /srv/unavora/config
    for f in api web db; do echo "DUMMY=1" | $SUDO tee "/srv/unavora/config/$f.env" > /dev/null; done
  fi
  cat > "$tmp/.env" <<EOF
UNAVORA_ENV=production
DOMAIN=example.test
ACME_EMAIL=ops@example.test
API_IMAGE=123456789012.dkr.ecr.ap-south-1.amazonaws.com/unavora-api:$SHA
WEB_IMAGE=123456789012.dkr.ecr.ap-south-1.amazonaws.com/unavora-web:$SHA-production
EDGE_IMAGE=123456789012.dkr.ecr.ap-south-1.amazonaws.com/unavora-edge:$SHA
EOF
  docker compose -f infra/ec2/bundle/compose.yaml --env-file "$tmp/.env" config --format json > "$tmp/c.json"
  # Only nginx may publish on all interfaces, and only 80/443. Everything else: no ports, or 127.0.0.1 only.
  jq -e '
    [ .services | to_entries[] | .key as $s | (.value.ports // [])[] | {s: $s, ip: (.host_ip // "0.0.0.0"), p: .published} ]
    | all( (.s == "nginx" and (.p == "80" or .p == "443")) or (.ip == "127.0.0.1") )' "$tmp/c.json" > /dev/null \
    || { echo "::error::a service other than nginx publishes a port beyond 127.0.0.1"; jq '.services|map_values(.ports)' "$tmp/c.json"; exit 1; }
  jq -e '(.services.postgres.ports // []) | length == 0' "$tmp/c.json" > /dev/null || { echo "::error::postgres publishes a port"; exit 1; }
  jq -e '.networks.db.internal == true' "$tmp/c.json" > /dev/null || { echo "::error::db network must be internal"; exit 1; }
  jq -e '[.services[] | .restart] | all(. == "unless-stopped")' "$tmp/c.json" > /dev/null || { echo "::error::every service needs restart: unless-stopped"; exit 1; }
  jq -e '[.services[] | .mem_limit] | all(. != null)' "$tmp/c.json" > /dev/null || { echo "::error::every service needs a memory limit"; exit 1; }
  jq -e '[.services[] | .logging.options["max-size"]] | all(. != null)' "$tmp/c.json" > /dev/null || { echo "::error::every service needs log rotation"; exit 1; }
  jq -e '[.services[] | (.volumes // [])[] | select(.type == "volume")] | length == 0' "$tmp/c.json" > /dev/null \
    || { echo "::error::use bind mounts under /srv/unavora, not named volumes (survive any 'down -v')"; exit 1; }
  echo "compose OK: $(jq -r '.services|keys|join(", ")' "$tmp/c.json")"
  ;;
nginx)
  docker build -q -f infra/ec2/edge.Dockerfile -t unavora-edge:check infra/ec2 > /dev/null
  run() {   # run <label> <cert yes|no> <www true|false>  (certificate passed in by environment: no bind mounts)
    local cert="" key=""
    if [ "$2" = yes ]; then
      openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj "/CN=example.test" \
        -keyout "$tmp/key.pem" -out "$tmp/cert.pem" 2> /dev/null
      cert="$(cat "$tmp/cert.pem")"; key="$(cat "$tmp/key.pem")"
    fi
    docker run --rm -e DOMAIN=example.test -e WWW_REDIRECT="$3" -e HSTS_MAX_AGE=86400 -e CERT="$cert" -e KEY="$key" \
      --entrypoint sh unavora-edge:check -c '
        if [ -n "$CERT" ]; then d=/etc/letsencrypt/live/$DOMAIN; mkdir -p $d
          printf "%s\n" "$CERT" > $d/fullchain.pem; printf "%s\n" "$KEY" > $d/privkey.pem; fi
        /docker-entrypoint.d/40-unavora-tls.sh > /dev/null && nginx -t 2>&1 && echo "server blocks: $(grep -c server_name /etc/nginx/conf.d/unavora.conf)"' \
      | sed "s/^/  [$1] /"
    [ "${PIPESTATUS[0]}" = 0 ] || { echo "::error::nginx -t failed for variant $1"; exit 1; }
  }
  run http-only no true
  run https+www yes true
  run https-only-apex yes false
  docker run --rm --entrypoint sh unavora-edge:check -c 'ls /bundle && test -x /bundle/deploy.sh' > /dev/null
  echo "nginx OK"
  ;;
*) echo "usage: $0 compose|nginx" >&2; exit 2 ;;
esac
