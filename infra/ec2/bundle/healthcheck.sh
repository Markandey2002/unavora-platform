#!/usr/bin/env bash
# Read-only health report ON the instance (Session Manager, or the deploy workflow after a deployment).
#   healthcheck.sh            -> human-readable report, exit 0 when healthy
#   healthcheck.sh --public   -> also checks https://<domain> through nginx and TLS from the instance
set -uo pipefail
. "$(dirname "$(readlink -f "$0")")/lib.sh"

ok=true
check() { if eval "$2" > /dev/null 2>&1; then echo "  OK    $1"; else echo "  FAIL  $1"; ok=false; fi; }
live="$(readlink -f "$CURRENT" 2>/dev/null || echo none)"
echo "release: $(basename "$live")"
echo "containers:"
docker ps --filter label=com.docker.compose.project=unavora --format '  {{.Names}}\t{{.Status}}' | sort
echo "checks:"
check "api readiness (127.0.0.1:8081)"    "curl -fsS --max-time 5 http://127.0.0.1:8081/actuator/health/readiness | grep -q '\"UP\"'"
check "api liveness"                       "curl -fsS --max-time 5 http://127.0.0.1:8081/actuator/health/liveness | grep -q '\"UP\"'"
check "website /en (127.0.0.1:3000)"       "curl -fsS --max-time 10 -o /dev/null http://127.0.0.1:3000/en"
check "website /hi"                        "curl -fsS --max-time 10 -o /dev/null http://127.0.0.1:3000/hi"
check "postgres accepts connections"       "docker exec unavora-postgres-1 pg_isready -U postgres -d unavora"
check "no failed Flyway migrations"        "[ \"\$(docker exec unavora-postgres-1 psql -U postgres -d unavora -At -c 'SELECT count(*) FROM flyway_schema_history WHERE NOT success')\" = 0 ]"
if docker ps --format '{{.Names}}' | grep -qx unavora-clamav-1; then
  check "clamd answers"                    "docker exec unavora-clamav-1 clamdcheck.sh"
else
  echo "  --    clamd not running (scanner profile off: uploads stay not_scanned)"
fi
check "postgres port NOT published"        "! ss -ltn | grep -q ':5432 '"
check "api port 8080 NOT published"        "! ss -ltn | grep -q ':8080 '"
check "root disk below 80%"                "[ \$(df --output=pcent / | tail -1 | tr -dc 0-9) -lt 80 ]"
last_backup="$(grep '"event":"backup","status":"ok"' "$LOGS/deployments.jsonl" 2>/dev/null | tail -1 | jq -r .at 2>/dev/null)"
check "a backup in the last 26 hours ($last_backup)" "[ -n '$last_backup' ] && [ \$(( \$(date +%s) - \$(date -d '$last_backup' +%s) )) -lt 93600 ]"
if [ "${1:-}" = "--public" ]; then
  domain="$(env_value "$live/.env" DOMAIN)"
  check "https://$domain/en"                "curl -fsS --max-time 15 -o /dev/null https://$domain/en"
  check "https://$domain/actuator is 404"   "[ \"\$(curl -s -o /dev/null -w '%{http_code}' https://$domain/actuator/health)\" = 404 ]"
  check "certificate valid > 14 days"       "echo | openssl s_client -connect 127.0.0.1:443 -servername $domain 2>/dev/null | openssl x509 -noout -checkend 1209600"
fi
echo "memory:"; free -m | sed 's/^/  /'
echo "disk:"; df -h / | sed 's/^/  /'
$ok && echo "HEALTHY" || { echo "UNHEALTHY"; exit 1; }
