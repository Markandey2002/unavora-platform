# DNS_AND_HTTPS_SETUP.md — Hostinger DNS + Let's Encrypt for uainfrarealestate.com (PLAN — no DNS changed)

Hostinger stays registrar, DNS host and mailbox provider. AWS only serves the website. **Nameservers, MX, SPF, DKIM
and DMARC are not changed.** `anantinfrarealty.com` is not touched (its migration is separate, `DOMAIN_MIGRATION_PLAN.md`).

## 1. Current records (read-only lookup, 2026-12-21, resolver 1.1.1.1)

| Name | Type | Value | Action at cut-over |
|---|---|---|---|
| `uainfrarealestate.com` | NS | `nova.dns-parking.com`, `cosmos.dns-parking.com` | **keep** |
| `uainfrarealestate.com` | A | `2.57.91.91` (Hostinger) | **replace** with the Elastic IP |
| `www.uainfrarealestate.com` | CNAME/ALIAS → apex (resolves to `2.57.91.91`) | keep as CNAME to the apex (or A = Elastic IP) |
| `uainfrarealestate.com` | MX | `mx1.hostinger.com` (5), `mx2.hostinger.com` (10) | **keep** |
| `uainfrarealestate.com` | TXT | `v=spf1 include:_spf.mail.hostinger.com ~all` | **keep** |
| `hostingermail-{a,b,c}._domainkey` | CNAME | Hostinger DKIM | **keep** |
| `_dmarc` | TXT | `v=DMARC1; p=none` | **keep** |
| AAAA (apex/www) | — | none found | none (IPv6 not used) |

Before the change, export the full zone from hPanel (DNS / Nameservers → export or screenshot) as the rollback record.

## 2. Elastic IP versus the auto-assigned address

An A record needs an address that never changes. The auto-assigned public IPv4 changes whenever the instance is
stopped and started (resizing, some maintenance). An **Elastic IP** stays. Cost: both are charged the same
US$0.005/hour (≈ US$3.65 ≈ ₹330/month) while attached — **no extra cost** compared with today. An Elastic IP that is
allocated but **not attached** is still charged; release it if the instance is ever removed.

## 3. Records to add at cut-over (after owner approval only)

| Name | Type | Value | TTL |
|---|---|---|---|
| `@` | A | `<Elastic IP>` | 300 (raise to 3600 after a stable week) |
| `www` | CNAME | `uainfrarealestate.com.` | 300 |
| `staging` (optional, only if a staging target is approved) | A | `<staging IP>` | 300 |
| CAA (optional, recommended) | CAA | `0 issue "letsencrypt.org"` | 3600 |

24–48 h before: lower the TTL of the existing apex A record to 300 so the switch propagates quickly.
SES (later, when approved): three `…._domainkey` CNAMEs from SES Easy DKIM; optional custom MAIL FROM
`mail.uainfrarealestate.com` (MX `feedback-smtp.<region>.amazonses.com` + TXT `v=spf1 include:amazonses.com ~all`
on **that subdomain only**). These are additions; the mailbox records above remain as they are.

## 4. HTTPS (Let's Encrypt, automatic)

* `certbot` container: HTTP-01 webroot challenge for `uainfrarealestate.com` **and** `www.uainfrarealestate.com`
  (one certificate, name = apex), retries every 30 min until DNS points here, then checks twice a day and renews
  within 30 days of expiry. Controlled by `/unavora/production/deploy/ACME_ENABLED` — keep `false` until DNS is
  switched (avoids Let's Encrypt failure rate limits), then set `true` and redeploy (or restart certbot).
* nginx (`40-unavora-tls.sh`) serves only ACME challenges and a 503 notice until the certificate exists, then switches
  to HTTPS automatically within a minute and reloads every 6 h to pick up renewals.
* After the switch: `http://` → `https://`; `https://www.` → `https://` apex (301); unknown host names and the bare IP
  get no response and no certificate.
* Contact address for expiry notices: `ACME_EMAIL` (the business mailbox).

## 5. HSTS

Starts at `max-age=86400` (1 day). After one stable week with valid renewals, set `HSTS_MAX_AGE=31536000` in SSM and
redeploy. No `includeSubDomains` / `preload` (would force HTTPS on every subdomain, including mail-related ones) without
a separate decision.

## 6. Cut-over runbook

1. Production running on the instance with `ACME_ENABLED=false`; verified by `healthcheck.sh` (HTTP on the loopback).
2. Owner approval for the DNS change (record who and when in `DECISION_LOG.md`).
3. hPanel: export zone; change apex A to the Elastic IP; ensure `www` CNAME → apex. **Do not touch MX/TXT/DKIM/NS.**
4. Wait for propagation: `nslookup uainfrarealestate.com 1.1.1.1` and `8.8.8.8` both show the Elastic IP.
5. Set `ACME_ENABLED=true`, run the deploy workflow (same SHA) or `docker restart unavora-certbot-1` via Session
   Manager; watch `docker logs unavora-certbot-1` for "Successfully received certificate".
6. Check: `https://uainfrarealestate.com/en`, `/hi`, `https://www.uainfrarealestate.com` → apex, certificate issuer
   Let's Encrypt, `curl -I http://…` → 301, `/actuator/health` → 404. Send a test mail to and from the business
   mailbox to confirm mail is unaffected.
7. Set the environment variable `PUBLIC_CHECKS=true` so later deployments also test the public site.
8. Check `/robots.txt` (public pages allowed, sitemap named) and `/sitemap.xml` (only `https://uainfrarealestate.com` links).

**Rollback:** put the apex A record back to `2.57.91.91` (the exported value). With TTL 300 most visitors return within
minutes. The mailbox is unaffected either way.
