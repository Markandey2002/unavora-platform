# PRODUCTION_DEPLOYMENT_ARCHITECTURE.md — UNAVORA on one EC2 instance (D-050)

Status: **implemented in the repository, not provisioned**. Region/instance choice pending owner approval
(`AWS_PRODUCTION_COST_OPTIMISATION.md` §4 recommends `t4g.medium`, `ap-south-1`).

> **D-051 (owner, 2026-12-21):** first release runs on the existing Sydney instance upgraded to **t3.small (2 GiB,
> x86)** without ClamAV (profile `scanner` off) and with smaller memory limits (API 640 MiB, web 384 MiB, PostgreSQL
> 384 MiB, nginx/certbot 64 MiB). The 4 GiB figures below apply when the scanner is enabled. Launch details:
> `UNAVORA_BASIC_PRODUCTION_LAUNCH_REPORT.md`.

## 1. Overview

```
 Internet ──► Hostinger DNS (A uainfrarealestate.com, www) ──► Elastic IP
                                                                │ 80/443 only (security group)
┌─────────────────────────── EC2 (Amazon Linux 2023, 4 GiB, encrypted gp3 30 GiB) ─────────────────────────┐
│  docker compose project "unavora"                                                                        │
│                                                                                                          │
│  nginx (edge image) ── TLS (Let's Encrypt), www→apex, HSTS, rate limits, /media/ static, blocks          │
│     │                   /actuator, /internal                                                             │
│     ▼  network "app"                                                                                     │
│  web (Next.js standalone, uid 10002) ──► api (Spring Boot, uid 10001) ──► clamav (clamd)                  │
│                                           │  network "db" (internal: no internet)                        │
│                                           ▼                                                              │
│                                        postgres 17 (role unavora_app, no published port)                 │
│  certbot (renewal loop)        notification worker = inside the API (outbox relay, off by default)       │
│                                                                                                          │
│  /srv/unavora: releases/ current→ config/ postgres/ data/ backups/ logs/ letsencrypt/ acme/ clamav/       │
│  systemd: unavora-backup.timer (02:00 IST) ── amazon-ssm-agent ◄── GitHub Actions (SSM Run Command)        │
└──────────────────────────────────────────────────────────────────────────────────────────────────────────┘
        │ instance role (least privilege)
        ├── ECR: pull unavora-api / unavora-web / unavora-edge
        ├── SSM Parameter Store: read /unavora/production/* (SecureString via the aws/ssm KMS key)
        ├── S3: put/get backups under postgres/ and media/ (no delete; bucket versioned, lifecycle-expired)
        └── SES: send from *@uainfrarealestate.com only (sending switched off by configuration until approved)
```

Not used (cost restrictions, D-050): RDS, ECS/Fargate, ALB, NAT gateway, second instance, Multi-AZ, interface VPC
endpoints, paid monitoring. Customer traffic never reaches the API directly; the API has no public route.

## 2. Containers

| Service | Image | Network / ports | Limit | Health check | Data |
|---|---|---|---|---|---|
| postgres | `postgres:17.7-alpine` | `db` only, **no published port** | 512 MiB | `pg_isready` | bind `/srv/unavora/postgres` |
| clamav | `clamav/clamav-debian:1.4` | `app` | 1280 MiB | `clamdcheck.sh` | bind `/srv/unavora/clamav` (signatures) |
| api | ECR `unavora-api:<sha>` | `db` + `app`; actuator `127.0.0.1:8081` | 768 MiB (heap 70 %) | readiness `"UP"` | bind `/srv/unavora/data` |
| web | ECR `unavora-web:<sha>-production` | `app`; `127.0.0.1:3000` | 512 MiB | `GET /robots.txt` | none |
| nginx | ECR `unavora-edge:<sha>` | `app`; **0.0.0.0:80, 0.0.0.0:443** | 96 MiB | `/__edge_health` (default server) | certificates (ro), public media (ro) |
| certbot | `certbot/certbot:v3.0.1` | `app` | 96 MiB | — | `/srv/unavora/letsencrypt`, `acme` |

All: `restart: unless-stopped`, json-file logs 10 MB × 5, non-root where the image allows it (api, web; postgres,
clamav and nginx drop privileges internally). Only **bind mounts** are used for data, so no compose command can remove
them; deployment scripts never run `down` or `-v`.

## 3. Directory layout on the instance

| Path | Owner / mode | Content | Deleted by scripts? |
|---|---|---|---|
| `/srv/unavora/releases/<sha>/` | root 755 | deployment bundle copied out of the edge image + generated `.env` (image refs, domain, limits; no secrets) | yes — only folders older than the 5 newest, never the live one |
| `/srv/unavora/current` | symlink | live release | re-pointed |
| `/srv/unavora/config/` | root **700**, files 600 | `api.env`, `web.env`, `db.env`, `deploy.env` written from SSM Parameter Store at each deployment | overwritten each deploy |
| `/srv/unavora/postgres/` | uid 70, 700 | PostgreSQL data | **never** |
| `/srv/unavora/data/private-uploads/` | uid 10001, 700 | private originals (owner photos/documents) | **never** |
| `/srv/unavora/data/public-media/` | uid 10001, 755 | approved public copies, served at `/media/` | **never** |
| `/srv/unavora/backups/` | root 700 | 5 most recent local dumps + `.sha256` | older dumps only |
| `/srv/unavora/logs/` | root | `deployments.jsonl` (metadata), `backup.log`, `failed-*.log` | logrotate (8 weeks) |
| `/srv/unavora/letsencrypt/`, `acme/` | root | certificates, ACME challenges | never |

## 4. Release and deployment flow

1. Pull request → `ci.yml`: secrets scan, API unit + Testcontainers integration tests, web typecheck/unit/build,
   npm audit, Flyway rules, deployment-file checks (shellcheck, compose exposure rules, `nginx -t`, actionlint),
   Docker builds, non-root check, Trivy vulnerability + Dockerfile scans. **No AWS access, no deployment.**
2. Merge to `main` → `ci.yml` again on the merge commit → on success `deploy-production.yml`:
   * `images` (role `unavora-github-build`, trusted for `refs/heads/main` only): builds `linux/arm64` images, pushes
     `unavora-api:<sha>`, `unavora-web:<sha>-production`, `unavora-edge:<sha>` (ECR tags immutable), verifies digests.
   * `deploy` (environment `production` → **waits for a required reviewer**; role `unavora-github-deploy-production`,
     trusted for `environment:production` only): shows the migrations in this release, checks the instance is SSM
     `Online`, checks the three images exist, sends one SSM Run Command.
3. On the instance (`deploy.sh`): verify tags → read SSM parameters → guard rails → pull → **pre-deployment backup if
   the API image changes** (dump, verify, upload; failure aborts before anything changes) → start postgres/clamav →
   start api/web/nginx/certbot (Flyway migrates inside the API) → readiness + `/en` + `/hi` + no failed Flyway rows →
   record metadata (`deployments.jsonl`, GitHub deployment) → prune old releases/images.
4. On failure: logs saved, **previous release's images restored**, database untouched, workflow fails red.

Expect **≈ 20–60 s of interruption** while the API container restarts; a single instance cannot do zero-downtime
deployment. Deploy outside business hours for releases with migrations.

## 5. Configuration and secrets

* SSM Parameter Store, standard tier (free), path `/unavora/production/{api,web,db,deploy}/<NAME>`; secrets as
  `SecureString` with the AWS-managed `aws/ssm` key (no KMS key charge). Lists in `infra/ec2/env/*.example`.
* Nothing secret in Git, in images, in GitHub variables or in workflow logs. GitHub holds only non-secret variables
  (role ARNs, region, registry, instance id, site URL).
* `deploy.sh` refuses: missing required variables; mock adapters; sample content; `SITE_INDEXABLE=true` outside
  production; `SES_ENABLED=true` / `WHATSAPP_ENABLED=true` without a recorded approval flag; mismatched shared secrets.

## 6. Local production rehearsal (2026-12-21)

The production bundle was run locally under Docker Desktop (amd64) with locally built images, synthetic configuration,
a self-signed certificate and the real `deploy.sh`, `backup.sh`, `restore.sh`, `healthcheck.sh` and `rollback.sh`.
Results are recorded in `PRODUCTION_LAUNCH_CHECKLIST.md` §2 (what passed, measured memory per container, what could
not be tested locally: SSM, ECR, S3, Let's Encrypt, Cognito, arm64).

## 7. Staging

D-050 removes the separate staging instance (cost). Staging is therefore:
1. **Local production rehearsal** (above) with synthetic data — every release candidate that changes deployment files.
2. **Optional** `staging.uainfrarealestate.com` later: a second compose project on another small instance, or on the
   production instance only if memory allows (it does not on 4 GiB with ClamAV). Requires approval and costs ≈ ₹1,700+/month.
   `deploy.sh` already accepts `staging` (separate SSM path `/unavora/staging/*`, web tag `-staging`, indexing
   refused); the workflow would get a `staging` job with its own OIDC role trusted only for `environment:staging`
   and **no** production permissions. Not built now because there is no staging target.
