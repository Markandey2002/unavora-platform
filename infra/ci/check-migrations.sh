#!/usr/bin/env bash
# Flyway migration rules (CI, every pull request and push to main). Exit non-zero on any violation.
#   1. every file in db/migration is named V<number>__<lower_snake_description>.sql
#   2. version numbers are unique
#   3. against the base branch: no existing migration is modified, renamed or deleted (Flyway checksums would fail
#      in production), and new migrations have versions higher than every version already on the base branch
#   4. no destructive statement (DROP TABLE/COLUMN/SCHEMA, TRUNCATE, ALTER … TYPE) without an explicit reviewed marker
#      comment `-- reviewed-destructive: <reason>` in the same file (deployment rule: backward-compatible migrations)
#
#   check-migrations.sh [base-ref]     base-ref defaults to origin/main; omitted checks 3 when the ref is missing
set -euo pipefail
DIR=services/api/src/main/resources/db/migration
BASE="${1:-origin/main}"
cd "$(git rev-parse --show-toplevel)"
err=0; bad() { echo "::error file=$1::$2"; err=1; }

declare -A seen
max_head=0
for f in "$DIR"/*.sql; do
  name="$(basename "$f")"
  [[ "$name" =~ ^V([0-9]+)__[a-z0-9_]+\.sql$ ]] || { bad "$f" "name must be V<number>__<lower_snake>.sql"; continue; }
  v="${BASH_REMATCH[1]}"; v=$((10#$v))
  [ -z "${seen[$v]:-}" ] || bad "$f" "duplicate version V$v (also ${seen[$v]})"
  seen[$v]="$name"
  [ "$v" -gt "$max_head" ] && max_head=$v
done

if git rev-parse --verify -q "$BASE^{commit}" > /dev/null; then
  mb="$(git merge-base "$BASE" HEAD)"
  max_base=0
  while read -r name; do
    [[ "$name" =~ ^V([0-9]+)__ ]] && { v=$((10#${BASH_REMATCH[1]})); [ "$v" -gt "$max_base" ] && max_base=$v; }
  done < <(git ls-tree --name-only "$mb" "$DIR/" | xargs -r -n1 basename)
  while read -r status path rest; do
    case "$status" in
      A) [[ "$(basename "$path")" =~ ^V([0-9]+)__ ]] && [ $((10#${BASH_REMATCH[1]})) -le "$max_base" ] \
           && bad "$path" "new migration version must be greater than V$max_base (highest on $BASE)";;
      M*|D*|R*) bad "$path" "existing migration changed ($status) — add a new migration instead";;
    esac
  done < <(git diff --name-status "$mb" HEAD -- "$DIR")
  echo "base $BASE (merge-base ${mb:0:12}): highest version V$max_base; this branch: V$max_head"
else
  echo "base ref $BASE not available: skipped the change checks"
fi

while IFS= read -r f; do
  grep -qi 'reviewed-destructive:' "$f" && continue
  if grep -Eqi '^\s*(DROP\s+(TABLE|SCHEMA|COLUMN)|TRUNCATE|ALTER\s+TABLE.+DROP\s+COLUMN|ALTER\s+TABLE.+ALTER\s+COLUMN.+TYPE)' "$f"; then
    # Only files added on this branch are held to the rule (historic migrations ran before the rule existed).
    if git rev-parse --verify -q "$BASE^{commit}" > /dev/null && \
       git diff --name-only --diff-filter=A "$(git merge-base "$BASE" HEAD)" HEAD -- "$f" | grep -q .; then
      bad "$f" "destructive statement without a '-- reviewed-destructive: <reason>' marker"
    fi
  fi
done < <(ls "$DIR"/*.sql)

[ "$err" = 0 ] && echo "migrations OK (${#seen[@]} files, highest V$max_head)"
exit "$err"
