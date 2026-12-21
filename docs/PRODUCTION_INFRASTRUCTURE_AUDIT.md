# PRODUCTION_INFRASTRUCTURE_AUDIT.md — Phase 0: AWS account, repository and DNS (2026-12-21)

Read-only. Nothing in AWS, GitHub settings or DNS was created or changed for this report.
Sources: the read-only audit output `unavora-aws-audit.txt` (run by the owner in AWS CloudShell, 2026-12-21 08:32 UTC,
script `infra/aws/readonly-audit.sh`), the owner's own observations on the instance, public DNS lookups (resolver
1.1.1.1, 2026-12-21), the repository and its GitHub settings.

> **Status of the AWS audit:** the output file stops inside section 9 (public IPv4 scan of all regions). Sections 9
> (other regions), 10 (S3), 11 (security groups), IAM, SES and 12 (Cost Explorer, budgets, free tier) are **not in the
> file yet** — the audit may still be running or was cut off. Those items are marked **PENDING** below; nothing was
> re-run from here (no AWS access on this PC, and the brief says not to repeat or interrupt a running audit).

## 1. Account and identity

| Item | Finding | Assessment |
|---|---|---|
| Account | `133556562946` (kept out of the public repository's files; placeholders `ACCOUNT_ID` are used) | — |
| Identity used for the audit | assumed role **`AccountFullAccessRole`** (an SSO/Identity Center session) | **Too broad for audits or deployments.** Use a dedicated read-only role (`infra/aws/readonly-audit-policy.json`, or AWS managed `ReadOnlyAccess` + `AWSBillingReadOnlyAccess`) for future audits, and the least-privilege roles in `AWS_IAM_SETUP.md` for CI/CD. Never root, never this role in GitHub |
| Region in use | `ap-southeast-2` (Sydney) — the only region with an instance | Project documents, SES configuration (`SES_REGION` default `ap-south-1`) and the customer base point to **Mumbai**; see §8 |

## 2. EC2 instance `i-0b3e98fe5ca6ab363`

| Item | Finding | Assessment |
|---|---|---|
| Name tag | `unnavora-application` | Dedicated to UNAVORA |
| State, launched | running since 2026-11-21 14:53 UTC (one month) | **Already costs money every hour** (§7) |
| Type | **t3.micro**: 2 vCPU (burstable), **1 GiB RAM**, x86_64 | **Too small** for the stack (needs ≈ 2.4–3 GiB with malware scanning; §5). Not deployable as is |
| AZ / network | ap-southeast-2b, default VPC `vpc-02fd69c9ada37d40c`, subnet `subnet-08ba5380d981c6e71`, private IP 172.31.45.117 | Default VPC, public subnet: fine for one instance, no NAT needed |
| Public IPv4 | `3.106.204.148`, auto-assigned (no Elastic IP in Sydney) | Charged US$0.005/h. **Changes on stop/start** — unsuitable as a DNS target without an Elastic IP |
| AMI | `ami-09a2f74ce8538e414` (description not readable: AuthFailure on DescribeImageAttribute — a public/marketplace image the role cannot describe). Owner reports Amazon Linux 2023 | OK |
| IMDS | **IMDSv2 required** | ✔ already hardened |
| IAM instance profile | **none** | No SSM management, no ECR pull, no S3 backup possible yet |
| Security group | `sg-0a04118c48866a058` — rules **PENDING** (audit §11 missing). Owner reports SSH is open | SSH must stay until SSM is proven; then restrict/remove (`PRODUCTION_SECURITY_CHECKLIST.md`) |
| SSM | `describe-instance-information` returned **nothing** → **not a managed instance** (agent present but no instance profile/role) | Deployments through SSM impossible until a role is attached |
| Software (owner) | Docker not installed, PostgreSQL not installed, no application containers | **Nothing to preserve on the instance** |
| CPU, last 14 days | average **0.2 %**, max **2.1 %**; CPU credit balance constant at the t3.micro maximum **288** | Idle. Credits are irrelevant for capacity planning of the real stack |
| Memory metrics | none (`CWAgent` namespace empty) | Needs the CloudWatch agent later (§ cost) |
| Other instances in Sydney | none | No duplicates |

## 3. Storage

| Item | Finding | Assessment |
|---|---|---|
| EBS | one volume `vol-035af75388dcf412b`, **8 GiB gp3**, 3000 IOPS, **not encrypted**, attached to the instance | **8 GiB is too small** (images ≈ 2–3 GiB, database, media, backups, logs → 30 GiB). **An unencrypted volume cannot be encrypted in place** (snapshot → encrypted copy → new volume → swap root, with downtime) |
| Snapshots | none owned | No backups exist |
| DLM lifecycle policies | none | — |
| S3 | **PENDING** (audit §10) | — |

## 4. Other services

| Item | Finding |
|---|---|
| RDS (all regions) | **none** (section completed with no findings) |
| ECR (Sydney) | `unavora-api`, `unavora-web`, `unavora-edge` — created 2026-11-21, **tags IMMUTABLE ✔**, scan-on-push **off**, **0 images** each. No lifecycle policy recorded |
| Elastic IPs | none in Sydney; other regions **PENDING** |
| NAT gateways / load balancers / interface VPC endpoints | **PENDING** (same loop as the Elastic IP scan) |
| IAM OIDC provider for GitHub, UNAVORA roles | **PENDING**. GitHub repository variable `AWS_DEPLOY_ROLE_ARN` holds `arn:aws:ec2:ap-southeast-2:…:instance/i-0b3e98fe5ca6ab363` — an **instance ARN, not a role** → a deploy would fail at `configure-aws-credentials` |
| SES (Sydney and Mumbai) | **PENDING** |
| Cost Explorer, budgets, free tier | **PENDING** — no actual billing figures yet (§7 uses list prices) |

## 5. Capacity needed by the application

Measured/estimated from the local stack (Spring Boot 4 on Java 21, Next.js 16 standalone, PostgreSQL 17, ClamAV):

| Component | Typical RSS | Container limit (compose) |
|---|---|---|
| OS, Docker, SSM agent | ≈ 350 MiB | — |
| PostgreSQL 17 (shared_buffers 128 MB) | 150–250 MiB | 512 MiB |
| Spring Boot API | 450–600 MiB | 768 MiB |
| Next.js server | 150–300 MiB | 512 MiB |
| ClamAV (clamd + signatures) | 1.0–1.2 GiB (more during signature reload) | 1280 MiB |
| nginx, certbot | < 50 MiB | 96 MiB each |
| **Total** | **≈ 2.3–2.8 GiB** + 2 GiB swap as safety net | ≈ 3.3 GiB caps |

Without ClamAV ≈ 1.3–1.6 GiB, but then **uploaded photos can never be approved** (D-038: `MALWARE_SCANNER=none` keeps
uploads `not_scanned`). The application therefore needs **4 GiB**. 1 GiB (t3.micro) cannot run it; 2 GiB only without
scanning. Measured container figures from the local production rehearsal are in `PRODUCTION_DEPLOYMENT_ARCHITECTURE.md` §6.
Disk: 30 GiB gp3 (OS ≈ 3, images ≈ 3–4 with 5 kept releases, database < 1 initially, media, 5 local dumps, logs).

## 6. Repository, CI/CD and GitHub

| Area | Finding |
|---|---|
| Branch state | `website-completion` has an **unfinished merge of `main`** (PR #6): `.github/workflows/ci.yml` staged from main, `apps/web/e2e/showcase-cms.spec.ts` resolved in the working tree but not added/committed. The CI/CD files of this work are **not** staged and must go into a separate commit after the merge |
| Existing pipeline | unmerged branch `feat/ec2-deployment` (134e9a7, 2026-11-21, "not yet run in AWS"): OIDC, ECR with SHA tags, SSM deploy, health check + automatic rollback, staging → approval → production, RDS. **Reused and adapted** (PostgreSQL in Compose, S3 backups, split roles, one instance) — see `PRODUCTION_DEPLOYMENT_ARCHITECTURE.md` |
| CI (`ci.yml`) | gitleaks, `mvn verify` (unit + Testcontainers ITs), npm audit, tsc + Vitest + build. Missing before this work: Flyway checks, Docker builds, image scan, deployment-file checks → **added** |
| GitHub settings | variables `AWS_DEPLOY_ROLE_ARN` (wrong, §4), `AWS_REGION=ap-southeast-2`, `ECR_REGISTRY=…ap-southeast-2…`; **no environments, no branch protection on `main`**; OIDC **immutable subject claims on** (`repo:Markandey2002@92726953/unavora-platform@1449187331:…`) |
| Configuration | `application-production.yml` fails fast without its variables, including `NOTIFICATIONS_ENABLED`, `EMAIL_PROVIDER`, `WHATSAPP_PROVIDER` (the feature branch's parameter list lacked them → API would not start). Now covered by `infra/ec2/env/*.example` and `deploy.sh` checks |
| Staff sign-in in production | Cognito user pool planned (D-021, director TOTP MFA) — **does not exist yet**; the API cannot start without `STAFF_OIDC_*` → **blocker**, needs approval (Cognito is free at this scale: ≤ 10,000 monthly active users on the Lite tier — verify) |

## 7. What already costs money (list prices, before tax; actual figures PENDING Cost Explorer)

| Resource | Rate | Per month (730 h) |
|---|---|---|
| t3.micro Sydney, running since 2026-11-21 | US$0.0132/h | **US$9.64** |
| 8 GiB gp3 Sydney | US$0.096/GB-month | **US$0.77** |
| Public IPv4 3.106.204.148 | US$0.005/h | **US$3.65** |
| ECR (empty) | storage only | US$0.00 |
| **Total now** | | **≈ US$14.05 ≈ ₹1,265 + 18 % GST ≈ ₹1,490/month** for an idle, unusable instance (unless free-tier credits apply — Cost Explorer will show) |

Prices: AWS public price list published 2026-12-19 (EC2, EBS), AWS VPC pricing page (IPv4). ₹90/US$ assumed.

## 8. Public DNS (read-only lookups, 2026-12-21)

| Record | uainfrarealestate.com | anantinfrarealty.com |
|---|---|---|
| NS | `nova.dns-parking.com`, `cosmos.dns-parking.com` (Hostinger) | (not changed; out of scope) |
| A (apex) | `2.57.91.91` (Hostinger) | `103.53.40.62` |
| www | resolves to the apex (`2.57.91.91`) | resolves to the apex |
| MX | `mx1.hostinger.com` (5), `mx2.hostinger.com` (10) | — |
| SPF (TXT) | `v=spf1 include:_spf.mail.hostinger.com ~all` | — |
| DKIM | `hostingermail-b`/`-c._domainkey` CNAME → Hostinger (`-a` timed out) | — |
| DMARC | `v=DMARC1; p=none` | — |
| staging | no record | — |

Mail, SPF, DKIM, DMARC and nameservers **stay unchanged**. Only the apex A record and `www` change at cut-over
(`DNS_AND_HTTPS_SETUP.md`). SES will need **additional** DKIM CNAMEs and an SPF `include:amazonses.com` only if SES
sends with the apex as MAIL FROM (a custom MAIL FROM subdomain avoids touching the apex SPF).

> **Owner decision after this audit (D-051):** keep and upgrade the existing Sydney instance (t3.small, encrypted
> 30 GiB root, Elastic IP); conclusion 2 below is superseded. See `UNAVORA_BASIC_PRODUCTION_LAUNCH_REPORT.md`.

## 9. Conclusions

1. The existing instance holds **nothing** (no data, no Docker, no role) and is **unsuitable as is**: 1 GiB RAM,
   8 GiB **unencrypted** disk, auto-assigned IP, not SSM-managed. "Reusing" it means resizing (stop/start, IP change)
   and replacing its root volume to get encryption — the same work as a new instance, in the dearer region.
2. Recommended (needs approval): **one new t4g.medium (4 GiB, Graviton) in ap-south-1 (Mumbai)** with an encrypted
   30 GiB gp3 root volume, then terminate the Sydney instance once the new one is verified. Cost, latency and
   operational reasons in `AWS_PRODUCTION_COST_OPTIMISATION.md` §4.
3. Pending AWS evidence (re-run sections 9–12 under a read-only role): S3 buckets, security-group rules, IAM OIDC
   provider/roles, SES status, other-region IPv4/NAT/LB/endpoints, Cost Explorer history and budgets.
4. Repository-side deployment, CI/CD, backup and documentation work is done locally (see
   `PRODUCTION_LAUNCH_CHECKLIST.md`); every AWS/DNS change is listed with cost and rollback in `AWS_IAM_SETUP.md` and
   `PRODUCTION_DEPLOYMENT_RUNBOOK.md` and waits for approval.
