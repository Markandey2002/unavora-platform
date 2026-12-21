# PRODUCTION_LAUNCH_CHECKLIST.md — what is ready, what was tested, what waits for approval (2026-12-21)

✔ done · ☐ to do · ⛔ blocked (needs an owner decision or AWS evidence)

## 1. Repository-side deliverables (this work, uncommitted until approved)

| | Item | Files |
|---|---|---|
| ✔ | Production Dockerfiles (multi-arch, non-root, standalone Next.js) | `apps/web/Dockerfile`, `services/api/Dockerfile`, `.dockerignore` × 2 |
| ✔ | Production Compose: postgres 17, clamav, api, web, nginx, certbot; private networks; limits; health checks; log rotation; restart policies; bind mounts | `infra/ec2/bundle/compose.yaml` |
| ✔ | nginx: TLS (Let's Encrypt), www → apex, HSTS, rate limits, blocked internal paths, `/media/` | `infra/ec2/nginx/*`, `infra/ec2/edge.Dockerfile` |
| ✔ | Deployment, rollback, backup, restore, health-check scripts; database init (non-superuser app role) | `infra/ec2/bundle/*.sh`, `postgres-init/` |
| ✔ | Instance bootstrap (Docker, Compose, swap, folders, backup timer, logrotate) | `infra/ec2/bootstrap.sh` |
| ✔ | Environment examples (no values) | `infra/ec2/env/*.example` |
| ✔ | CI: + Flyway rules, deployment-file checks, Docker builds, non-root, Trivy | `.github/workflows/ci.yml`, `infra/ci/*` |
| ✔ | CD: build/push (OIDC, SHA tags) → approval → SSM deploy → checks → record; manual rollback | `.github/workflows/deploy-production.yml` |
| ✔ | IAM (trust + permission policies), S3 lifecycle/bucket policy, ECR lifecycle, budget + alerts | `infra/aws/**/*.json` |
| ✔ | Documents | the 11 `docs/PRODUCTION_*`, `AWS_*`, `GITHUB_ACTIONS_SETUP`, `DNS_AND_HTTPS_SETUP`, `DATABASE_BACKUP_AND_RESTORE` files |

## 2. Validation evidence (local, 2026-12-21)

Full table: `UNAVORA_BASIC_PRODUCTION_LAUNCH_REPORT.md` §8. In short: images build; shellcheck, actionlint, compose
exposure rules and `nginx -t` pass; first deployment on an empty database healthy in 19 s (after fixing the
`GOOGLE_OAUTH_CLIENT_ID` start-up failure the rehearsal found); public pages 200, internal paths 404, redirects and
headers correct; contact form stores a lead and shows its reference (desktop + mobile); backup → restore test passed;
pre-deployment backup, manual rollback and automatic rollback of a broken release all work. Measured stack memory
≈ 410 MiB. Not testable locally: AWS (SSM, ECR, S3, IAM), Let's Encrypt, Cognito.

> Owner decision D-051 (2026-12-21): existing Sydney instance upgraded to **t3.small**, basic launch without ClamAV —
> see the launch report; rows below that mention Mumbai/t4g are superseded.

## 3. Blockers and owner decisions

| | Item | Needed for |
|---|---|---|
| ⛔ | Execute the approved upgrade of the existing instance to t3.small (≈ ₹2,810/month incl. GST) — `infra/aws/upgrade-existing-instance.sh` plan → `--execute` | everything in AWS |
| ⛔ | Remaining read-only audit sections (S3, security groups, IAM/OIDC, SES, other regions, Cost Explorer, budgets) — re-run `infra/aws/readonly-audit.sh` under a read-only role | confirming no other chargeable resources; actual bill |
| ⛔ | Staff identity provider: Cognito user pool + app client (director TOTP MFA) | API start-up in production (`STAFF_OIDC_*` required) |
| ⛔ | Unfinished merge of `main` into `website-completion` (PR #6) — finish, re-run the showcase spec, commit; then commit this work separately | merging to `main` (deploys only from `main`) |
| ☐ | GitHub: variables, `production` environment + reviewers, branch protection; delete wrong `AWS_DEPLOY_ROLE_ARN` | first deployment |
| ☐ | Content: real company data/listings entered by staff; approved founder/company texts (D-048 done); verified contacts (D-047) | launch |
| ☐ | Content-Security-Policy (recommended before launch; needs testing) | launch hardening |
| ☐ | Google sign-in for customers (optional; `CUSTOMER_GOOGLE_MODE=disabled` until an OAuth client is approved) | optional |
| ☐ | SES production access + DKIM records; WhatsApp templates — separate approvals; both **disabled** | later |

## 4. Public website readiness (Phase 10)

| | Item | State |
|---|---|---|
| ✔ | English and Hindi pages, hreflang, canonical from `SITE_URL`, Open Graph/Twitter images, sitemap (real records only), JSON-LD only for real records | implemented (`LAUNCH_READINESS_REPORT.md` §1) |
| ✔ | robots.txt `Disallow: /` unless `SITE_INDEXABLE=true`; `deploy.sh` refuses indexing outside production | rehearsal: robots disallows |
| ✔ | No demo/sample content public (startup guard + query filter); mock sign-in refused outside local/test | `deploy.sh` guard + application guards |
| ✔ | Responsive layouts (320–1920 px), founder page, new phone number | earlier work (D-046–D-049) |
| ☐ | Privacy policy and terms reviewed by the owner/legal | launch |
| ☐ | Company profile, founder text, contacts approved for production (`CONTENT_READINESS_CHECKLIST.md`) | launch |
| ☐ | Indexing switched on only after launch approval (**G7**) | launch |

## 5. Deployment approval checklist (tick before approving the first `production` job)

- [ ] G1 region/instance and G2 cost approved and recorded in `DECISION_LOG.md`
- [ ] Instance launched with encrypted root volume, IMDSv2 (hop limit 1), role `unavora-ec2-instance`, SG 80/443, Elastic IP
- [ ] Session Manager works; `bootstrap.sh` ran; `docker compose version` OK; `unavora-backup.timer` active
- [ ] SSM parameters complete (`infra/ec2/env/*.example`); `SES_ENABLED=false`, `WHATSAPP_ENABLED=false`, `SITE_INDEXABLE=false`, `ACME_ENABLED=false`
- [ ] Backup bucket private, encrypted, versioned, lifecycle + bucket policy applied
- [ ] Cognito user pool + app client; callback/logout URLs on the production domain
- [ ] GitHub variables + `production` environment reviewers + branch protection
- [ ] CI green on `main` for the release commit; images in ECR with the commit SHA
- [ ] Summary of migrations read (first release: all, on an empty database)
- [ ] After deploy: `healthcheck.sh` all OK; `backup.sh manual` + `restore.sh verify s3://…` passed **on the instance**
- [ ] Then: DNS cut-over approval (G6), HTTPS verified, `PUBLIC_CHECKS=true`; indexing approval (G7) separately
