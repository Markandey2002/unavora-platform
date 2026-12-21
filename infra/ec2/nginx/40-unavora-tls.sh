#!/bin/sh
# Runs from the nginx image entrypoint before nginx starts. Chooses the site config:
#   - a Let's Encrypt certificate for $DOMAIN exists -> https.conf (HTTP redirects to HTTPS; www -> apex if enabled)
#   - not yet                                        -> http-only.conf (ACME challenges only, everything else 503)
# A background loop re-checks every minute and reloads nginx when the choice changes, and reloads every 6 hours so a
# renewed certificate (written by the certbot container) is picked up without a restart.
set -eu

case "${DOMAIN:-}" in
  ""|*[!a-z0-9.-]*) echo "40-unavora-tls: DOMAIN must be a lower-case host name (got '${DOMAIN:-}')" >&2; exit 1 ;;
esac
case "${HSTS_MAX_AGE:=86400}" in *[!0-9]*|"") echo "40-unavora-tls: HSTS_MAX_AGE must be a number" >&2; exit 1 ;; esac
WWW_REDIRECT="${WWW_REDIRECT:-true}"

CERT="/etc/letsencrypt/live/$DOMAIN/fullchain.pem"
OUT=/etc/nginx/conf.d/unavora.conf
SRC=/etc/nginx/unavora

if [ "$WWW_REDIRECT" = true ]; then
  NAMES="$DOMAIN www.$DOMAIN"
  # www over HTTPS: same certificate (it covers both names), permanent redirect to the apex.
  WWW_SERVER="server { listen 443 ssl; http2 on; server_name www.$DOMAIN; include $SRC/tls.conf; include $SRC/security-headers.conf; return 301 https://$DOMAIN\$request_uri; }"
else
  NAMES="$DOMAIN"; WWW_SERVER=""
fi

render() {   # exit 0 = config changed
  if [ -s "$CERT" ]; then src="$SRC/https.conf"; else src="$SRC/http-only.conf"; fi
  for f in tls.conf security-headers.conf; do
    sed -e "s/__DOMAIN__/$DOMAIN/g" -e "s/__HSTS_MAX_AGE__/$HSTS_MAX_AGE/g" "$SRC/templates/$f" > "$SRC/$f"
  done
  awk -v names="$NAMES" -v domain="$DOMAIN" -v www="$WWW_SERVER" '
    { gsub(/__SERVER_NAMES__/, names); gsub(/__DOMAIN__/, domain); if ($0 == "__WWW_SERVER__") $0 = www; print }' \
    "$src" > "$OUT.new"
  if cmp -s "$OUT.new" "$OUT" 2>/dev/null; then rm -f "$OUT.new"; return 1; fi
  mv "$OUT.new" "$OUT"
  echo "40-unavora-tls: using $(basename "$src") for $NAMES"
}

render || true

(
  i=0
  while :; do
    sleep 60
    i=$((i + 1))
    if render || [ $((i % 360)) -eq 0 ]; then
      nginx -t -q && nginx -s reload || echo "40-unavora-tls: reload skipped (config test failed)" >&2
    fi
  done
) &
