# PRODUCTION_DEPLOYMENT_RUNBOOK.md — from approval to a live site, releases and rollback

Each numbered gate needs the owner's explicit approval (recorded in `DECISION_LOG.md` with date). Nothing here has
been executed in AWS yet.

## 1. Order of work (go-live)

| # | Step | Approval | Doc |
|---|---|---|---|
| 1 | Infrastructure decision: region `ap-south-1`, `t4g.medium`, terminate Sydney after switch | **G1** | `AWS_PRODUCTION_COST_OPTIMISATION.md` §4 |
| 2 | Cost approval: ≈ ₹2,530/month incl. GST; budget US$40 with alerts | **G2** | same, §6 |
| 3 | IAM roles, OIDC provider, ECR repositories (Mumbai), S3 backup bucket, SSM parameters, EBS-encryption default | **G3** | `AWS_IAM_SETUP.md` §2–6 |
| 4 | Cognito user pool for staff sign-in (director TOTP MFA), app client with callback `/_bff/staff/callback` | **G3** | `SECURITY_ARCHITECTURE.md` |
| 5 | Launch instance, Elastic IP, security group 80/443, bootstrap | **G4** | `AWS_IAM_SETUP.md` §7 |
| 6 | GitHub variables, `production` environment with reviewers, branch protection | owner | `GITHUB_ACTIONS_SETUP.md` §4 |
| 7 | Merge the deployment work to `main` → CI green → images pushed | owner (PR) | — |
| 8 | First deployment (approve the `production` job) with `ACME_ENABLED=false`, `SITE_INDEXABLE=false`, notifications off | **G5** | §3 |
| 9 | Backup + **restore test from S3** on the instance | — | `DATABASE_BACKUP_AND_RESTORE.md` §4 |
| 10 | Staging-equivalent validation on the instance over a temporary `hosts` entry (§4) | — | `PRODUCTION_LAUNCH_CHECKLIST.md` |
| 11 | Company data entered in the CRM by staff (no demo data) | owner | — |
| 12 | DNS cut-over at Hostinger + HTTPS | **G6** | `DNS_AND_HTTPS_SETUP.md` §6 |
| 13 | Live verification; `PUBLIC_CHECKS=true` | — | §4 |
| 14 | Search indexing on (`SITE_INDEXABLE=true`, redeploy) | **G7** | — |
| 15 | Remove public SSH rule (after SSM proven); terminate Sydney instance | **G8** | `PRODUCTION_SECURITY_CHECKLIST.md` |
| later | SES production sending; WhatsApp | separate approvals | `COMMUNICATION_IMPLEMENTATION_REPORT.md` |

## 2. Pre-flight for every release

* PR merged with green CI; migrations in the PR reviewed (additive, backward-compatible).
* No live sending flag changed unless approved.
* For releases with migrations: deploy in a quiet hour (≈ 20–60 s interruption, longer for big migrations).

## 3. Deploying

1. Merge → `ci` (main) green → `deploy-production` builds and pushes images.
2. Open the run → `Production (manual approval)` → **Review deployments** → read the summary: commit, image digests,
   migrations in this release → **Approve** (or Reject).
3. The job: SSM `Online` check → images exist → `deploy.sh` on the instance:
   pull → pre-deployment backup (if the API image changes) → start → readiness/`/en`/`/hi`/Flyway check → record.
4. Green = live. Red = the instance already restored the previous release (log printed in the job; full log in
   `/srv/unavora/logs/failed-<sha>-<time>.log`).

## 4. Verifying (after each release; first release in full)

On the instance: `/srv/unavora/current/healthcheck.sh` (all OK). Before DNS points here, from your own PC add a
temporary hosts entry `<Elastic IP> uainfrarealestate.com www.uainfrarealestate.com` (only while
`ACME_ENABLED=true` has produced a certificate — otherwise test through Session Manager port forwarding to
127.0.0.1:3000) and check: `/en`, `/hi`, a property page, enquiry form (creates a CRM lead), staff sign-in (Cognito +
director MFA), CRM pages, media upload → scan → approval, robots.txt (`Disallow: /` while indexing is off), sitemap,
`/actuator/health` = 404. Remove the hosts entry afterwards.

## 5. Rolling back (application images only)

* GitHub: Actions → deploy-production → Run workflow (branch `main`) → action **rollback**, sha empty (previous) or a
  kept release → approve.
* Or on the instance: `/srv/unavora/current/rollback.sh` (previous) / `rollback.sh <sha>` / `rollback.sh --list`.

The database is **not** rolled back. This is safe when the newer release's migrations are additive (CI rule).

## 6. Deployment metadata

GitHub: Environments → production (commit, time, approver, run). Instance: `/srv/unavora/logs/deployments.jsonl`
(event, status, sha, images, schema before/after, backup file, seconds, previous release). Both are kept; neither
contains secrets.

## 7. A migration failed or broke the release

1. The workflow is red; `deploy.sh` restored the previous images. Check `failed-*.log` and
   `SELECT * FROM flyway_schema_history WHERE NOT success` (psql as `postgres` inside the container).
2. **Do not** delete Flyway rows or edit applied migrations in production by hand without a reviewed plan.
3. Options (owner decides): (a) fix forward — new migration in a PR, deploy; (b) if the failed migration left partial
   changes that block the old release: restore the `predeploy` dump (`DATABASE_BACKUP_AND_RESTORE.md` §5) — data written
   since that dump is lost, so check the time window first.
4. Destructive migrations (drops, type changes) are never applied without a `-- reviewed-destructive:` marker and a
   manual backup + restore-test right before the release.

## 8. Emergency stop

Stop public traffic but keep data: `cd /srv/unavora/current && docker compose --env-file .env stop nginx` (site
unreachable, database and API keep running). Start again with `start nginx`. Stopping the EC2 instance itself changes
nothing in data but needs approval (and with an Elastic IP the address stays).
