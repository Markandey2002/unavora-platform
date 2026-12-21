# UNAVORA_BASIC_PRODUCTION_LAUNCH_REPORT.md — basic website on the existing EC2 (2026-12-21)

Owner decision (D-051): launch the basic public website on the **existing** instance `i-0b3e98fe5ca6ab363`
(ap-southeast-2, Sydney), upgraded within 2–4 GiB. No second instance, no region move, no RDS/ALB/NAT/ECS.

**Status: everything that can be prepared and tested without AWS access is done and tested locally. No AWS change,
DNS change or deployment has been executed** — this PC has no AWS credentials, and each AWS step below needs the
owner to run it (CloudShell) after approving the exact plan.

## 1. Selected instance: **t3.small (2 vCPU, 2 GiB)**

| | t3.small (selected) | t3.medium |
|---|---|---|
| RAM | 2 GiB | 4 GiB |
| On-demand, Sydney | US$0.0264/h = US$19.27/month | US$0.0528/h = US$38.54/month |
| Fits the basic launch | **yes**, with ≈ 1 GiB headroom + 2 GiB swap | yes, large headroom |
| Fits malware scanning (ClamAV ≈ 1.2 GiB) | no | yes |

**Measured memory** (local production rehearsal with the real images and scripts, after repeated page loads):

| Container | Used | Limit (compose default) |
|---|---|---|
| Spring Boot API (incl. notification worker, off) | 276 MiB | 640 MiB (heap ≤ 448 MiB) |
| Next.js | 72 MiB | 384 MiB (V8 heap 256 MiB) |
| PostgreSQL 17 | 39 MiB | 384 MiB |
| nginx | 19 MiB | 64 MiB |
| certbot | < 1 MiB | 64 MiB |
| **Stack** | **≈ 410 MiB** | 1.54 GiB caps |
| Amazon Linux 2023 + Docker + SSM agent (estimate) | ≈ 350–450 MiB | — |
| **Expected total** | **≈ 0.8–1.0 GiB of 2 GiB** (API grows towards its cap with traffic: plan ≈ 1.3 GiB) | + 2 GiB swap file |

Not run in the basic launch: ClamAV, Keycloak, LocalStack, MinIO, Mailpit. Upgrade to t3.medium (same stop/start
procedure, ≈ 2 min downtime) when malware scanning of uploads is wanted.

**CPU credits.** t3.small: baseline 20 % per vCPU, earns 24 credits/hour, maximum balance 576. The measured stack is
idle at < 1 % CPU; a JVM start uses ≈ 2 credits. T3 instances default to **unlimited** mode: if average use stayed above
baseline, surplus is billed at US$0.05 per vCPU-hour (e.g. a full day of both vCPUs flat-out ≈ US$2.40). Keep
unlimited (no throttling of the website) and add a free CloudWatch alarm on `CPUSurplusCreditsCharged > 0`. The current
mode is read by the upgrade script's plan.

**Disk: 30 GiB gp3, encrypted (owner's figure).** Measured: release images ≈ 1.0 GiB compressed per full set (API 544 MB, web 354 MB,
edge 74 MB, postgres 399 MB, certbot 198 MB uncompressed; later releases share base layers), OS ≈ 2.5 GiB, swap 2 GiB,
database < 50 MB today, logs capped, 5 local dumps. Expected ≈ 8–10 GiB → 30 GiB leaves ample room for photos and
releases. gp3 can be grown later **online** in minutes but never shrunk (20 GiB would also fit, ≈ ₹100/month less —
set `NEW_SIZE_GIB=20` if preferred).

## 2. Monthly cost (Sydney list prices 2026-12-19, ₹90/US$, 18 % GST — verify against the invoice)

| Line | US$ |
|---|---|
| t3.small | 19.27 |
| EBS gp3 30 GiB | 2.88 |
| Public IPv4 / Elastic IP (replaces today's identical charge) | 3.65 |
| Snapshots: pre-upgrade + encrypted copy (≈ 3 GiB used blocks each) | 0.33 |
| S3 backups (≈ 3 GB) + ECR images (≈ 2.5 GB) | 0.35 |
| SES / WhatsApp | 0 (disabled) |
| CloudWatch (basic metrics, ≤ 10 alarms) / data transfer (< 100 GB) | 0 |
| **Total** | **26.48 ≈ ₹2,383 + GST ₹429 = ≈ ₹2,810/month** |
| While the original 8 GiB volume is kept detached (until the owner deletes it) | + US$0.77 ≈ ₹82 |
| Today (idle t3.micro + 8 GiB + IPv4) | ≈ ₹1,490/month |

t3.medium instead: ≈ ₹4,860/month. Budget US$35/month with alerts at 50/80/100 % and forecast (alerts only).

## 3. Upgrade of the existing instance (prepared, NOT executed)

Script: `infra/aws/upgrade-existing-instance.sh` — **plan only by default** (prints the current state and every
change); `--execute` performs it; `--rollback` reverses it. Run in CloudShell, region ap-southeast-2.

| Step | Detail |
|---|---|
| Pre-checks | region, state, type, architecture x86_64 (t3 compatible), root volume id/size/**encryption (currently unencrypted)**, CPU-credit mode, instance profile, current public IP |
| Backup | EBS snapshot of the 8 GiB root volume, waited until `completed` (the instance holds no application data; owner confirmed nothing installed) |
| Encryption | an unencrypted volume cannot be encrypted in place → encrypted **copy** of the snapshot → new **30 GiB gp3 encrypted** volume in the same AZ |
| Stop/start window | stop → type `t3.micro → t3.small` → detach old root (**kept**, tagged `original-root`) → attach new root → start → wait for both status checks. cloud-init grows the XFS root filesystem automatically |
| Downtime | **≈ 5–10 minutes**; nothing is served today, so no visitor impact |
| Public IP | the dynamic address **3.106.204.148 is released at stop**; the script allocates an **Elastic IP** and associates it (no extra charge vs today while attached; an unattached Elastic IP is still charged) |
| Role | associates instance profile `unavora-ec2-instance` (must be created first, `AWS_IAM_SETUP.md` §3) → enables Session Manager / SSM deployments. Can also be done later without a restart |
| Instance id | unchanged |
| Rollback | `--rollback`: stop → reattach the original volume as root → type back to t3.micro → start. The new volume and snapshots are kept. Nothing is deleted by either direction |

After the upgrade: Session Manager → `df -h /` (30 GiB), `free -m` (≈ 1.9 GiB) → `bootstrap.sh`.
**SSH rule:** stays until a Session Manager session and one deployment have worked; then remove port 22 (approval).

## 4. Application stack and deployment status

| Component | Status |
|---|---|
| Compose (`infra/ec2/bundle/compose.yaml`) | nginx + certbot, Next.js, Spring Boot, PostgreSQL 17 on a private `internal` network; memory limits for 2 GiB; health checks; restart policies; log rotation (10 MB × 5); bind-mounted data under `/srv/unavora`. ClamAV available as profile `scanner` (off) |
| Images | built by GitHub Actions (`deploy-production.yml`), `linux/amd64`, pushed to the **existing** ECR repositories `unavora-api`, `unavora-web`, `unavora-edge` (immutable tags = commit SHA). Never built on the instance |
| Deployment | `deploy.sh` via SSM Run Command, after manual approval on the GitHub `production` environment; pre-deployment database backup; automatic image rollback on failure; 5 releases kept |
| Actual deployment to EC2 | **not done** — needs the instance upgrade, IAM roles, SSM parameters, Cognito, GitHub settings (§9) |

**Deferred in the basic launch (stated on purpose):**
* **Malware scanning (ClamAV)** → photos uploaded by owners/staff stay "not scanned" and cannot be approved for the
  public site. Pages without approved photos show the labelled illustrations already built in. Enable with t3.medium.
* **E-mail/WhatsApp sending** (SES, Meta) — disabled until separately approved. Enquiries are still stored in the CRM.
* **Customer Google sign-in** — disabled (`CUSTOMER_GOOGLE_MODE=disabled`); "My account" shows sign-in unavailable.

**Forms do not fail silently:** tested in a real browser against the production stack — the contact form stores the
enquiry and shows "Thank you. Your reference is LEAD-000003. Our team will contact you soon." The phone number
+91 91941 19150 is shown beside every form as the alternative. **Prerequisite for that promise:** staff must be able to
read the CRM, i.e. the **Cognito user pool for staff sign-in must exist before DNS goes live** (free at this size; the API
also refuses to start without the `STAFF_OIDC_*` settings).

## 5. Nginx and HTTPS

`infra/ec2/nginx/*` in the edge image: HTTP → HTTPS 301; `www` → apex 301; Let's Encrypt certificate for apex + www
(HTTP-01, automatic renewal check twice daily, nginx reloads itself); TLS 1.2/1.3; HSTS starting at 1 day; rate limits
(20 req/s per IP, sign-in 30/min); `/actuator`, `/internal` blocked; unknown hosts/bare IP get no answer; approved media
served from disk with long cache headers. Certificate requests stay off (`ACME_ENABLED=false`) until DNS points here.

## 6. DNS records to add later (Hostinger, after approval — nothing changed now)

| Name | Type | Value | Note |
|---|---|---|---|
| `@` | A | `<Elastic IP from step 3>` | replaces `2.57.91.91`; TTL 300 at first |
| `www` | CNAME | `uainfrarealestate.com.` | already aliases the apex today |
| `@` | CAA (optional) | `0 issue "letsencrypt.org"` | |

**Unchanged:** NS (`dns-parking.com`), MX (`mx1/mx2.hostinger.com`), SPF, Hostinger DKIM, DMARC.
`anantinfrarealty.com` (A `103.53.40.62`) is not touched. Full procedure and rollback: `DNS_AND_HTTPS_SETUP.md` §6.

## 7. Backups

Nightly 02:00 IST `pg_dump` → verify → SHA-256 → private, encrypted, versioned S3 bucket (14 daily / 8 weekly / 6
monthly); before every deployment that changes the API; media synced nightly. Instance role cannot delete backups.
**Status:** scripts tested locally (below); the S3 bucket does not exist yet; **the restore test must be repeated on the
instance with a dump downloaded from S3 before go-live.**

## 8. Test results (local, 2026-12-21)

| Test | Result |
|---|---|
| Images build (API 5.4 min, web 2.7 min, edge 9 s), non-root users | ✔ |
| shellcheck (14 scripts), actionlint (2 workflows), JSON validity (12 policy files) | ✔ |
| Compose exposure rules (only nginx on 80/443; PostgreSQL unpublished; internal DB network; limits; log rotation; bind mounts) | ✔ |
| `nginx -t`: HTTP-only, HTTPS + www, HTTPS apex-only | ✔ |
| Flyway checker: passes on this branch; catches duplicate versions and bad names | ✔ |
| First deployment on an empty database: Flyway V1–V22 applied, healthy in 19 s | ✔ (after fix below) |
| **Found and fixed:** production API refused to start without `GOOGLE_OAUTH_CLIENT_ID` (SSM cannot store empty values) → `deploy.sh` now supplies an empty value | ✔ |
| Failure path with no previous release: detected, logs saved, recorded, exit 1 | ✔ |
| `healthcheck.sh`: readiness, liveness, `/en`, `/hi`, PostgreSQL, Flyway, ports 5432/8080 not published, disk | ✔ (backup check failed until the first backup — correct) |
| Public pages through nginx/TLS: `/en`, `/hi`, about, founder (en/hi), contact, properties, projects, robots, sitemap, staff login = 200; `/actuator`, `/internal`, `/api/v1/…`, unknown page = 404 | ✔ |
| HTTP → HTTPS, www → apex (301); bare IP refused; security headers + HSTS; robots `Disallow: /` (indexing off) | ✔ |
| No demo/sample properties, no testimonials on a fresh production database; verified phone shown; founder page renders | ✔ |
| Contact form in Chromium, desktop 1366 px and mobile 390 px: lead stored, reference shown, no horizontal overflow, no console errors | ✔ |
| Manual backup → verify; **restore test** into a scratch database: 86 tables, V22, row counts equal | ✔ |
| Second release: pre-deployment backup taken automatically, release live | ✔ |
| Manual rollback to the previous release | ✔ healthy |
| Broken release (web container cannot start): automatic rollback to the previous release, database untouched | ✔ |
| Not testable locally | AWS (SSM, ECR push, S3 upload, IAM), Let's Encrypt issuance, Cognito sign-in, upgrade script `--execute`, GitHub-hosted runs |

## 9a. One-shot AWS setup (CloudShell): `infra/aws/production-setup.sh`

Plan by default; `--execute` after typing the instance id. Creates only what is missing, never overwrites an existing
SSM parameter, deletes nothing, prints no secret: security-group 80/443 · instance role + attach · GitHub OIDC provider
and build/deploy roles · ECR scan-on-push + lifecycle · S3 backup bucket · Cognito staff pool (invitation only, TOTP
required) · all `/unavora/production/*` parameters (passwords/tokens generated in CloudShell) · Session Manager check ·
`bootstrap.sh` via Run Command. Then: merge PR #6 → CI → deploy-production → approve.

**Known staff sign-in gap (not blocking the public site):** the API accepts a director only when the ID token's `amr`
claim lists a second factor. Cognito user-pool ID tokens carry no `amr`, so a director cannot open the CRM through
Cognito until the API trusts the pool's enforced MFA (small code change, follow-up). Enquiries are still stored.

## 9. What the owner needs to approve / do, in order

1. Re-run the read-only audit under a read-only role for the missing sections (S3, security group rules, IAM, SES,
   Cost Explorer) — the earlier output stopped at section 9.
2. IAM: instance role/profile via `infra/aws/setup-instance-role.sh` (plan → `--execute`; `AWS_IAM_SETUP.md` §3a);
   OIDC provider, `unavora-github-build`, `unavora-github-deploy-production` (§2–3). Region **ap-southeast-2**. Free.
3. ECR lifecycle policy + scan-on-push on the existing repositories; S3 backup bucket (`AWS_IAM_SETUP.md` §4, §6). ≈ US$0.35/month.
4. **Instance upgrade**: run `upgrade-existing-instance.sh` (plan), approve the printed plan, run `--execute`.
5. Session Manager → `bootstrap.sh`. SSM parameters from `infra/ec2/env/*.example` (`MALWARE_SCANNER` unset/none, no `COMPOSE_PROFILES`).
6. Cognito user pool + app client for staff sign-in (director MFA). Free tier.
7. GitHub: variables (`AWS_REGION=ap-southeast-2`, `ECR_REGISTRY`, `AWS_BUILD_ROLE_ARN`, `PRODUCTION_SITE_URL`,
   `TARGET_PLATFORM=linux/amd64`; delete `AWS_DEPLOY_ROLE_ARN`), environment `production` with reviewers, branch protection.
8. Finish the PR #6 merge, commit and merge this work to `main` → CI → images → approve the deployment.
9. On the instance: `healthcheck.sh`, `backup.sh manual`, `restore.sh verify s3://…`.
10. DNS cut-over (§6) → `ACME_ENABLED=true` → HTTPS check → `PUBLIC_CHECKS=true`. Indexing (`SITE_INDEXABLE=true`) only after launch approval.
11. Budget + anomaly alerts; remove SSH rule after SSM is proven; delete the detached original volume after a stable month (owner).

## 10. Rollback instructions

| What | How |
|---|---|
| Instance upgrade | `upgrade-existing-instance.sh --rollback` (original volume + t3.micro); snapshots kept |
| A release | GitHub → deploy-production → Run workflow → `rollback` (previous or a SHA), or `/srv/unavora/current/rollback.sh` |
| Automatic | a failed health check restores the previous release's images by itself |
| Database | never automatic; `restore.sh production <dump> --confirm-replace-production-database` keeps the replaced database |
| DNS | set the apex A record back to `2.57.91.91` (export the zone before changing) |

## 11. Future upgrade roadmap

1. t3.medium + ClamAV profile → photo uploads can be approved (≈ +₹2,050/month).
2. SES domain verification + production access → enquiry notifications by e-mail (approval).
3. WhatsApp Cloud API templates (approval).
4. Content-Security-Policy, Dependabot/digest-pinned base images.
5. Savings Plan after 1–2 stable months (≈ 25–35 % off the instance line, financial commitment).
6. Staging subdomain on a separate small instance if release frequency grows (≈ ₹1,700+/month).
7. CDN for media if traffic grows beyond the free 100 GB/month transfer.
