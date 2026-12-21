# PRODUCTION_OPERATIONS.md — running UNAVORA in production

Access: AWS console → EC2 → instance → **Connect → Session Manager** (no SSH). Then `sudo -i`.
Scripts live in `/srv/unavora/current/`. Never run `docker compose down`, never add `-v`, never delete anything under
`/srv/unavora/postgres` or `/srv/unavora/data`.

## 1. Everyday commands (read-only)

```bash
/srv/unavora/current/healthcheck.sh            # containers, readiness, Flyway, ports, disk, last backup
/srv/unavora/current/healthcheck.sh --public   # also HTTPS, certificate validity, /actuator blocked
/srv/unavora/current/rollback.sh --list        # kept releases (* = live)
tail -n 20 /srv/unavora/logs/deployments.jsonl # deployments, backups, restore tests (metadata only)
docker stats --no-stream                       # memory per container
docker logs --tail 100 unavora-api-1           # also: unavora-web-1, unavora-nginx-1, unavora-postgres-1, unavora-certbot-1
systemctl list-timers unavora-backup.timer; tail -n 50 /srv/unavora/logs/backup.log
```
Compose with the live release: `cd /srv/unavora/current && docker compose --env-file .env ps` (or `logs`, `restart api`).

## 2. Restarting a component (short interruption)

```bash
cd /srv/unavora/current && docker compose --env-file .env restart web     # or api / nginx / clamav
```
`restart` keeps containers and data. To re-create the whole release, use the deploy workflow (same SHA) — not `down`.

## 3. Incidents

| Symptom | Check | Action |
|---|---|---|
| Site down, nginx up | `healthcheck.sh`; `docker logs unavora-web-1`, `unavora-api-1` | restart the failed container; if a deployment just happened, roll back (workflow, action `rollback`) |
| API not ready | API log: database, Flyway, OIDC issuer, missing variable | fix the SSM parameter, redeploy same SHA; failed Flyway → runbook §7 |
| Out of memory (container restarting, exit 137) | `docker stats`, `dmesg -T \| grep -i oom` | lower nothing blindly; if ClamAV reload spikes, raise swap or consider t4g.large (≈ +₹1,500/month, approval) |
| Disk > 80 % | `df -h`, `docker system df` | `docker image prune -af --filter until=336h`; old local dumps; never delete postgres/data |
| Certificate expiring | `healthcheck.sh --public`; `docker logs unavora-certbot-1` | DNS must point here; `docker restart unavora-certbot-1` |
| Backup failed (no backup in 26 h) | `backup.log` | fix (bucket permission, disk), run `backup.sh manual` |
| Uploaded photos stay "not scanned" | `docker logs unavora-clamav-1`, `clamdcheck.sh` | wait for signature download on first start; restart clamav |

## 4. Routine schedule

| When | Task |
|---|---|
| Daily (automatic) | 02:00 IST backup + media sync; certbot renewal check twice a day |
| Weekly | glance at `healthcheck.sh`, budget e-mails, disk use |
| Monthly | **restore test** from an S3 dump (`restore.sh verify s3://…`); `dnf upgrade --security -y` then `reboot` in a quiet hour (containers restart automatically); Cost Explorer review by service; review ECR scan findings |
| Quarterly | rotate `INTERNAL_SERVICE_TOKEN` and `OTP_HMAC_SECRET` (§5); review IAM roles and Cognito users; test rollback once |
| On staff change | remove the person from Cognito and from GitHub environment reviewers; rotate secrets they could see |

## 5. Rotating a secret

1. CloudShell: `aws ssm put-parameter --overwrite --type SecureString --name /unavora/production/<part>/<NAME> --value "$(gen)"`
   (for shared values update **both** copies: `INTERNAL_SERVICE_TOKEN` in api + web; `DB_PASSWORD` = `db/APP_DB_PASSWORD`).
2. Database password only: first `docker exec -it unavora-postgres-1 psql -U postgres -c "ALTER ROLE unavora_app PASSWORD '…'"`
   (type it, do not paste into tickets), then update the SSM parameters.
3. Redeploy the live SHA (workflow → Run → deploy → that SHA). Customer sessions survive; OTP secrets invalidate pending codes.

## 6. Cost watch

Expected ≈ ₹2,530/month (Option C). Budget alerts at 50/80/100 % and forecast; anomaly detection daily. Monthly:
Cost Explorer → group by service and usage type; anything other than EC2, EBS, VPC (IPv4), S3, ECR, SES is unexpected.
Budgets only **alert**; stopping spend is a manual decision.

## 7. Logs and privacy

Container logs rotate at 10 MB × 5. They can contain IP addresses and request paths (personal data under DPDP); do
not copy them off the instance except for an incident, and delete copies afterwards. No log shipping to CloudWatch
(cost) unless a need arises.
