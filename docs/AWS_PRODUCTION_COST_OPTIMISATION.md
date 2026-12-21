# AWS_PRODUCTION_COST_OPTIMISATION.md — hosting options and monthly cost (2026-12-21)

> **Owner decision 2026-12-21 (D-051): keep the existing Sydney instance and upgrade it to t3.small (basic launch,
> no ClamAV).** Costs for that choice: `UNAVORA_BASIC_PRODUCTION_LAUNCH_REPORT.md` §2. The comparison below is kept as
> the record of the options; §4's Mumbai recommendation is superseded.

Budget target (owner): **₹2,000–3,000 per month, ₹4,000 upper limit**. Supersedes
the RDS/Fargate scenarios in `AWS_COST_ESTIMATION.md` (kept for history).

**Price sources.** EC2 and EBS: AWS public price list files for Asia Pacific (Mumbai) and (Sydney), publication date
**2026-12-19** (`b0.p.awsstatic.com/pricing/2.0/meteredUnitMaps/...`, the data behind aws.amazon.com pricing pages).
S3: same source. Public IPv4, data-transfer free allowance, SES, CloudWatch, ECR: AWS pricing pages (global rates).
Not confirmed for these regions (shown as approximate): data transfer beyond 100 GB, ECR per-GB, CloudWatch regional
rates, Savings Plan rates. **Actual account billing (Cost Explorer) is PENDING** — the audit output stops before it.
Conversion **₹90 per US$** (assumption; use the rate on your invoice). **GST 18 %** applies when the account is billed
by AWS India (AISPL) — confirm on the invoice. Free tier is **not** assumed anywhere.

## 1. Unit prices (USD, on-demand Linux)

| | Mumbai ap-south-1 | Sydney ap-southeast-2 |
|---|---|---|
| t3.micro (2 vCPU, 1 GiB, x86) | 0.0112/h = **8.18**/mo | 0.0132/h = **9.64**/mo |
| t3.small (2 vCPU, 2 GiB, x86) | 0.0224/h = **16.35**/mo | 0.0264/h = **19.27**/mo |
| t3.medium (2 vCPU, 4 GiB, x86) | 0.0448/h = **32.70**/mo | 0.0528/h = **38.54**/mo |
| t4g.small (2 vCPU, 2 GiB, Graviton) | 0.0112/h = **8.18**/mo | 0.0212/h = **15.48**/mo |
| **t4g.medium (2 vCPU, 4 GiB, Graviton)** | 0.0224/h = **16.35**/mo | 0.0424/h = **30.95**/mo |
| EBS gp3 per GB-month (3000 IOPS / 125 MB/s included) | 0.0912 | 0.096 |
| EBS snapshot per GB-month | 0.05 | 0.055 |
| S3 Standard per GB-month (first 50 TB) | 0.025 | 0.025 |
| S3 Glacier Instant Retrieval per GB-month | 0.005 | 0.005 |
| Public IPv4 (in use or idle Elastic IP) | 0.005/h = 3.65/mo | same |
| Data transfer out to internet | first **100 GB/month free** (all services, account-wide); then ≈ 0.11/GB (not confirmed) | same |
| SES outbound | 0.10 per 1,000 e-mails (+0.12/GB attachments) | same |
| ECR private storage | ≈ 0.10/GB-month | same |
| CloudWatch | basic EC2 metrics free; 10 custom metrics + 10 alarms free (always-free tier); then 0.30/metric, 0.10/alarm | same |

## 2. Fixed assumptions for every option

* 30 GiB gp3 root volume (encrypted), one public IPv4 (Elastic IP — same price as the auto-assigned address while attached).
* S3 backups: 14 daily + 8 weekly + 6 monthly + ≈ 10 pre-deployment dumps of ≈ 20 MB, plus media (≈ 2 GB) → ≈ 3 GB ≈ **US$0.10**.
* ECR: 15 kept releases per repository, shared base layers → ≈ 2.5 GB ≈ **US$0.25**.
* SES: ≈ 2,000 e-mails/month once approved ≈ **US$0.20** (US$0 while disabled).
* Weekly EBS snapshot of the root volume, 4 kept (incremental) ≈ **US$0.50** (optional; S3 dumps are the primary backup).
* CloudWatch: basic metrics, 3 alarms, 2 agent metrics (memory, disk) → within the free allowance ≈ **US$0**. No log shipping.
* Data transfer: < 100 GB/month at launch → **US$0**. Website pages are small; photos are served by nginx with long cache headers.
* Common extras: 0.10 + 0.25 + 0.20 + 0.50 = **US$1.05**.

## 3. Options compared (monthly)

| | A. Existing Sydney instance → 2 GiB | B. Existing Sydney instance → 4 GiB | **C. New Mumbai Graviton 4 GiB** | D. Existing Sydney instance kept (1 GiB) + bigger disk |
|---|---|---|---|---|
| Instance | t3.small 19.27 | t3.medium 38.54 | **t4g.medium 16.35** | t3.micro 9.64 |
| EBS 30 GiB | 2.88 | 2.88 | **2.74** | 2.88 |
| Public IPv4 | 3.65 | 3.65 | **3.65** | 3.65 |
| Common extras | 1.05 | 1.05 | **1.05** | 1.05 |
| **Total US$** | 26.85 | 46.12 | **23.79** | 17.22 |
| + 18 % GST | 31.68 | 54.42 | **28.07** | 20.32 |
| **₹ per month** (₹90/US$) | **≈ ₹2,850** | **≈ ₹4,900** ✗ over limit | **≈ ₹2,530** ✔ | ≈ ₹1,830 |
| RAM fits the stack? | only **without** malware scanning (uploads can't be approved) | yes | **yes** | **no** (1 GiB) ✗ |
| Encrypted storage | root volume must be replaced (snapshot → encrypted copy → swap, downtime) | same | **encrypted from launch** | same as A |
| Latency for customers in India | ≈ 120–180 ms round trip (typical, not measured here) | same | **≈ 10–40 ms** | same as A |
| Work to get there | stop → change type → start (IP changes) + root swap | same | launch + bootstrap (nothing to migrate) | not viable |
| Migration cost / risk | none (nothing installed) | none | **none**: instance and ECR repositories are empty; recreate repositories in Mumbai (free) | — |
| Verdict | cheaper than B but cripples media uploads | over the ₹4,000 ceiling | **recommended** | rejected (cannot run the application) |

Other combinations checked: Mumbai t3.medium (x86) ≈ ₹4,260 (Graviton gives the same RAM for half the price);
Mumbai t4g.small 2 GiB ≈ ₹1,660 but no room for ClamAV; Sydney t4g.medium ≈ ₹4,100 (new instance anyway, dearer and
farther than Mumbai).

**Saving levers after launch** (decide after 1–2 stable months, not now): a 1-year Compute Savings Plan / reserved
instance with no upfront payment typically lowers the instance line by ≈ 25–35 % (≈ ₹350–500/month on t4g.medium;
verify in the AWS Pricing Calculator before committing — it is a financial commitment needing approval). Dropping the
weekly EBS snapshot saves ≈ ₹50.

## 4. Recommendation (needs owner approval)

**Option C: one new `t4g.medium` in `ap-south-1` (Mumbai), 30 GiB encrypted gp3, Elastic IP; then terminate the idle
Sydney t3.micro.** Reasons — not just "changing AWS_REGION":

1. **Cost:** ≈ ₹2,530/month all-in with GST, inside the ₹2,000–3,000 target, and **cheaper than any Sydney option
   that can run the application** (A cannot scan uploads; B is ₹4,900).
2. **Latency:** customers and staff are in India; Mumbai is in-country, Sydney is on the other side of the Indian Ocean.
3. **Operations / security:** the Sydney instance's disk is unencrypted and 8 GiB, it has no role and is not managed by
   SSM; fixing that needs downtime-causing volume surgery. A fresh instance is encrypted, sized and bootstrapped once.
4. **Nothing to migrate:** no data, no containers, no images. ECR repositories are empty (recreate in Mumbai).
5. **Data residency and SES:** customer data stays in India; SES is already configured for `ap-south-1`.
6. **No overlap cost:** terminate Sydney right after the Mumbai instance is verified (or before — it holds nothing),
   so the account never runs two instances for more than a few hours (≈ ₹1 per hour of overlap).

Graviton (arm64) is supported by every image used: Temurin 21, Node 22 Alpine, nginx Alpine, PostgreSQL 17 Alpine,
`clamav/clamav-debian`, certbot. The deploy workflow builds `linux/arm64` on GitHub's free arm64 runners (public
repository). Should you prefer x86, use **t3.medium Mumbai (≈ ₹4,260)** and set `TARGET_PLATFORM=linux/amd64`.

If you decide to keep Sydney anyway: Option B is the only Sydney size that runs everything, at ≈ ₹4,900 (over the
limit), and still needs the root-volume encryption work.

## 5. One-off and variable costs

| Item | Cost |
|---|---|
| Overlap Mumbai + Sydney during switch | ≈ US$0.02/h (Sydney instance + IP) |
| Re-running the audit's Cost Explorer queries | US$0.01 per API call (3 calls) |
| Domain / DNS / mailbox | unchanged at Hostinger (no AWS cost) |
| Let's Encrypt certificates | free |
| GitHub Actions (public repository) | free, including arm64 runners |
| Growth beyond 100 GB/month transfer | ≈ ₹10 per extra GB (≈ US$0.11, not confirmed) |
| ECR basic scan on push | free (enhanced/Inspector scanning is paid — not enabled) |

## 6. Cost controls (create after approval — all free or near-free)

| Control | Setting |
|---|---|
| AWS Budget `unavora-monthly` | US$35/month (≈ ₹3,150 before GST), alerts at **50 %, 80 %, 100 % actual** and **100 % forecast** to the owner's address (`infra/aws/budgets/*.json`). Budgets **alert only — they do not cap or stop spending** |
| Cost Anomaly Detection | one AWS-services monitor, daily summary e-mail, threshold US$5 (free) |
| Free-tier alerts | enable in Billing preferences (free) |
| CloudWatch alarms (3, free tier) | instance status check failed; CPU > 80 % for 30 min; disk used > 80 % (agent metric) |
| Memory metric | CloudWatch agent `mem_used_percent` + `disk_used_percent` = 2 custom metrics (free within 10; otherwise US$0.60/month) |
| S3 lifecycle | `infra/aws/s3/backup-lifecycle.json` (14 daily / 8 weekly / 6 monthly / 30-day pre-deploy, monthly → Glacier IR after 30 days, old media versions 90 days) |
| ECR lifecycle | `infra/aws/ecr/lifecycle-policy.json` (untagged after 3 days; keep 15 newest) |
| Log rotation | Docker json-file 10 MB × 5 per container; logrotate for `/srv/unavora/logs` weekly × 8 |
| Monthly review | Cost Explorer by service and usage type, first week of each month (`PRODUCTION_OPERATIONS.md` §6) |

## 7. Monthly cost report template (INR, incl. GST)

| Line | Expected (Option C) |
|---|---|
| EC2 t4g.medium | ₹1,472 |
| EBS 30 GiB + snapshots | ₹292 |
| Public IPv4 | ₹329 |
| S3 + ECR | ₹32 |
| SES (≈ 2,000 e-mails once approved; ₹0 while disabled) | ₹18 |
| CloudWatch | ₹0 |
| Data transfer | ₹0 (< 100 GB) |
| **Subtotal** | **₹2,143** |
| GST 18 % | ₹386 |
| **Total** | **≈ ₹2,530** |
