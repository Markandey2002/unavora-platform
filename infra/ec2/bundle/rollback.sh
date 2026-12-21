#!/usr/bin/env bash
# Manual rollback ON the instance (through Session Manager or the deploy workflow's "rollback" mode):
#
#   rollback.sh                 -> the release that was live before the current one
#   rollback.sh <sha>           -> a specific kept release (/srv/unavora/releases/<sha>)
#   rollback.sh --list          -> kept releases, newest first
#
# Restores the APPLICATION IMAGES of that release (api, web, nginx) with its compose file. It never touches the
# database or the media folders. If the newer release applied a Flyway migration, the older API must be compatible with
# the newer schema (our rule: migrations are additive/backward-compatible). If it is not, do NOT roll back the images:
# fix forward, or restore the pre-deployment backup with restore.sh (owner approval) — see the runbook §7.
set -euo pipefail
. "$(dirname "$(readlink -f "$0")")/lib.sh"

if [ "${1:-}" = "--list" ]; then
  live="$(readlink -f "$CURRENT" 2>/dev/null || true)"
  ls -1dt "$RELEASES"/*/ | while read -r d; do d="${d%/}"; printf '%s %s\n' "$( [ "$d" = "$live" ] && echo '*' || echo ' ')" "$(basename "$d")"; done
  exit 0
fi

live="$(readlink -f "$CURRENT")" || fail "no current release"
if [ -n "${1:-}" ]; then
  target="$RELEASES/$1"
else
  target="$(grep '"event":"deploy","status":"ok"' "$LOGS/deployments.jsonl" | jq -r '.sha' | tac \
    | while read -r s; do [ "$RELEASES/$s" != "$live" ] && [ -f "$RELEASES/$s/compose.yaml" ] && { echo "$RELEASES/$s"; break; }; done)"
fi
[ -n "$target" ] && [ -f "$target/compose.yaml" ] && [ -f "$target/.env" ] || fail "no kept release to roll back to (${1:-previous})"
[ "$target" != "$live" ] || fail "$(basename "$target") is already live"

log "rolling back $(basename "$live" | cut -c1-12) -> $(basename "$target" | cut -c1-12) (images only)"
# Keep the CURRENT certificate setting (last read from SSM by deploy.sh), not the value saved with the old release.
acme="$(acme_enabled)" || fail "ACME_ENABLED in $CONFIG/deploy.env must be true or false"
apply_acme "$target" "$acme"
compose "$target" up -d --remove-orphans
recreate_certbot "$target"
if wait_healthy "${HEALTH_TIMEOUT:-600}"; then
  ln -sfn "$target" "$CURRENT"
  record rollback ok "from=$(basename "$live")" "to=$(basename "$target")"
  log "rollback healthy"
else
  record rollback failed "from=$(basename "$live")" "to=$(basename "$target")"
  fail "rolled-back release is not healthy — see docs/PRODUCTION_OPERATIONS.md"
fi
