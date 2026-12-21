# AWS_IAM_SETUP.md — roles, policies and one-time AWS setup (PLAN — nothing created yet)

Every step below **changes the AWS account and needs the owner's explicit approval**. Run them from AWS CloudShell
signed in as an administrator — **not** with the root user, and not from GitHub. Replace the placeholders
`ACCOUNT_ID`, `REGION` (**`ap-southeast-2`**, owner decision D-051), `SES_REGION` (same), `PRODUCTION_INSTANCE_ID`, `BACKUP_BUCKET`
in the JSON files under `infra/aws/` before use (keep the edited copies out of Git; the repository is public).

## 1. Roles at a glance

| Role | Trusted by | Can do | Cannot do |
|---|---|---|---|
| `unavora-readonly-audit` (optional) | the owner's SSO users | Describe/List/Get + billing read (`infra/aws/readonly-audit-policy.json`) | change anything |
| `unavora-github-build` | GitHub OIDC, **this repository, `refs/heads/main` only** | push/describe images in the 3 ECR repositories | deploy, read secrets, touch EC2/S3 |
| `unavora-github-deploy-production` | GitHub OIDC, **this repository, environment `production` only** (which needs a reviewer) | `ssm:SendCommand` (AWS-RunShellScript) to **one** instance; read command results; check images exist | push images, read parameters, anything else |
| `unavora-ec2-instance` (instance profile) | EC2 service only | register **this** instance with SSM (Session Manager, Run Command); pull the 3 images; read `/unavora/production/*` by path; upload/read DB backups, upload media copies | delete anything in S3, read other parameters, push images, send e-mail (deferred), touch EC2/IAM |

Why split: a pull request or feature branch can assume **no** role; a `main` build cannot deploy; only an approved
production job can reach the instance. `AccountFullAccessRole` is never used by automation.

## 2. GitHub OIDC provider (free)

```bash
aws iam create-open-id-connect-provider --url https://token.actions.githubusercontent.com \
  --client-id-list sts.amazonaws.com
```
(If the audit's pending IAM section shows the provider already exists, skip.) Rollback: `aws iam delete-open-id-connect-provider --open-id-connect-provider-arn …`.

**Subject format.** This repository has GitHub's *immutable subject claims* switched on, so tokens carry
`repo:Markandey2002@92726953/unavora-platform@1449187331:ref:refs/heads/main` (or `…:environment:production`). The
trust policies accept that form **and** the classic `repo:Markandey2002/unavora-platform:…` form; after the first
successful run, read the `sub` from CloudTrail (`AssumeRoleWithWebIdentity` event) and delete the unused entry.

## 3. Roles (free)

```bash
cd infra/aws/iam   # after replacing the placeholders
aws iam create-role --role-name unavora-github-build --assume-role-policy-document file://github-oidc-trust-build.json \
  --max-session-duration 3600
aws iam put-role-policy --role-name unavora-github-build --policy-name ecr-push --policy-document file://github-build-policy.json

aws iam create-role --role-name unavora-github-deploy-production \
  --assume-role-policy-document file://github-oidc-trust-production.json --max-session-duration 3600
aws iam put-role-policy --role-name unavora-github-deploy-production --policy-name ssm-deploy \
  --policy-document file://github-deploy-production-policy.json

```
Rollback: `delete-role-policy`, `delete-role`.

### 3a. Instance role `unavora-ec2-instance` — use the script (plan-only by default)

`infra/aws/setup-instance-role.sh` renders the policies (account id from STS, region `ap-southeast-2`, instance
`i-0b3e98fe5ca6ab363`, bucket `unavora-prod-backups-<account-id>`), compares them with what exists, and changes only
what differs. Every changing mode asks you to type the role name first.

| File | Applied as | Grants |
|---|---|---|
| `iam/instance-trust.json` | trust policy | `sts:AssumeRole` for `ec2.amazonaws.com` only |
| `iam/instance-ssm-agent-policy.json` | inline `unavora-ssm-agent` | `ssm:UpdateInstanceInformation` on **this instance's ARN only**; Session Manager channels (`ssmmessages:*Channel`, 4 actions); Run Command messages (`ec2messages:*`, 6 actions). These two services have no resource-level permissions, hence `*` |
| `iam/instance-policy.json` | inline `unavora-runtime` | `ecr:GetAuthorizationToken` (AWS requires `*`); `BatchGetImage` + `GetDownloadUrlForLayer` on the 3 repositories; `ssm:GetParametersByPath` on `/unavora/production/*`; `s3:PutObject`+`GetObject` on `postgres/*`; `s3:PutObject` on `media/*`; `s3:ListBucket` limited to prefix `media/` |
| `iam/instance-ses-policy.json` | **not applied** (deferred) | SES send from `@uainfrarealestate.com` — only when e-mail is approved |

**Why not `AmazonSSMManagedInstanceCore`:** it also grants `ssm:GetParameter(s)` on `*` (every parameter in the account)
plus inventory, patching and Distributor actions this launch does not use. No `kms:Decrypt` is needed: SecureString
parameters use the AWS-managed `aws/ssm` key, whose key policy already allows decryption through SSM for the account
(add a scoped `kms:Decrypt` only if a customer-managed key is ever used). No `s3:DeleteObject`, and the bucket policy
denies deletes for this role too. Not added on purpose: `s3:x-amz-server-side-encryption` conditions (they would break
multipart uploads; the bucket enforces SSE-S3 by default).

**Checked against every AWS call the instance makes:** `deploy.sh` (`ssm get-parameters-by-path --with-decryption`,
`ecr get-login-password`, docker pulls), the workflow's Run Command script (ECR login, `docker pull` of the edge image),
`backup.sh` (`s3 cp`, `s3api head-object`, `s3 sync` to `media/`), `restore.sh` (`s3 cp`, `head-object`). `healthcheck.sh`,
`rollback.sh` and `bootstrap.sh` make no AWS calls. **No further permissions are needed.** The GitHub side
(`send-command`, `get-command-invocation`, `describe-images`) belongs to the separate deploy role.

Commands (CloudShell, Sydney): upload a zip of `infra/aws` (made locally with
`Compress-Archive infra\aws unavora-aws.zip`), then:
```bash
unzip -o unavora-aws.zip && cd aws
bash setup-instance-role.sh              # PLAN ONLY: read-only calls, prints policies + planned changes
bash setup-instance-role.sh --execute    # after approval: role, 2 inline policies, instance profile (free)
bash setup-instance-role.sh --attach     # associate with the instance (no restart) — or let the upgrade script do it
```
Verify: Systems Manager → Fleet Manager lists `i-0b3e98fe5ca6ab363` as Online within ~5 minutes; then Connect →
Session Manager → `aws sts get-caller-identity` shows `assumed-role/unavora-ec2-instance/…`. Then and only then
consider removing the SSH rule.

If the agent does not come Online within 10 minutes (e.g. a future agent needs an action not listed): check outbound
HTTPS (port 443) in the security group, `sudo systemctl status amazon-ssm-agent` over SSH, and
`/var/log/amazon/ssm/errors.log` for the denied action; add that one action to `instance-ssm-agent-policy.json` and
re-run `--execute`. Temporary fallback only: attach `AmazonSSMManagedInstanceCore`, then remove it again.

Rollback: `bash setup-instance-role.sh --rollback` — detaches the profile from the instance (only if it is this
profile), deletes the profile, the inline policies and the role. The instance keeps running; it only loses its AWS
permissions (deployments and S3 backups stop until re-created). Nothing else is touched.

## 4. ECR repositories in the chosen region (storage ≈ US$0.25/month)

If the instance moves to Mumbai, create the three repositories there (the Sydney ones are empty and can be deleted
after approval — no cost while empty):

```bash
for r in unavora-api unavora-web unavora-edge; do
  aws ecr create-repository --region REGION --repository-name $r --image-tag-mutability IMMUTABLE \
    --image-scanning-configuration scanOnPush=true --encryption-configuration encryptionType=AES256
  aws ecr put-lifecycle-policy --region REGION --repository-name $r --lifecycle-policy-text file://infra/aws/ecr/lifecycle-policy.json
done
```
Basic scan-on-push is free. Rollback: `aws ecr delete-repository --repository-name … [--force]` (deletes images).

## 5. SSM parameters (standard tier: free)

From each `infra/ec2/env/*.example`, create `/unavora/production/<part>/<NAME>`: `SecureString` for values marked
SECRET, `String` for the rest. Generate secrets in CloudShell, never on a shared PC, and never paste them into chat,
tickets or Git:

```bash
gen() { openssl rand -base64 48 | tr -d '\n/+=' | cut -c1-48; }
aws ssm put-parameter --region REGION --type SecureString --name /unavora/production/db/APP_DB_PASSWORD --value "$(gen)"
# … then copy the same value to /unavora/production/api/DB_PASSWORD:
aws ssm put-parameter --region REGION --type SecureString --name /unavora/production/api/DB_PASSWORD \
  --value "$(aws ssm get-parameter --region REGION --name /unavora/production/db/APP_DB_PASSWORD --with-decryption --query Parameter.Value --output text)"
```
Same pattern for `INTERNAL_SERVICE_TOKEN` (api + web), `OTP_HMAC_SECRET`, `POSTGRES_PASSWORD`, `STAFF_OIDC_CLIENT_SECRET`.
Rollback: `aws ssm delete-parameters --names …`.

## 6. S3 backup bucket (≈ US$0.10/month)

```bash
B=unavora-prod-backups-ACCOUNT_ID
aws s3api create-bucket --region REGION --bucket $B --create-bucket-configuration LocationConstraint=REGION
aws s3api put-public-access-block --bucket $B --public-access-block-configuration \
  BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true
aws s3api put-bucket-ownership-controls --bucket $B --ownership-controls 'Rules=[{ObjectOwnership=BucketOwnerEnforced}]'
aws s3api put-bucket-encryption --bucket $B --server-side-encryption-configuration \
  '{"Rules":[{"ApplyServerSideEncryptionByDefault":{"SSEAlgorithm":"AES256"},"BucketKeyEnabled":true}]}'
aws s3api put-bucket-versioning --bucket $B --versioning-configuration Status=Enabled
aws s3api put-bucket-lifecycle-configuration --bucket $B --lifecycle-configuration file://infra/aws/s3/backup-lifecycle.json
aws s3api put-bucket-policy --bucket $B --policy file://infra/aws/s3/backup-bucket-policy.json
```
SSE-S3 (AES256) is free; a customer-managed KMS key would add US$1/month — not needed. The bucket policy refuses
non-TLS access and stops the instance role from deleting objects or changing lifecycle/versioning. Rollback: empty and
delete the bucket (**destroys backups** — owner decision only).

## 7. EC2 instance

> **Owner decision D-051:** the existing instance `i-0b3e98fe5ca6ab363` (Sydney) is upgraded in place to t3.small with
> an encrypted 30 GiB root volume and an Elastic IP: `infra/aws/upgrade-existing-instance.sh` (plan by default) and
> `UNAVORA_BASIC_PRODUCTION_LAUNCH_REPORT.md` §3. Use `REGION=ap-southeast-2` in every command of this guide. The steps
> below describe a NEW instance and are kept only for a future rebuild.

### 7a. New instance (not used now; Option C of the cost document)

1. **Account default:** `aws ec2 enable-ebs-encryption-by-default --region REGION` (free; affects new volumes only).
2. **Security group** `unavora-web`: inbound TCP 80 and 443 from `0.0.0.0/0` and `::/0`; **no 22** (Session Manager
   replaces SSH). Outbound: all (ECR, SSM, S3, SES, Let's Encrypt, ClamAV updates, Google/Cognito JWKS).
3. **Launch:** Amazon Linux 2023 arm64 AMI (latest via SSM public parameter
   `/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-arm64`), `t4g.medium`, 30 GiB gp3 **encrypted**,
   subnet of the default VPC, instance profile `unavora-ec2-instance`, IMDSv2 **required** with **hop limit 1**, so
   no container can obtain the instance role's credentials (only the host — deploy and backup scripts — needs them).
   When live SES e-mail is approved later, the API container needs credentials: then raise the hop limit to 2 **and**
   add the host firewall rule in `PRODUCTION_SECURITY_CHECKLIST.md` §3 that lets only the `api` container reach
   169.254.169.254. Termination protection on, tag `Name=unavora-production`. User data: none (bootstrap runs through Session Manager so its output is visible).
4. **Elastic IP:** allocate and associate (US$3.65/month — replaces the auto-assigned address's identical charge;
   an **unattached** Elastic IP is still charged, so release it if the instance is ever terminated).
5. Session Manager → `sudo bash` → run `infra/ec2/bootstrap.sh` (copy from the release, or `curl` the raw file from
   the approved commit) → `docker compose version`, `systemctl status unavora-backup.timer`.
6. Weekly snapshot (optional, ≈ US$0.50/month): Data Lifecycle Manager policy for tag `Name=unavora-production`,
   weekly, keep 4.

Rollback: stop/terminate the instance (data on the root volume is lost on termination unless snapshotted), release
the Elastic IP, delete the security group.

**Sydney instance `i-0b3e98fe5ca6ab363`:** after owner approval and once the new instance is verified, terminate it
(it holds no data — confirm once more via SSH that `/srv`, `/home` and `/var/lib` hold nothing of value), which also
releases its public IPv4. Until approved: **no change**.

If the owner instead chooses to keep Sydney (Option B): stop → change type to t3.medium → start (public IP changes;
allocate an Elastic IP first), attach the instance profile, and replace the unencrypted root volume via snapshot →
encrypted copy → new volume (needs downtime; nothing is running yet, so the risk is low).

## 8. GitHub (free)

Settings → Secrets and variables → Actions → **Variables** (no secrets needed):

| Variable | Value |
|---|---|
| `AWS_REGION` | `ap-southeast-2` (Sydney, D-051) |
| `ECR_REGISTRY` | `ACCOUNT_ID.dkr.ecr.REGION.amazonaws.com` |
| `AWS_BUILD_ROLE_ARN` | `arn:aws:iam::ACCOUNT_ID:role/unavora-github-build` |
| `PRODUCTION_SITE_URL` | `https://uainfrarealestate.com` |
| `TARGET_PLATFORM` | `linux/arm64` (Graviton) or `linux/amd64` |
| ~~`AWS_DEPLOY_ROLE_ARN`~~ | **delete** — it holds an instance ARN and is not used any more |

Environment **`production`**: required reviewer(s) = the owner (and an alternate), "prevent self-review" on,
deployment branches = `main` only. Environment variables: `EC2_INSTANCE_ID`, `AWS_PRODUCTION_DEPLOY_ROLE_ARN`,
`PUBLIC_CHECKS` (`false` until DNS points at the instance).

Branch protection on `main`: require pull requests, require the CI checks (`Secret scan`, `API`, `Web`, `Flyway
migrations`, `Deployment files`, `Docker images`), block force pushes. Details in `GITHUB_ACTIONS_SETUP.md`.

## 9. SES (free to set up; sending stays disabled)

In `SES_REGION`: create the domain identity `uainfrarealestate.com` with Easy DKIM (adds **three CNAME records** at
Hostinger — no change to MX/SPF/DKIM/DMARC of the mailbox), optional custom MAIL FROM `mail.uainfrarealestate.com`
(MX + SPF TXT on that subdomain only), a configuration set with SNS bounce/complaint events → `/webhooks/ses`.
Request production access only when live e-mail is approved. Until then `SES_ENABLED=false` and
`LIVE_EMAIL_APPROVED=no`.

## 10. Budgets and alerts (free)

```bash
aws budgets create-budget --account-id ACCOUNT_ID --budget file://infra/aws/budgets/monthly-budget.json \
  --notifications-with-subscribers file://infra/aws/budgets/notifications.json   # OWNER_ALERT_EMAIL replaced
aws ce create-anomaly-monitor --anomaly-monitor '{"MonitorName":"unavora-services","MonitorType":"DIMENSIONAL","MonitorDimension":"SERVICE"}'
```
then an anomaly subscription (daily, threshold US$5) to the same address. Budgets only alert; they never stop spending.
