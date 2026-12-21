# DATABASE_BACKUP_AND_RESTORE.md — PostgreSQL 17 on the instance, backups in private S3

## 1. What is backed up, where, how long

| What | How | Where | Retention |
|---|---|---|---|
| Database `unavora` | `pg_dump --format=custom` (compressed) → verified with `pg_restore --list` (must contain the Flyway history data) → SHA-256 → upload with SSE-S3, size read back | `s3://<bucket>/postgres/daily/YYYY/MM/` nightly 02:00 IST | **14 days** |
| same dump on Sundays | copied | `postgres/weekly/` | **8 weeks** (56 days) |
| same dump on the 1st | copied | `postgres/monthly/` (→ Glacier Instant Retrieval after 30 days) | **6 months** (186 days) |
| before every deployment that changes the API image | `backup.sh predeploy` from `deploy.sh`; **deployment stops if it fails** | `postgres/predeploy/` | 30 days |
| on demand | `backup.sh manual` | `postgres/manual/` | 90 days |
| media (private originals + approved public copies) | `aws s3 sync` nightly, no deletions | `media/` (versioned; old versions 90 days) | current + 90 days of history |
| local copies | last 5 dumps | `/srv/unavora/backups` (mode 700) | 5 files |

Bucket: private (public access blocked), SSE-S3 encryption, versioning, TLS-only bucket policy, lifecycle rules
(`infra/aws/s3/backup-lifecycle.json`). The instance role can write and read but **cannot delete** objects or change
lifecycle/versioning — a compromised server cannot erase the backup history. Cost ≈ US$0.10/month.

Not covered by these dumps: certificates (re-issued automatically), configuration (lives in SSM Parameter Store),
container images (ECR). The optional weekly EBS snapshot covers the whole server for fast rebuilds.

## 2. Scripts (in every release, `/srv/unavora/current/`)

| Command | Purpose |
|---|---|
| `backup.sh daily\|predeploy\|manual` | dump, verify, checksum, upload (exit ≠ 0 on any failure) |
| `restore.sh verify <file\|s3://…>` | **restore test** into a scratch database, Flyway check, row counts vs live, scratch database dropped |
| `restore.sh production <file\|s3://…> --confirm-replace-production-database` | disaster recovery (§5) |
| `systemctl list-timers unavora-backup.timer` / `journalctl -u unavora-backup` / `/srv/unavora/logs/backup.log` | schedule and results |

## 3. Before every production migration (automatic in `deploy.sh`)

1. A database exists and the API image changes → `backup.sh predeploy` (dump + verify + upload). Failure = no deployment.
2. The new API starts; Flyway applies the reviewed migrations (listed in the workflow summary the approver sees).
3. `deploy.sh` checks `flyway_schema_history` has **no failed rows** and records schema version before/after.
4. Readiness, `/en`, `/hi` must answer; otherwise the previous images are restored (the database is not rolled back).

Migration rules (CI-enforced): never edit an applied migration; new versions only increase; destructive statements need
an explicit reviewed marker; schema changes are **additive / backward-compatible** so the previous release keeps working
against the new schema (that is what makes image rollback safe).

## 4. Restore test (must pass before go-live, then monthly)

```bash
sudo /srv/unavora/current/restore.sh verify "$(ls -1t /srv/unavora/backups/*.dump | head -1)"
sudo /srv/unavora/current/restore.sh verify s3://<bucket>/postgres/daily/2026/12/unavora-…-daily.dump
```
Passes when: checksum matches, `pg_restore` completes with `--exit-on-error`, no failed Flyway entries, table list and
row counts are printed (compare with the live column). Record the result in `deployments.jsonl` (automatic) and in the
monthly operations log. **Backups are not considered working until this test has passed on the production instance
with a dump downloaded from S3.**

Local evidence (2026-12-21 rehearsal): see `PRODUCTION_LAUNCH_CHECKLIST.md` §2 — a dump of the rehearsal database was
restored and verified with this script. That proves the scripts, not the production bucket.

## 5. Disaster recovery (owner approval required)

| Situation | Action |
|---|---|
| Bad data change by a user/bug | restore the latest good dump into a scratch database (`verify` mode keeps nothing — instead run `pg_restore` into a new database by hand) and copy the affected rows back; no full restore |
| Failed migration left the schema half-changed | do not roll images back blindly; read `failed-*.log`; fix forward with a new migration, or restore the `predeploy` dump (next row) |
| Database lost/corrupt | `restore.sh production <predeploy or latest daily> --confirm-replace-production-database`: stops api+web, **renames** the current database to `unavora_before_restore_<time>` (kept), restores, starts, waits for health. Undo = rename back |
| Instance lost | new instance (`AWS_IAM_SETUP.md` §7) → bootstrap → deploy the last good SHA (empty database is created) → stop api/web → `restore.sh production s3://…` → `aws s3 sync s3://<bucket>/media /srv/unavora/data` (fix ownership `chown -R 10001:10001`) → health checks → move the Elastic IP |

Recovery point: ≤ 24 h (nightly) or the last deployment. Recovery time: ≈ 30–60 min for an instance rebuild.

## 6. Database credentials

`postgres` superuser (maintenance only) and `unavora_app` (application, owner of database `unavora`, **not** a
superuser) are created once from `/unavora/production/db/*` when the data folder is empty. Changing a password later:
`ALTER ROLE … PASSWORD` inside the container, then update both SSM parameters (`db/APP_DB_PASSWORD` and
`api/DB_PASSWORD`) and redeploy — `PRODUCTION_OPERATIONS.md` §5.
