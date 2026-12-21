#!/usr/bin/env bash
# Database (and media) backup to the private S3 backup bucket. Runs ON the instance as root.
#
#   backup.sh daily        nightly systemd timer (unavora-backup.timer): dump + verify + upload; Sundays also to
#                          weekly/, the 1st of the month also to monthly/; then media sync
#   backup.sh predeploy    called by deploy.sh before a new API image (= possible Flyway migration) starts
#   backup.sh manual       on demand (before maintenance)
#
# Steps: pg_dump (custom format, compressed) -> verify (pg_restore --list must read the whole archive and list the
# Flyway history table) -> SHA-256 -> upload with server-side encryption -> verify the uploaded size.
# Exit code is non-zero on ANY failure, so deploy.sh never migrates without a verified backup.
# S3 retention is NOT done here: bucket lifecycle rules expire daily/ after 14 days, weekly/ after 56, monthly/ after
# 186 and predeploy/ after 30 (infra/aws/s3/backup-lifecycle.json). The instance role cannot delete objects.
set -euo pipefail
. "$(dirname "$(readlink -f "$0")")/lib.sh"

KIND="${1:?usage: backup.sh daily|predeploy|manual}"
case "$KIND" in daily|predeploy|manual) ;; *) fail "unknown backup kind: $KIND" ;; esac
RELEASE_DIR="${RELEASE_DIR:-$(readlink -f "$CURRENT")}"
[ -f "$RELEASE_DIR/compose.yaml" ] || fail "no release folder ($RELEASE_DIR)"

BUCKET="$(env_value "$CONFIG/deploy.env" BACKUP_BUCKET || true)"
REGION="$(env_value "$CONFIG/deploy.env" AWS_REGION || true)"
REQUIRE_S3="${REQUIRE_S3:-true}"           # false only for local rehearsals (no AWS)

mkdir -p "$BACKUPS" "$LOGS"; chmod 700 "$BACKUPS"
stamp="$(date -u +%Y%m%dT%H%M%SZ)"
file="$BACKUPS/unavora-$stamp-$KIND.dump"
umask 077

log "dumping database unavora ($KIND)"
compose "$RELEASE_DIR" exec -T postgres pg_dump -U postgres -d unavora --format=custom --compress=6 > "$file.part" \
  || { rm -f "$file.part"; fail "pg_dump failed"; }
mv "$file.part" "$file"
size="$(stat -c %s "$file")"
[ "$size" -gt 1024 ] || fail "dump is suspiciously small ($size bytes)"

log "verifying archive"
listing="$(compose "$RELEASE_DIR" exec -T postgres pg_restore --list < "$file")" || fail "pg_restore cannot read the dump"
grep -q 'TABLE DATA public flyway_schema_history' <<<"$listing" || fail "dump has no Flyway history table data"
tables="$(grep -c 'TABLE DATA public ' <<<"$listing" || true)"
sha="$(sha256sum "$file" | cut -d' ' -f1)"
echo "$sha  $(basename "$file")" > "$file.sha256"
log "dump ok: $size bytes, $tables tables with data, sha256 ${sha:0:16}…"

uploaded=""
if [ -n "$BUCKET" ]; then
  : "${REGION:?AWS_REGION missing in $CONFIG/deploy.env}"
  prefixes=("postgres/$KIND")
  if [ "$KIND" = daily ]; then
    [ "$(date -u +%u)" = 7 ] && prefixes+=("postgres/weekly")
    [ "$(date -u +%d)" = 01 ] && prefixes+=("postgres/monthly")
  fi
  for p in "${prefixes[@]}"; do
    key="$p/$(date -u +%Y/%m)/$(basename "$file")"
    aws s3 cp "$file" "s3://$BUCKET/$key" --region "$REGION" --sse AES256 --only-show-errors \
      --metadata "sha256=$sha,kind=$KIND" || fail "upload to s3://$BUCKET/$key failed"
    remote="$(aws s3api head-object --bucket "$BUCKET" --key "$key" --region "$REGION" --query ContentLength --output text)" \
      || fail "cannot read back s3://$BUCKET/$key"
    [ "$remote" = "$size" ] || fail "uploaded size $remote differs from local $size"
    log "uploaded s3://$BUCKET/$key"
    uploaded="$uploaded s3://$BUCKET/$key"
  done
  if [ "$KIND" = daily ]; then
    # Media: private originals + approved public copies. No --delete: removed files stay in S3 (versioned bucket).
    log "syncing media folders"
    aws s3 sync "$UNAVORA_ROOT/data" "s3://$BUCKET/media" --region "$REGION" --sse AES256 --only-show-errors \
      || fail "media sync failed"
  fi
elif [ "$REQUIRE_S3" = true ]; then
  fail "BACKUP_BUCKET is not set in $CONFIG/deploy.env (set REQUIRE_S3=false only for local rehearsals)"
else
  log "REQUIRE_S3=false: kept the dump locally only"
fi

# Keep the 5 most recent local dumps (S3 holds the history).
ls -1t "$BACKUPS"/unavora-*.dump 2>/dev/null | tail -n +6 | while read -r old; do rm -f "$old" "$old.sha256"; done

record backup ok "kind=$KIND" "file=$(basename "$file")" "bytes=$size" "sha256=$sha" "s3=${uploaded# }"
echo "BACKUP_FILE=$file"
