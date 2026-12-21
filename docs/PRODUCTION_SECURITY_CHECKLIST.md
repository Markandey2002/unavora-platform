# PRODUCTION_SECURITY_CHECKLIST.md

✔ = implemented in the repository and checked locally/CI · ☐ = AWS/GitHub/owner step (needs approval) · ◐ = partly.

## 1. Network exposure

| | Item | Where |
|---|---|---|
| ✔ | Only nginx publishes ports, only 80/443; PostgreSQL publishes nothing; API 8080 unpublished; actuator 8081 and web 3000 bound to 127.0.0.1 | `compose.yaml`; enforced by `check-deploy-config.sh compose` (CI) |
| ✔ | Database on an `internal` Docker network (no internet route) | `compose.yaml` |
| ✔ | nginx refuses unknown host names / bare IP (444, TLS handshake rejected); `/actuator`, `/internal` → 404 | `https.conf` |
| ✔ | Rate limits: 20 req/s per IP (burst 60), sign-in/OAuth endpoints 30/min (burst 20), 40 connections per IP | `https.conf` (application limits remain) |
| ☐ | Security group: inbound **80, 443 only**. **Keep the existing SSH rule until Session Manager works**; after a successful SSM session + deployment, remove port 22 (or restrict it to the owner's IP) — approval needed | `AWS_IAM_SETUP.md` §7 |
| ☐ | No public SSH key login needed; break-glass via Session Manager | — |

## 2. Identity and access

| | Item |
|---|---|
| ✔ | GitHub → AWS via OIDC only; no access keys in GitHub; separate build and production-deploy roles; trust limited to this repository + `main` / `environment:production` (`infra/aws/iam/`) |
| ✔ | Production deploy requires a human reviewer (environment protection) |
| ☐ | Do not use the root user; enable MFA on root and on every human user; do not use `AccountFullAccessRole` for automation or day-to-day audits — use `unavora-readonly-audit` |
| ✔ | Instance role least privilege: pull 3 repositories, read `/unavora/production/*`, write/read backups without delete, SES send from the domain only |
| ☐ | IMDSv2 required (already true on the Sydney instance; set at launch on the new one), hop limit 1 |
| ☐ | CloudTrail: the default 90-day event history is free and on; a trail to S3 is optional (cost: S3 storage only) |

## 3. Instance

| | Item |
|---|---|
| ☐ | EBS encryption by default + encrypted root volume (the Sydney volume is **not** encrypted) |
| ✔ | Swap, Docker log rotation, `live-restore`, logrotate, nightly backup timer (`bootstrap.sh`) |
| ☐ | `dnf upgrade --security` monthly (or enable `dnf-automatic` for security updates) — `PRODUCTION_OPERATIONS.md` |
| ☐ | **Only if live SES is approved:** IMDS hop limit 2 and allow only the API container to reach the metadata service: `iptables -I DOCKER-USER -d 169.254.169.254 -j DROP` then `iptables -I DOCKER-USER -s <api container IP> -d 169.254.169.254 -j ACCEPT` (give `api` a fixed IP on the `app` network first), persisted with `iptables-services` |

## 4. Containers

| | Item |
|---|---|
| ✔ | API runs as uid 10001, web as uid 10002 (CI fails on root images); PostgreSQL/ClamAV/nginx drop privileges internally |
| ✔ | Memory limits on every container; restart `unless-stopped`; health checks |
| ✔ | No secrets in images (`.dockerignore` excludes `.env*`); secrets only in `/srv/unavora/config` (700/600) from SSM SecureString |
| ✔ | Trivy image scan (fails on fixable CRITICAL) and Dockerfile misconfiguration scan in CI; ECR basic scan-on-push (free) ☐ to enable |
| ◐ | Base images pinned by tag, not digest (Dependabot/digest pinning is a later improvement) |

## 5. Application

| | Item |
|---|---|
| ✔ | Production profile has no defaults for secrets/URLs (fails fast); Swagger/OpenAPI off outside local |
| ✔ | `deploy.sh` refuses mock adapters, sample content, indexing outside production, live SES/WhatsApp without the approval flag |
| ✔ | Security headers: nosniff, X-Frame-Options DENY, Referrer-Policy, Permissions-Policy (Next.js); HSTS (nginx; 1 day → 1 year) |
| ◐ | Content-Security-Policy: not yet set (nonce-based CSP planned in `SECURITY_ARCHITECTURE.md`) — recommended before launch, needs testing |
| ✔ | Uploads: magic-byte type checks, size limits (nginx 28 MB, API 27 MB), ClamAV scanning before approval, private originals never served by nginx |
| ✔ | Secure cookies (`__Host-` prefix) require HTTPS — the site refuses to work over plain HTTP by design |
| ✔ | Log redaction: application does not log tokens/OTPs/secrets (notification work); deployment scripts never print secret values; SSM output shows only counts |
| ☐ | Staff identity provider (Cognito user pool, director TOTP MFA, invitation-only) — not created yet |

## 6. Data

| | Item |
|---|---|
| ✔ | PostgreSQL application role is not a superuser; superuser password separate |
| ✔ | Nightly + pre-deployment dumps to private, encrypted, versioned S3 with lifecycle; instance cannot delete backups |
| ◐ | Restore procedure tested locally; **must be re-run on production from an S3 dump before go-live** |
| ✔ | No `docker compose down -v`, no volume deletion anywhere in scripts; data in bind mounts |
| ✔ | No demo/sample data: sample rows are excluded from public queries and the startup guard refuses sample content outside local/test |

## 7. Secrets handling rules

Never in Git, chat, tickets, screenshots or workflow logs. Generate in CloudShell, store in SSM SecureString, rotate on
staff changes (`PRODUCTION_OPERATIONS.md` §5). The repository is **public**: account ids, IPs and bucket names stay
out of committed files where practical (placeholders in `infra/aws/`).
