#!/usr/bin/env bash
# Deploys one release ON the EC2 instance (as root, sent by .github/workflows/deploy-production.yml through AWS
# Systems Manager Run Command — no SSH). The workflow has already copied this bundle out of the edge image into
# /srv/unavora/releases/<sha>/.
#
#   deploy.sh <production|staging> <api-image> <web-image> <edge-image>
#
#  1. verify the image references (ECR repository + immutable commit-SHA tag; never `latest`)
#  2. read settings and secrets from SSM Parameter Store /unavora/<env>/{api,web,db,deploy}/ -> /srv/unavora/config
#  3. refuse unsafe configuration (mock adapters, indexing outside production, live SES/WhatsApp without approval)
#  4. pull the exact images
#  5. if the API image changes and a database exists: backup.sh predeploy (dump + verify + S3) — no backup, no deploy
#  6. start the release (Flyway migrations run inside the API at startup; they were reviewed in the pull request)
#  7. wait for readiness, check the Flyway history for failures, record the deployment
#  8. on failure: collect logs, put the PREVIOUS release's images back, record; the database is never rolled back
#
# Expect a short interruption (typically 20–60 s while the API restarts): one instance cannot do zero-downtime swaps.
# Secret values are never printed. PostgreSQL data (/srv/unavora/postgres) and media (/srv/unavora/data) are never
# removed: this script uses neither `down` nor `-v`.
set -euo pipefail
RELEASE_DIR="$(cd "$(dirname "$0")" && pwd)"
. "$RELEASE_DIR/lib.sh"

ENVIRONMENT="${1:?environment}"; API_IMAGE="${2:?api image}"; WEB_IMAGE="${3:?web image}"; EDGE_IMAGE="${4:?edge image}"
case "$ENVIRONMENT" in production|staging) ;; *) fail "unknown environment: $ENVIRONMENT" ;; esac
SKIP_SSM="${SKIP_SSM:-false}"            # true only for local rehearsals: config files already in place
SKIP_PULL="${SKIP_PULL:-false}"          # true only for local rehearsals with locally built images
SHA="$(basename "$RELEASE_DIR")"

# ---- 1. image references ---------------------------------------------------------------------------------------
check_image() {   # check_image <ref> <repo> <expected-tag>
  local ref="$1" repo="${1%:*}" tag="${1##*:}"
  [[ "${repo##*/}" == "$2" ]] || fail "$ref is not from repository $2"
  [[ "$tag" == "$3" ]] || fail "$ref: tag must be $3"
  [[ "$tag" =~ ^[0-9a-f]{40}(-(production|staging|local))?$ ]] || fail "$ref: tag is not a commit SHA"
}
[[ "$SHA" =~ ^[0-9a-f]{40}$ ]] || fail "release folder name must be the 40-character commit SHA (got $SHA)"
check_image "$API_IMAGE" unavora-api "$SHA"
check_image "$EDGE_IMAGE" unavora-edge "$SHA"
check_image "$WEB_IMAGE" unavora-web "$SHA-$ENVIRONMENT"
log "release ${SHA:0:12} for $ENVIRONMENT"

# ---- 2. settings and secrets -----------------------------------------------------------------------------------
install -d -m 700 "$CONFIG"; mkdir -p "$LOGS" "$BACKUPS"
umask 077
REGION="${AWS_REGION:-$(env_value "$CONFIG/deploy.env" AWS_REGION 2>/dev/null || true)}"
fetch_env() {   # fetch_env <ssm-path> <file>
  local tmp; tmp="$(mktemp "$CONFIG/.env.XXXXXX")"
  aws ssm get-parameters-by-path --region "$REGION" --path "$1" --recursive --with-decryption --output json \
    | jq -er '
        .Parameters
        | if length == 0 then error("no parameters under the path") else . end
        | .[]
        | (.Name | split("/") | last) as $k
        | if ($k | test("^[A-Z][A-Z0-9_]*$") | not) then error("bad variable name: \($k)")
          elif (.Value | test("[\n\r]")) then error("multi-line value for \($k)")
          else "\($k)=\(.Value)" end' > "$tmp" \
    || { rm -f "$tmp"; fail "could not read SSM parameters under $1"; }
  mv "$tmp" "$2"
  log "$(wc -l < "$2" | tr -d ' ') settings from $1"
}
if [ "$SKIP_SSM" != true ]; then
  : "${REGION:?AWS_REGION must be set}"
  for part in api web db deploy; do fetch_env "/unavora/$ENVIRONMENT/$part/" "$CONFIG/$part.env"; done
  grep -q '^AWS_REGION=' "$CONFIG/deploy.env" || echo "AWS_REGION=$REGION" >> "$CONFIG/deploy.env"
fi
for f in api web db deploy; do [ -s "$CONFIG/$f.env" ] || fail "$CONFIG/$f.env is missing or empty"; done
# Optional settings that the production profile still references without a default. SSM Parameter Store cannot hold
# an empty value, so an absent parameter becomes an explicit empty variable here (found in the local rehearsal: the
# API refuses to start when GOOGLE_OAUTH_CLIENT_ID is not defined at all, even with Google sign-in disabled).
OPTIONAL_API_KEYS="GOOGLE_OAUTH_CLIENT_ID"
for k in $OPTIONAL_API_KEYS; do grep -q "^$k=" "$CONFIG/api.env" || echo "$k=" >> "$CONFIG/api.env"; done

# ---- 3. guard rails ----------------------------------------------------------------------------------------------
require() {   # require <file> <KEY...>: every key present and non-empty
  local file="$1"; shift
  for k in "$@"; do [ -n "$(env_value "$file" "$k")" ] || fail "$k is not set in $(basename "$file") (SSM /unavora/$ENVIRONMENT/...)"; done
}
require "$CONFIG/db.env" POSTGRES_PASSWORD APP_DB_PASSWORD
require "$CONFIG/api.env" DB_PASSWORD OIDC_ISSUER_URI CORS_ALLOWED_ORIGINS INTERNAL_SERVICE_TOKEN CUSTOMER_GOOGLE_MODE \
  STAFF_AUTH_MODE STAFF_OIDC_ISSUER_URI STAFF_OIDC_CLIENT_ID STAFF_OIDC_CLIENT_SECRET STAFF_OIDC_REDIRECT_URI \
  STAFF_OIDC_POST_LOGOUT_REDIRECT_URI WHATSAPP_OTP_MODE OTP_HMAC_SECRET NOTIFICATIONS_ENABLED EMAIL_PROVIDER WHATSAPP_PROVIDER
require "$CONFIG/web.env" INTERNAL_SERVICE_TOKEN CUSTOMER_AUTH_MODE SITE_INDEXABLE
require "$CONFIG/deploy.env" DOMAIN ACME_EMAIL
[ "$(env_value "$CONFIG/api.env" DB_PASSWORD)" = "$(env_value "$CONFIG/db.env" APP_DB_PASSWORD)" ] \
  || fail "api DB_PASSWORD must equal db APP_DB_PASSWORD"
[ "$(env_value "$CONFIG/api.env" INTERNAL_SERVICE_TOKEN)" = "$(env_value "$CONFIG/web.env" INTERNAL_SERVICE_TOKEN)" ] \
  || fail "INTERNAL_SERVICE_TOKEN differs between api and web"
if grep -Eq '^(CUSTOMER_AUTH_MODE|CUSTOMER_GOOGLE_MODE|WHATSAPP_OTP_MODE|STAFF_AUTH_MODE|MALWARE_SCANNER|WHATSAPP_PROVIDER)=mock$' \
     "$CONFIG/api.env" "$CONFIG/web.env"; then
  fail "a mock adapter is configured for $ENVIRONMENT; refusing to deploy"
fi
if grep -Eq '^(UNAVORA_PUBLIC_INCLUDE_SAMPLE_CONTENT|SPRING_FLYWAY_LOCATIONS)=' "$CONFIG/api.env"; then
  fail "sample content / extra Flyway locations must not be configured outside local development"
fi
if [ "$ENVIRONMENT" != production ] && [ "$(env_value "$CONFIG/web.env" SITE_INDEXABLE)" = true ]; then
  fail "SITE_INDEXABLE=true is allowed only in production"
fi
# Live sending needs a separate, recorded owner approval (deploy/LIVE_EMAIL_APPROVED, deploy/LIVE_WHATSAPP_APPROVED).
if [ "$(env_value "$CONFIG/api.env" SES_ENABLED)" = true ] && [ "$(env_value "$CONFIG/deploy.env" LIVE_EMAIL_APPROVED)" != yes ]; then
  fail "SES_ENABLED=true without LIVE_EMAIL_APPROVED=yes; refusing (live e-mail is not approved)"
fi
if [ "$(env_value "$CONFIG/api.env" WHATSAPP_ENABLED)" = true ] && [ "$(env_value "$CONFIG/deploy.env" LIVE_WHATSAPP_APPROVED)" != yes ]; then
  fail "WHATSAPP_ENABLED=true without LIVE_WHATSAPP_APPROVED=yes; refusing (live WhatsApp is not approved)"
fi
if [ "$(env_value "$CONFIG/deploy.env" MALWARE_SCANNER)" = clamd ] && [[ "$(env_value "$CONFIG/deploy.env" COMPOSE_PROFILES)" != *scanner* ]]; then
  fail "MALWARE_SCANNER=clamd needs COMPOSE_PROFILES=scanner (the clamav container)"
fi
ACME="$(acme_enabled)" || fail "deploy/ACME_ENABLED in SSM must be true or false"
log "configuration checks passed (certificate requests: ACME_ENABLED=$ACME)"

# ---- 4. release .env and images --------------------------------------------------------------------------------
umask 022
DOMAIN="$(env_value "$CONFIG/deploy.env" DOMAIN)"
{
  echo "UNAVORA_ENV=$ENVIRONMENT"
  echo "DOMAIN=$DOMAIN"
  echo "ACME_EMAIL=$(env_value "$CONFIG/deploy.env" ACME_EMAIL)"
  echo "ACME_ENABLED=$ACME"
  echo "API_IMAGE=$API_IMAGE"
  echo "WEB_IMAGE=$WEB_IMAGE"
  echo "EDGE_IMAGE=$EDGE_IMAGE"
  # optional overrides: WWW_REDIRECT, HSTS_MAX_AGE, *_MEM_LIMIT, POSTGRES_IMAGE, CLAMAV_IMAGE
  grep -E '^(WWW_REDIRECT|HSTS_MAX_AGE|[A-Z]+_MEM_LIMIT|POSTGRES_IMAGE|CLAMAV_IMAGE|CERTBOT_IMAGE|COMPOSE_PROFILES|MALWARE_SCANNER)=' "$CONFIG/deploy.env" || true
} > "$RELEASE_DIR/.env"

PREVIOUS=""
[ -L "$CURRENT" ] && PREVIOUS="$(readlink -f "$CURRENT")"
[ "$PREVIOUS" = "$RELEASE_DIR" ] && PREVIOUS=""

if [ "$SKIP_PULL" != true ]; then
  for registry in $(printf '%s\n' "$API_IMAGE" "$WEB_IMAGE" "$EDGE_IMAGE" | cut -d/ -f1 | sort -u); do
    aws ecr get-login-password --region "$REGION" | docker login --username AWS --password-stdin "$registry" > /dev/null
  done
  log "pulling images"
  compose "$RELEASE_DIR" pull --quiet || fail "could not pull the release images (do the tags exist in ECR?)"
fi

# ---- 5. backup before a possible migration ---------------------------------------------------------------------
db_exists=false
if docker ps --format '{{.Names}}' | grep -qx 'unavora-postgres-1'; then
  if docker exec unavora-postgres-1 psql -U postgres -d unavora -At -c \
       "SELECT to_regclass('public.flyway_schema_history') IS NOT NULL" 2>/dev/null | grep -qx t; then db_exists=true; fi
fi
running_api="$(docker inspect --format '{{.Config.Image}}' unavora-api-1 2>/dev/null || true)"
backup_file="none"
if [ "$db_exists" = true ] && [ "$running_api" != "$API_IMAGE" ]; then
  log "API image changes ($([ -n "$running_api" ] && echo "${running_api##*:}" | cut -c1-12 || echo none) -> ${SHA:0:12}): backing up first"
  backup_from="${PREVIOUS:-$RELEASE_DIR}"; backup_script="$RELEASE_DIR/backup.sh"
  out="$(RELEASE_DIR="$backup_from" "$backup_script" predeploy)" || fail "pre-deployment backup FAILED; nothing was changed"
  echo "$out"
  backup_file="$(sed -n 's/^BACKUP_FILE=//p' <<<"$out")"
elif [ "$db_exists" = false ]; then
  log "no existing database: first start, nothing to back up"
else
  log "API image unchanged: no migration possible, no backup needed"
fi
before_version="$( [ "$db_exists" = true ] && docker exec unavora-postgres-1 psql -U postgres -d unavora -At -c \
  "SELECT coalesce(max(version::int),0) FROM flyway_schema_history WHERE success" || echo 0)"

# ---- 6. start ---------------------------------------------------------------------------------------------------
started="$(date +%s)"
log "starting database"
compose "$RELEASE_DIR" up -d postgres
log "starting api, web, nginx, certbot (short interruption while the API restarts)"
compose "$RELEASE_DIR" up -d --remove-orphans
recreate_certbot "$RELEASE_DIR"

# ---- 7. verify -------------------------------------------------------------------------------------------------
migration_ok() {
  local failed; failed="$(docker exec unavora-postgres-1 psql -U postgres -d unavora -At -c \
    "SELECT count(*) FROM flyway_schema_history WHERE NOT success" 2>/dev/null || echo error)"
  [ "$failed" = 0 ]
}
if wait_healthy "${HEALTH_TIMEOUT:-600}" && migration_ok; then
  after_version="$(docker exec unavora-postgres-1 psql -U postgres -d unavora -At -c \
    "SELECT max(version::int) FROM flyway_schema_history WHERE success")"
  ln -sfn "$RELEASE_DIR" "$CURRENT"
  record deploy ok "env=$ENVIRONMENT" "sha=$SHA" "api=$API_IMAGE" "web=$WEB_IMAGE" "edge=$EDGE_IMAGE" \
    "schema_before=V$before_version" "schema_after=V$after_version" "backup=$(basename "$backup_file")" \
    "seconds=$(( $(date +%s) - started ))" "previous=$(basename "${PREVIOUS:-none}")"
  log "release ${SHA:0:12} is live on https://$DOMAIN (schema V$before_version -> V$after_version)"
  # Keep the 5 newest release folders (rollback targets) and images used in the last 14 days.
  ls -1dt "$RELEASES"/*/ 2>/dev/null | tail -n +6 | while read -r old; do
    [ "$(readlink -f "$old")" = "$RELEASE_DIR" ] || rm -rf "$old"
  done
  docker image prune -af --filter "until=336h" > /dev/null || true
  exit 0
fi

# ---- 8. failure: logs, rollback of application images only -----------------------------------------------------
faillog="$LOGS/failed-${SHA:0:12}-$(date -u +%Y%m%dT%H%M%SZ).log"
{ compose "$RELEASE_DIR" ps; compose "$RELEASE_DIR" logs --no-color --tail 200 api web nginx postgres; } > "$faillog" 2>&1 || true
log "NEW RELEASE UNHEALTHY — last API/web log lines (full log: $faillog):"
compose "$RELEASE_DIR" logs --no-color --tail 40 api web || true
migration_ok || log "Flyway history has a FAILED migration — see $faillog and docs/PRODUCTION_DEPLOYMENT_RUNBOOK.md §7 (no automatic database rollback)"
status=rollback-none
if [ -n "$PREVIOUS" ] && [ -f "$PREVIOUS/compose.yaml" ]; then
  log "rolling back to $(basename "$PREVIOUS") (application images only; database and files untouched)"
  apply_acme "$PREVIOUS" "$ACME"
  compose "$PREVIOUS" up -d --remove-orphans
  recreate_certbot "$PREVIOUS"
  if wait_healthy "${HEALTH_TIMEOUT:-600}"; then status=rolled-back; log "rollback healthy"; else status=rollback-unhealthy; log "ROLLBACK ALSO UNHEALTHY — needs attention"; fi
else
  log "no previous release to roll back to"
fi
record deploy failed "env=$ENVIRONMENT" "sha=$SHA" "result=$status" "log=$faillog" "backup=$(basename "$backup_file")" \
  "previous=$(basename "${PREVIOUS:-none}")"
exit 1
