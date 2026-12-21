#!/usr/bin/env bash
# Restore a database dump made by backup.sh. Runs ON the instance as root.
#
#   restore.sh verify <file.dump | s3://bucket/key>
#       RESTORE TEST (safe, run monthly and after any backup change): restores into a scratch database
#       `unavora_restore_check` in the same PostgreSQL, checks the Flyway history and compares row counts with the live
#       database, then drops the scratch database. The live database is not touched.
#
#   restore.sh production <file.dump | s3://bucket/key> --confirm-replace-production-database
#       DISASTER RECOVERY (needs owner approval, docs/DATABASE_BACKUP_AND_RESTORE.md §5): stops api + web, RENAMES the
#       live database to unavora_before_restore_<timestamp> (kept, never dropped by this script), restores the dump as
#       a new `unavora`, starts api + web and waits for health. To undo: stop api, rename the databases back.
set -euo pipefail
. "$(dirname "$(readlink -f "$0")")/lib.sh"

MODE="${1:?usage: restore.sh verify|production <dump> [--confirm-replace-production-database]}"
SRC="${2:?dump file or s3:// URL}"
RELEASE_DIR="${RELEASE_DIR:-$(readlink -f "$CURRENT")}"
REGION="$(env_value "$CONFIG/deploy.env" AWS_REGION 2>/dev/null || true)"
psql_admin() { compose "$RELEASE_DIR" exec -T postgres psql -U postgres -v ON_ERROR_STOP=1 -At "$@"; }

work="$(mktemp -d "$BACKUPS/.restore.XXXXXX")"; trap 'rm -rf "$work"' EXIT
if [[ "$SRC" == s3://* ]]; then
  log "downloading $SRC"
  aws s3 cp "$SRC" "$work/restore.dump" --region "$REGION" --only-show-errors
  expected="$(aws s3api head-object --bucket "$(cut -d/ -f3 <<<"$SRC")" --key "$(cut -d/ -f4- <<<"$SRC")" \
    --region "$REGION" --query 'Metadata.sha256' --output text 2>/dev/null || true)"
else
  cp "$SRC" "$work/restore.dump"
  expected="$( [ -f "$SRC.sha256" ] && cut -d' ' -f1 "$SRC.sha256" || true)"
fi
actual="$(sha256sum "$work/restore.dump" | cut -d' ' -f1)"
if [ -n "$expected" ] && [ "$expected" != None ]; then
  [ "$expected" = "$actual" ] || fail "checksum mismatch (expected ${expected:0:16}…, got ${actual:0:16}…)"
  log "checksum ok"
else
  log "WARNING: no recorded checksum to compare with"
fi

restore_into() {   # restore_into <database>
  psql_admin -d postgres -c "CREATE DATABASE \"$1\" OWNER unavora_app"
  compose "$RELEASE_DIR" exec -T postgres pg_restore -U postgres -d "$1" --exit-on-error --no-owner --role=unavora_app \
    < "$work/restore.dump"
}
counts() {   # counts <database>: "table rows" for every public table (exact counts; the database is small)
  psql_admin -d "$1" -c "SELECT format('%s %s', c.relname, (xpath('/row/n/text()', query_to_xml(format('SELECT count(*) AS n FROM public.%I', c.relname), false, true, '')))[1]::text)
                         FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                         WHERE n.nspname = 'public' AND c.relkind = 'r' ORDER BY 1"
}

case "$MODE" in
  verify)
    db=unavora_restore_check
    psql_admin -d postgres -c "DROP DATABASE IF EXISTS $db" > /dev/null
    log "restoring into scratch database $db"
    restore_into "$db" || { psql_admin -d postgres -c "DROP DATABASE IF EXISTS $db" > /dev/null; fail "restore failed"; }
    version="$(psql_admin -d "$db" -c "SELECT max(version::int) FROM flyway_schema_history WHERE success")"
    failed="$(psql_admin -d "$db" -c "SELECT count(*) FROM flyway_schema_history WHERE NOT success")"
    [ "$failed" = 0 ] || fail "restored database has failed Flyway entries"
    counts "$db" | LC_ALL=C sort > "$work/restored.txt"
    { counts unavora 2>/dev/null || true; } | LC_ALL=C sort > "$work/live.txt"
    log "restored schema version V$version; tables: $(wc -l < "$work/restored.txt")"
    log "row counts (restored vs live — live may have changed since the dump):"
    LC_ALL=C join -a1 "$work/restored.txt" "$work/live.txt" | awk '{printf "  %-40s %10s %10s\n", $1, $2, ($3==""?"-":$3)}'
    psql_admin -d postgres -c "DROP DATABASE $db" > /dev/null
    record restore-test ok "source=$SRC" "schema=V$version" "sha256=$actual"
    log "RESTORE TEST PASSED"
    ;;
  production)
    [ "${3:-}" = "--confirm-replace-production-database" ] || fail "refusing: add --confirm-replace-production-database"
    keep="unavora_before_restore_$(date -u +%Y%m%d%H%M%S)"
    log "stopping api and web"
    compose "$RELEASE_DIR" stop web api
    psql_admin -d postgres -c "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = 'unavora' AND pid <> pg_backend_pid()" > /dev/null
    log "renaming live database to $keep (kept)"
    psql_admin -d postgres -c "ALTER DATABASE unavora RENAME TO $keep"
    if ! restore_into unavora; then
      log "restore failed: putting the previous database back"
      psql_admin -d postgres -c "DROP DATABASE IF EXISTS unavora" -c "ALTER DATABASE $keep RENAME TO unavora"
      compose "$RELEASE_DIR" up -d api web
      fail "restore failed; previous database reinstated"
    fi
    compose "$RELEASE_DIR" up -d api web
    wait_healthy 420 || fail "restored database is in place but the stack is not healthy — see docs/PRODUCTION_OPERATIONS.md"
    record restore-production ok "source=$SRC" "kept=$keep" "sha256=$actual"
    log "production restored from $SRC; previous database kept as $keep"
    ;;
  *) fail "unknown mode: $MODE" ;;
esac
