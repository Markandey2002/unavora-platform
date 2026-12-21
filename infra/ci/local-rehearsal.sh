#!/usr/bin/env bash
# LOCAL production rehearsal (developer PC with Docker; NOT for the server). Runs the real bundle scripts against
# locally built images with synthetic configuration and a self-signed certificate. No AWS, no SSM, no S3.
#
# Run inside a Linux container that shares the Docker host's network and /srv/unavora, e.g. on Docker Desktop:
#   MSYS_NO_PATHCONV=1 docker run --rm --network host -v /var/run/docker.sock:/var/run/docker.sock \
#     -v /srv/unavora:/srv/unavora -v "$PWD:/repo" -w /repo docker:27-cli sh -c \
#     "apk add -q bash jq curl openssl iproute2 coreutils git && bash infra/ci/local-rehearsal.sh <step> <sha>"
#
#   setup  <sha>          create /srv/unavora (synthetic config, self-signed certificate)
#   deploy <sha> [image-sha]  copy the bundle out of local/unavora-edge:<sha> and run deploy.sh
#                          (image-sha: which local images to use; default = sha. Lets one image set act as 2 releases)
#   cleanup               stop and remove the rehearsal containers AND /srv/unavora (rehearsal data only)
set -euo pipefail
STEP="${1:?setup|deploy|cleanup}"; SHA="${2:-}"; IMG="${3:-$SHA}"
ROOT=/srv/unavora
DOMAIN=unavora.localhost

case "$STEP" in
setup)
  [ ! -e "$ROOT/postgres/pgdata" ] || { echo "rehearsal data already exists in $ROOT; run cleanup first" >&2; exit 1; }
  install -d -m 755 $ROOT $ROOT/releases $ROOT/logs $ROOT/letsencrypt $ROOT/acme $ROOT/clamav
  install -d -m 700 $ROOT/config $ROOT/backups
  install -d -m 700 -o 70 -g 70 $ROOT/postgres
  install -d -m 750 -o 10001 -g 10001 $ROOT/data
  install -d -m 700 -o 10001 -g 10001 $ROOT/data/private-uploads
  install -d -m 755 -o 10001 -g 10001 $ROOT/data/public-media
  gen() { openssl rand -hex 24; }
  dbp="$(gen)"; tok="$(gen)"
  umask 077
  printf 'POSTGRES_PASSWORD=%s\nAPP_DB_PASSWORD=%s\n' "$(gen)" "$dbp" > $ROOT/config/db.env
  cat > $ROOT/config/api.env <<EOF
DB_PASSWORD=$dbp
INTERNAL_SERVICE_TOKEN=$tok
OTP_HMAC_SECRET=$(gen)
CORS_ALLOWED_ORIGINS=https://$DOMAIN
OIDC_ISSUER_URI=http://host.docker.internal:8180/realms/unavora-dev
STAFF_AUTH_MODE=oidc
STAFF_OIDC_ISSUER_URI=http://host.docker.internal:8180/realms/unavora-dev
STAFF_OIDC_CLIENT_ID=web-bff
STAFF_OIDC_CLIENT_SECRET=$(gen)
STAFF_OIDC_REDIRECT_URI=https://$DOMAIN/_bff/staff/callback
STAFF_OIDC_POST_LOGOUT_REDIRECT_URI=https://$DOMAIN/_bff/staff/signed-out
CUSTOMER_GOOGLE_MODE=disabled
WHATSAPP_OTP_MODE=disabled
NOTIFICATIONS_ENABLED=false
EMAIL_PROVIDER=disabled
SES_ENABLED=false
WHATSAPP_PROVIDER=disabled
WHATSAPP_ENABLED=false
EOF
  printf 'INTERNAL_SERVICE_TOKEN=%s\nCUSTOMER_AUTH_MODE=disabled\nSITE_INDEXABLE=false\n' "$tok" > $ROOT/config/web.env
  printf 'DOMAIN=%s\nACME_EMAIL=ops@example.test\nACME_ENABLED=false\nWWW_REDIRECT=true\nHSTS_MAX_AGE=300\nAWS_REGION=ap-south-1\n' "$DOMAIN" > $ROOT/config/deploy.env
  umask 022
  d=$ROOT/letsencrypt/live/$DOMAIN; mkdir -p $d
  openssl req -x509 -newkey rsa:2048 -nodes -days 7 -subj "/CN=$DOMAIN" -addext "subjectAltName=DNS:$DOMAIN,DNS:www.$DOMAIN" \
    -keyout $d/privkey.pem -out $d/fullchain.pem 2> /dev/null
  echo "setup done: synthetic config in $ROOT/config, self-signed certificate for $DOMAIN"
  ;;
deploy)
  [[ "$SHA" =~ ^[0-9a-f]{40}$ ]] || { echo "sha must be 40 hex characters" >&2; exit 2; }
  rel=$ROOT/releases/$SHA
  if [ "$IMG" != "$SHA" ]; then   # alias one local image set under another release SHA
    docker tag "local/unavora-api:$IMG" "local/unavora-api:$SHA"
    docker tag "local/unavora-web:$IMG-production" "local/unavora-web:$SHA-production"
    docker tag "local/unavora-edge:$IMG" "local/unavora-edge:$SHA"
  fi
  rm -rf "$rel.tmp" && mkdir -p "$rel.tmp"
  cid=$(docker create "local/unavora-edge:$SHA"); docker cp "$cid:/bundle/." "$rel.tmp/"; docker rm "$cid" > /dev/null
  rm -rf "$rel" && mv "$rel.tmp" "$rel"
  SKIP_SSM=true SKIP_PULL=true bash "$rel/deploy.sh" production "local/unavora-api:$SHA" \
    "local/unavora-web:$SHA-production" "local/unavora-edge:$SHA"
  ;;
cleanup)
  docker ps -aq --filter label=com.docker.compose.project=unavora | xargs -r docker rm -f > /dev/null
  docker network ls -q --filter label=com.docker.compose.project=unavora | xargs -r docker network rm > /dev/null
  rm -rf "${ROOT:?}"/*
  echo "rehearsal removed"
  ;;
*) echo "unknown step" >&2; exit 2 ;;
esac
