# GITHUB_ACTIONS_SETUP.md — CI and production deployment workflows

## 1. Workflows

| File | Trigger | AWS access | Deploys? |
|---|---|---|---|
| `.github/workflows/ci.yml` | every pull request; every push to `main` | **none** | never |
| `.github/workflows/deploy-production.yml` | `ci` succeeded for a **push to `main`**; or manual run on `main` (deploy a commit / roll back) | OIDC roles only (§3) | only after a **required reviewer approves** the `production` environment |

Feature-branch pushes run nothing (CI runs for their pull request). Pull requests never get AWS credentials (no
role trusts them) and never deploy.

## 2. CI jobs (`ci.yml`)

| Job | What it runs | Fails when |
|---|---|---|
| Secret scan | gitleaks over the full history (redacted output) | a credential is committed |
| API | `mvn -B verify`: unit tests, ArchUnit, Testcontainers integration tests — each IT class gets an **isolated PostgreSQL container** | any test fails |
| Web | `npm ci`, `npm audit --omit=dev --audit-level=high`, `tsc` (lint), Vitest, `next build` | advisory ≥ high, type error, test, build |
| Flyway migrations | `infra/ci/check-migrations.sh`: naming, unique versions, **no edit/rename/delete of existing migrations**, new versions above the base branch's highest, destructive statements need a `-- reviewed-destructive:` marker | any rule broken |
| Deployment files | shellcheck (all scripts), `check-deploy-config.sh compose` (only nginx publishes 80/443; postgres unpublished; internal db network; restart policies, memory limits, log rotation, no named volumes), `check-deploy-config.sh nginx` (`nginx -t` for HTTP-only, HTTPS+www, HTTPS-apex), JSON validity of IAM/S3/ECR/budget documents, actionlint | any check fails |
| Docker images | builds API, web (production build args) and edge images (not pushed), verifies non-root users, Trivy: HIGH+CRITICAL report, **fails on fixable CRITICAL**, Dockerfile misconfiguration scan | build error, root user, fixable critical CVE, HIGH/CRITICAL misconfiguration |

The Playwright end-to-end suite stays a local/manual gate (removed from CI by PR #4); `docs/TEST_PLAN.md`.

## 3. AWS authentication (OIDC — no stored keys)

* `images` job → `vars.AWS_BUILD_ROLE_ARN` (`unavora-github-build`): trusted only for `refs/heads/main`; ECR push.
* `deploy` job → `vars.AWS_PRODUCTION_DEPLOY_ROLE_ARN` (`unavora-github-deploy-production`, an **environment**
  variable of `production`): trusted only for `environment:production`; SSM SendCommand to one instance.
* `permissions: id-token: write` is granted only to those two jobs; every other job has `contents: read`.
Role setup: see the private operations notes.

## 4. Repository settings to make (owner, free)

1. **Variables** (Settings → Secrets and variables → Actions → Variables): `AWS_REGION`, `ECR_REGISTRY`,
   `AWS_BUILD_ROLE_ARN`, `PRODUCTION_SITE_URL`, `TARGET_PLATFORM`; **delete** `AWS_DEPLOY_ROLE_ARN` (wrong value, unused).
2. **Environment `production`**: required reviewers (owner + one alternate), prevent self-review, deployment branches
   "Selected branches: `main`". Environment variables: `EC2_INSTANCE_ID`, `AWS_PRODUCTION_DEPLOY_ROLE_ARN`,
   `PUBLIC_CHECKS=false` (set `true` after DNS cut-over).
3. **Branch protection / ruleset on `main`**: pull request required, required status checks = `Secret scan (gitleaks,
   full history)`, `API (unit + Testcontainers integration)`, `Web (audit, typecheck, unit, build)`, `Flyway migrations
   (naming, order, immutability)`, `Deployment files (shellcheck, compose, nginx, workflows)`, `Docker images (build +
   vulnerability scan, not pushed)`; no force pushes; no deletions.
4. Actions → General: "Read repository contents" default token permission (the workflows request what they need).

## 5. Running a release

1. Merge the pull request into `main`.
2. `ci` runs on `main`; when green, `deploy-production` starts: images are built and pushed (≈ 10–15 min on arm64).
3. The `deploy` job shows **"Waiting for review"**. The reviewer opens the run, reads the summary (commit, image
   digests, **migrations in this release**) and approves — or rejects to stop.
4. The job checks SSM connectivity and images, runs the deployment on the instance, prints its log, and fails red if
   the release was unhealthy (the instance has already restored the previous images).
5. GitHub records the deployment under Environments → production (commit, time, approver); the instance records
   `/srv/unavora/logs/deployments.jsonl`.

**Re-deploy a commit:** Actions → deploy-production → Run workflow (branch `main`) → action `deploy`, sha `<commit>`.
**Roll back:** same, action `rollback`, sha empty (= previous release) or a kept release SHA. Still needs approval.

## 6. What the workflows never do

Deploy from pull requests or feature branches; use `latest` tags; store or print secrets; run `docker compose down`
or delete volumes; reverse database migrations; change DNS, security groups, IAM or any AWS resource.
