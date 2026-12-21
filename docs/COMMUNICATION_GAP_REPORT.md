# COMMUNICATION_GAP_REPORT.md — Phase 0 audit for WhatsApp Cloud API + Amazon SES (2026-11-14)

Read-only inspection of branch `website-completion`; nothing was changed for this report. Builds on
COMMUNICATION_SYSTEM_DESIGN.md (2026-11-13). That design proposed Hostinger SMTP; **this programme replaces it with
Amazon SES** (owner direction, 2026-11-14).

## 1. Summary

The data model for a transactional outbox exists (V6) and the CRM already writes outbox events in the same transaction
as the business change. **Nothing reads those events**: there is no relay, no worker, no provider adapter (email or
WhatsApp), no templates, no webhook endpoint, and `notification_jobs` / `processed_events` / `notification_logs` are
never written. The customer WhatsApp OTP flow is secure but has only a mock sender and a "disabled" sender.

## 2. What exists and is reused

| Area | File(s) | State | Reuse |
|---|---|---|---|
| Outbox table | `V6__notifications_content_audit.sql` `outbox_events` | `dedupe_key` UNIQUE; `pending/published/failed`; `attempts`, `next_attempt_at`, `locked_until`; partial index on due rows; `sqs_message_id` column already reserved | As is (relay source) |
| Consumer idempotency | V6 `processed_events (consumer_name, event_id)` PK | Never written | Relay/dispatcher idempotency |
| Jobs | V6 `notification_jobs` UNIQUE `(event_id, channel, recipient, template_code)`; channels email/whatsapp/sms/in_app; status `queued, sending, provider_accepted, delivered, failed, suppressed` | Never written | Extend status set (§4) |
| Job history | V6 `notification_logs` | Never written | State history per job |
| Staff preferences | V6 `notification_preferences (user_id, event_type, channel)` | Never written | Internal alert opt-outs |
| Consents | V4 `customer_consents` (append-only; purposes `service_contact`, `marketing_email`, `marketing_whatsapp`, `marketing_sms`); written by `crm/internal/LeadWriter.recordConsent` | In use | Consent gate; marketing stays off |
| Event writers | `crm/internal/LeadWriter.create` → `lead.created` (public enquiry, callback, site-visit request, showcase/launch interest, channel partner, owner submission — all via `EnquiryService` / `CustomerRequestController`); `LeadWorkflowService` → `lead.stage_changed`, `lead.assigned`; `SiteVisitService` → `visit.scheduled/rescheduled/cancelled/completed/no_show` | Payload holds ids only (no personal data) — good | Relay input |
| OTP flow | `customers/internal/WhatsAppVerificationService.java` | `SecureRandom` 6 digits; HMAC-SHA256(secret, id:code) only stored; 10 min TTL; 5 attempts (counted with `noRollbackFor`); 30 s cooldown; 5 per hour; per-customer `FOR UPDATE`; new code supersedes old; code never logged | Keep; add real sender + ordering fix (§4) |
| OTP adapters | `WhatsAppOtpSender` (interface), `MockWhatsAppOtpSender` (in-memory inbox), `CustomerAdaptersConfig` (`unavora.otp.whatsapp.mode`: disabled default, mock in local/test) | Mock only | Add `meta` mode |
| Mock inbox | `MockWhatsAppInboxController` `GET /internal/v1/dev/mock-whatsapp/latest` (mock mode + service credential) | Used by tests | Keep for CI |
| Phone format | `platform/PhoneNumbers.toE164` | In use | WhatsApp recipient format (digits of E.164) |
| Google-first signup | `CustomerAccountController` / `CustomerAccountService` / `GoogleIdTokenVerifier` | Mock locally; real mode needs OAuth client | Unchanged |
| BFF | `apps/web/src/lib/customer.ts` (`customerApi`), `app/[lang]/(site)/account/actions.ts` (server actions), `components/WhatsAppVerify.tsx`, `components/CustomerRequestForm.tsx` | Server actions (CSRF-protected by Next.js origin check); session cookie → `X-Customer-Session` | Extend UI states |
| Mailpit | `compose.yaml` service `mailpit` (SMTP 127.0.0.1:1025, UI 8025) | Defined, **not running** now | Local email sink |
| Feature flag | `application.yml` `unavora.features.whatsapp-automation: false` | Unused | Gate for live WhatsApp |
| Module rules | `ArchitectureTest` — other modules may use only another module's `api` package | Enforced | New `notifications` module exposes `api` |

## 3. Gaps — file by file

| # | Gap | Where it goes (proposed) |
|---|---|---|
| G1 | No email adapter. Need: `EmailSender` port; `SesEmailSender` (AWS SDK v2 `sesv2`, region `ap-south-1`, configuration set, `From`/`Reply-To` from config); `SmtpEmailSender` for Mailpit (local); `DisabledEmailSender` default | `notifications/internal/email/*`; `pom.xml` adds `software.amazon.awssdk:sesv2` (+ BOM) and `spring-boot-starter-mail` |
| G2 | No WhatsApp adapter. Need: `WhatsAppCloudClient` (Graph API `POST /{phone-number-id}/messages`, template messages, language, components), error classification (retryable 5xx/429/131xxx throttling vs permanent invalid-number/template errors), message id capture | `notifications/internal/whatsapp/*` |
| G3 | OTP uses only mock. Need `MetaWhatsAppOtpSender` (authentication template with copy-code button) behind `unavora.otp.whatsapp.mode=meta` | `customers/internal/MetaWhatsAppOtpSender.java`, `CustomerAdaptersConfig` |
| G4 | OTP send happens **inside** the DB transaction while the customer row is locked; a slow provider holds the lock, and a successful send followed by a failed insert leaves an orphan code. Need: insert row → commit → send → store message id; on provider failure mark the row failed (`otp_delivery_failed`, 502) without consuming the hourly quota unfairly | `WhatsAppVerificationService` (+ `phone_verifications.delivery_status`) |
| G5 | No relay/worker. Need: scheduled relay (`FOR UPDATE SKIP LOCKED`, batch, `locked_until` lease) expanding `outbox_events` into `notification_jobs` by rules; dispatcher with consent/suppression gates, exponential back-off (1 m, 5 m, 30 m, 2 h, 12 h), bounded attempts → `dead`; `processed_events` for idempotency; transport interface so SQS can replace the DB poller later | `notifications/internal/OutboxRelay`, `NotificationDispatcher`, `EventTransport` |
| G6 | `notification_jobs.status` lacks `sent` (provider accepted), `read`, `cancelled`, `dead`; no `next_attempt_at`, `delivered_at`, `failed_reason_code`, `locale`, `payload_json` | Migration V22 (additive; existing `provider_accepted` mapped to `sent`) |
| G7 | No templates. Need en/hi email templates (HTML + plain text) for registration, phone verified, enquiry received, callback request, site-visit request/scheduled/rescheduled/cancelled, internal lead alert; WhatsApp template registry (name, language, category, variables, approval state) | `src/main/resources/templates/email/*` + `notification_templates` table (V22) |
| G8 | No recipient resolution. Customer: email from Google profile, WhatsApp only if verified; internal: assigned salesperson, else director + users with lead permissions; **internal alert WhatsApp recipient separate from the sender number** | `notifications/internal/Recipients` + settings |
| G9 | `lead.created` payload lacks the enquiry type and the outbox has no `customer.registered`, `customer.phone_verified`, `owner_submission.decided` events | `LeadWriter` (add `enquiryType`), `CustomerAccountService`, `WhatsAppVerificationService`, `OwnerSubmissionController` decision |
| G10 | No webhooks. Need: `GET /webhooks/whatsapp` (hub.challenge with verify token), `POST /webhooks/whatsapp` (X-Hub-Signature-256 HMAC with app secret, constant-time compare, raw body), `POST /webhooks/ses` (SNS: signature v1/v2 verification with certificate from `sns.<region>.amazonaws.com` only, SubscriptionConfirmation handling, Delivery/Bounce/Complaint/Reject/DeliveryDelay) | `notifications/internal/webhooks/*`; `SecurityConfig` permits only these paths; `webhook_events` table (provider event id UNIQUE) |
| G11 | No suppression list (bounces, complaints, WhatsApp opt-out) | `suppression_list` (V22) |
| G12 | Marketing consent withdrawal: consents are recorded, but no endpoint lets a customer withdraw marketing consent later | `POST /internal/v1/customer/preferences` + account UI; marketing sends stay disabled |
| G13 | Frontend: no resend countdown (API returns `resendAfterSeconds` but the UI ignores it), no distinct delivery-failure message, no notification history | `WhatsAppVerify.tsx`, account page, `customer.ts` |
| G14 | No Communication settings: sender, Reply-To, internal alert email/WhatsApp recipients, provider modes (secrets stay in env) | `application*.yml` + `site_settings` keys (`notify.*`) read by the dispatcher |
| G15 | Tests: none for relay, dispatcher, providers, webhooks, notification ownership | New ITs (mock adapters, WireMock-style local HTTP stub for Meta/SES) |

## 4. Proposed migration V22 (additive, no data loss)

`notification_jobs`: status set → `queued, sending, sent, delivered, read, failed, dead, cancelled, suppressed`
(rows with `provider_accepted` → `sent`); add `next_attempt_at`, `locked_until`, `locale`, `payload_json`,
`error_code`, `sent_at`, `delivered_at`, `read_at`, `failed_at`. New tables: `notification_templates`,
`webhook_events (provider, provider_event_id UNIQUE, signature_ok, payload, received_at, processed_at)`,
`suppression_list (channel, address_hash, reason, source, created_at)`. `phone_verifications`: `delivery_status`,
`delivery_error`. Seeds: template registry rows (en/hi), default rules. Rollback: V22 is additive; the code path is
switched off by `unavora.notifications.enabled=false` (relay and dispatcher do nothing).

## 5. External prerequisites (nothing here is done by the code; all need the owner)

| Item | Needed for | Status |
|---|---|---|
| AWS account; SES in `ap-south-1`; domain identity `uainfrarealestate.com` with **3 DKIM CNAME records in Hostinger DNS** (+ optional custom MAIL FROM MX/TXT) | Any SES send | **Not done — DNS change needs your approval** |
| IAM: a least-privilege user/role allowing only `ses:SendEmail` on the identity + configuration set; SNS topic + subscription for events | SES send + events | Not created (cloud resources need approval) |
| SES sandbox → production access request | Sending to unverified recipients | Sandbox only sends to verified addresses |
| Meta Business verification, WhatsApp Business Account, **registered sender number**, permanent system-user token, app secret | Any WhatsApp send | Not done; sender number not assumed |
| Template approval: `otp_login` (authentication, copy-code), utility templates (enquiry received, callback, visit scheduled/rescheduled/cancelled) in en + hi | WhatsApp sends | Not submitted |
| Public HTTPS URL for webhooks (Meta and SNS cannot reach localhost) | Live delivery statuses | Needs hosting or an approved tunnel |
| `Rahul.Shukla@uainfrarealestate.com` mailbox active | Reply-To and internal alerts | Pending owner confirmation (CONTENT_READINESS §7) |

## 6. Plan (keeps the app runnable at every step; mocks in CI)

1. **V22 + notifications module skeleton** (ports, settings, disabled by default) — no behaviour change.
2. **Email**: templates, SMTP (Mailpit) + SES adapters, local send verified in Mailpit.
3. **Outbox relay + dispatcher** with retries/back-off/dead-letter; events → jobs for enquiry, callback, site-visit
   request, visit scheduled/rescheduled/cancelled, internal alerts.
4. **WhatsApp Cloud API adapter** + error classification; OTP via `meta` mode; OTP send moved out of the transaction.
5. **Webhooks** (Meta GET/POST, SES via SNS) with signature verification and idempotency.
6. **Consent withdrawal** endpoint + UI; **frontend** OTP countdown, failure feedback, notification history.
7. Tests for every phase, full regression, docs (configuration, costs, production checklist, rollback).
8. **Live tests** only after §5 prerequisites and your approval for each first send.
