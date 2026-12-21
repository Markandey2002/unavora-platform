#!/usr/bin/env bash
# Shared helpers for deploy.sh, rollback.sh, backup.sh, restore.sh and healthcheck.sh (sourced, never run directly).
# Paths (docs/PRODUCTION_DEPLOYMENT_ARCHITECTURE.md §3):
#   /srv/unavora/releases/<sha>/   one folder per release (this bundle + .env)
#   /srv/unavora/current           symlink to the live release
#   /srv/unavora/config/           api.env, web.env, db.env, deploy.env (mode 600, from SSM Parameter Store)
#   /srv/unavora/postgres/         PostgreSQL data (NEVER deleted by any script)
#   /srv/unavora/data/             private-uploads/ and public-media/ (NEVER deleted by any script)
#   /srv/unavora/backups/          local copies of the most recent database dumps
#   /srv/unavora/logs/             deployments.jsonl (deployment metadata), backup.log
# shellcheck disable=SC2034  # used by the scripts that source this file
UNAVORA_ROOT="${UNAVORA_ROOT:-/srv/unavora}"
RELEASES="$UNAVORA_ROOT/releases"
CURRENT="$UNAVORA_ROOT/current"
CONFIG="$UNAVORA_ROOT/config"
BACKUPS="$UNAVORA_ROOT/backups"
LOGS="$UNAVORA_ROOT/logs"

log()  { echo "[$(basename "$0" .sh) $(date -u +%H:%M:%S)] $*"; }
fail() { echo "[$(basename "$0" .sh) $(date -u +%H:%M:%S)] ERROR: $*" >&2; exit 1; }

# docker compose for a given release folder (uses that folder's compose.yaml and .env)
compose() { local dir="$1"; shift; docker compose --project-directory "$dir" -f "$dir/compose.yaml" --env-file "$dir/.env" "$@"; }

# Reads KEY from a KEY=value file without sourcing it (values are never executed or printed).
env_value() { sed -n "s/^$2=//p" "$1" | tail -n 1; }

# Certificate requests (Let's Encrypt). ACME_ENABLED from SSM (/unavora/<env>/deploy/, fetched into
# $CONFIG/deploy.env) normalised to true|false: surrounding spaces/quotes/CR removed, case ignored, absent = false.
# Anything else returns 1 so the caller can refuse instead of silently leaving certificates off.
acme_enabled() {
  local v; v="$(env_value "$CONFIG/deploy.env" ACME_ENABLED 2> /dev/null | tr -d "[:space:]\"'" | tr '[:upper:]' '[:lower:]')"
  case "$v" in true|false) echo "$v" ;; "") echo false ;; *) return 1 ;; esac
}

# certbot reads ACME_ENABLED only when its container is created, so every deploy/rollback writes the CURRENT value
# into the release's .env and recreates certbot (it keeps no state outside /srv/unavora/letsencrypt and /srv/unavora/acme).
apply_acme() {   # apply_acme <release-dir> <true|false>
  if grep -q '^ACME_ENABLED=' "$1/.env"; then sed -i "s/^ACME_ENABLED=.*/ACME_ENABLED=$2/" "$1/.env"
  else echo "ACME_ENABLED=$2" >> "$1/.env"; fi
}
recreate_certbot() {   # recreate_certbot <release-dir>
  compose "$1" up -d --no-deps --force-recreate certbot > /dev/null
  log "certbot recreated; certificate requests (ACME_ENABLED) = $(docker inspect --format '{{range .Config.Env}}{{println .}}{{end}}' \
    unavora-certbot-1 2> /dev/null | sed -n 's/^ACME_ENABLED=//p')"
}

# Appends one JSON line to the deployment log (metadata only, never secrets).
record() {   # record <event> <status> [key=value ...]
  mkdir -p "$LOGS"
  local json; json="$(jq -cn --arg event "$1" --arg status "$2" --arg at "$(date -u +%Y-%m-%dT%H:%M:%SZ)" \
    '{at:$at,event:$event,status:$status}')"
  shift 2
  for kv in "$@"; do json="$(jq -c --arg k "${kv%%=*}" --arg v "${kv#*=}" '. + {($k): $v}' <<<"$json")"; done
  echo "$json" >> "$LOGS/deployments.jsonl"
}

# Health of the running stack: API readiness (actuator, loopback only), website, database, edge.
stack_healthy() {
  curl -fsS --max-time 5 http://127.0.0.1:8081/actuator/health/readiness 2> /dev/null | grep -q '"UP"' || return 1
  curl -fsS --max-time 10 -o /dev/null http://127.0.0.1:3000/en 2> /dev/null || return 1
  curl -fsS --max-time 10 -o /dev/null http://127.0.0.1:3000/hi 2> /dev/null || return 1
  return 0
}
wait_healthy() {   # wait_healthy [seconds]
  local deadline=$(( $(date +%s) + ${1:-420} )) n=0
  while [ "$(date +%s)" -lt "$deadline" ]; do
    stack_healthy && return 0
    n=$((n + 1)); [ $((n % 12)) -eq 0 ] && log "still waiting for readiness ($((n * 5)) s)"
    sleep 5
  done
  return 1
}
