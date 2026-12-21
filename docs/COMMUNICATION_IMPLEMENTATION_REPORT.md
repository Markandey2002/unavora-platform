# COMMUNICATION_IMPLEMENTATION_REPORT.md — WhatsApp Cloud API + Amazon SES + notification system (2026-11-14)

Branch `website-completion`. Everything below is **uncommitted** and **local only**. No real WhatsApp message and no
external e-mail was sent: `SES_ENABLED=false`, `WHATSAPP_ENABLED=false`, local e-mail goes to Mailpit, local WhatsApp to an
in-memory mock. No AWS resource, DNS record, Hostinger setting or deployment was created or changed.
Phase 0 audit: COMMUNICATION_GAP_REPORT.md.

## 1. Phases completed

| Phase | Result |
|---|---|
| 1 Email | `EmailProvider` port; `SmtpEmailProvider` (Mailpit locally); `SesEmailProvider` (AWS SDK for Java v2 `sesv2`, `ap-south-1`, configuration set, tag `unavora_ref`, credentials only from the AWS default chain); disabled default; responsive HTML + plain-text templates (en/hi); startup validation |
| 2 WhatsApp | `WhatsAppProvider` port; `MetaCloudWhatsAppProvider` (Graph API `/{phone-number-id}/messages`, template messages, authentication copy-code button, utility templates, E.164 → digits); error classification (retryable: timeout, network, 429, 5xx, Meta throttling codes; permanent: invalid recipient 131026/131030/…, template errors 132xxx, auth 190/10/200, bad request); `MockWhatsAppProvider`; message ids stored |
| 3 OTP | Real provider plugged into the existing flow (`WHATSAPP_OTP_MODE=meta`, requires `WHATSAPP_PROVIDER=meta` + `WHATSAPP_ENABLED=true`). **Send-ordering fix:** limits + hashed code stored in a short transaction (`delivery_status=pending`) → provider called with **no transaction or lock** → second short transaction stores the message id (`accepted`) or marks the row `failed` + superseded (`otp_delivery_failed`, HTTP 502). Only accepted codes are verifiable; failed sends don't consume the 5-per-hour allowance (30 s cooldown still applies) |
| 4 Events | `lead.created` now carries `enquiryType` → distinct customer templates for enquiry / callback / site-visit request / channel-partner / property submission; new events `customer.registered`, `customer.phone_verified`, `owner_submission.decided`; existing `visit.scheduled/rescheduled/cancelled`, `lead.assigned`, `lead.stage_changed` (won/lost → director alert) used |
| 5 Worker | `NotificationWorker` inside the API (no new service): relay + dispatcher, `FOR UPDATE SKIP LOCKED`, leases, idempotency (`processed_events` + unique job key), back-off 1 m/5 m/30 m/2 h/12 h, max 6 attempts → `dead`, permanent → `failed`, restart recovery (expired `sending` lease reclaimed), status history in `notification_logs`, backlog guard (events older than 48 h closed without messages), transport replaceable by SQS |
| 6 Webhooks | `GET/POST /webhooks/whatsapp` (verify-token handshake, `X-Hub-Signature-256` over raw bytes, constant-time compare, per-status dedupe); `POST /webhooks/ses` (SNS signature v1/v2, certificate host `sns.<region>.amazonaws.com` only, topic ARN check, SubscriptionConfirmation, Delivery / Bounce / Complaint / Reject / Rendering Failure, suppression list); `webhook_events` dedupe; states never move backwards |
| 7 Consent | Service vs marketing kept separate (append-only `customer_consents`); `GET /internal/v1/customer/preferences`, `POST …/marketing/withdraw` (idempotent, audited); no marketing templates exist and the dispatcher refuses the MARKETING category |
| 8 Frontend | OTP screen: sending / verifying states, "sent to number ending …", expiry countdown, resend cooldown (button disabled), delivery-failure message (back to number entry), expired state, wrong-code / locked / rate-limited messages, verified confirmation, "use a different number"; request acknowledgement text; "Messages we sent you" (masked, live status); contact preferences with marketing withdrawal; all through server actions (BFF) — CSRF protection and HttpOnly session unchanged |

## 2. Files

**Created (API)** `platform/Outbox.java`; `notifications/api/{EmailProvider,WhatsAppProvider,ProviderException}.java`;
`notifications/internal/{NotificationsConfig,NotificationPlanner,NotificationWorker,EmailRenderer,Templates,CustomerNotificationsController}.java`;
`notifications/internal/email/{SmtpEmailProvider,SesEmailProvider}.java`;
`notifications/internal/whatsapp/{MetaCloudWhatsAppProvider,MockWhatsAppProvider}.java`;
`notifications/internal/webhooks/{DeliveryStatusService,WhatsAppWebhookController,SesWebhookController,SnsMessageVerifier,WebhookConfig}.java`;
`customers/internal/ProviderWhatsAppOtpSender.java`; `crm/internal/CustomerPreferencesController.java`;
`resources/notifications/messages_{en,hi}.properties`; `db/migration/V22__communication_delivery.sql`.
**Created (tests)** `notifications/internal/{NotificationsIT,NotificationsConfigTest,EmailRendererTest}.java`,
`…/email/{SesEmailProviderTest,SmtpEmailProviderTest}.java`, `…/whatsapp/MetaCloudWhatsAppProviderTest.java`,
`…/webhooks/SnsMessageVerifierTest.java`, `customers/internal/OtpDeliveryIT.java`; web `e2e/communication.spec.ts`.
**Created (web)** `components/ContactPreferences.tsx`. **Docs** this report, COMMUNICATION_GAP_REPORT.md, screenshots `docs/ui-review/communication/`.

**Modified (API)** `pom.xml` (spring-boot-starter-mail; `software.amazon.awssdk:sesv2` 2.31.1 + `url-connection-client`, Netty/Apache clients excluded);
`application.yml` / `-local` / `-test` / `-staging` / `-production` (notification settings, `management.health.mail.enabled=false`);
`SecurityConfig` (webhook paths public — authenticated by signature); `WhatsAppVerificationService` (send ordering, delivery state, event);
`WhatsAppOtpSender`, `MockWhatsAppOtpSender` (name, test hooks), `CustomerAdaptersConfig` (`meta` mode);
`CustomerAccountService` (`customer.registered`); `LeadWriter` (`enquiryType` in payload); `OwnerSubmissionController` (decision event);
`ArchitectureTest` (notifications internals private).
**Modified (web)** `lib/customer.ts`, `account/actions.ts`, `account/page.tsx`, `components/WhatsAppVerify.tsx`, `components/CustomerRequestForm.tsx`, `i18n/dictionaries.ts`, `i18n/extra.ts`.
**Modified (other)** `README.md`, `.env.example` (documented switches, no secrets), `docs/DEVELOPER_ONBOARDING.md`.
Unrelated earlier uncommitted work (responsive redesign, founder page) is untouched.

**Reused unchanged:** `outbox_events`, `processed_events`, `notification_jobs`, `notification_logs`, `customer_consents`,
`phone_verifications` (HMAC storage, limits), `PhoneNumbers`, `CustomerSessions`, `InternalServiceAuthFilter`, the BFF
server-action pattern, Mailpit service in `compose.yaml`, the mock Google sign-in.

## 3. Migration V22 (`V22__communication_delivery.sql`)

Latest version before: V21 (no V22 existed). Additive: new columns on `notification_jobs` (customer/user ownership, audience,
locale, payload, next_attempt_at, lease, max_attempts, error_code, accepted/sent/delivered/read/failed timestamps),
`notification_logs.source`, `outbox_events.last_error`, `phone_verifications.delivery_status/delivery_error`; new tables
`webhook_events`, `suppression_list`; indexes incl. unique (provider, provider_message_id). The only replaced object is the
`notification_jobs` status CHECK, widened to `queued, sending, accepted, sent, delivered, read, failed, dead, suppressed,
cancelled` (`provider_accepted` rows → `accepted`; there were none). No table dropped or renamed.

Local database (PostgreSQL 17, existing data): Flyway applied V22 in 169 ms, `success = t`. Row counts before/after:
customers 601/601, leads 528/528, customer_consents 751/751, phone_verifications 65/65 (all set to `accepted`),
outbox_events 1013/1013, site_visits 79/79, audit_logs 5318/5318, notification_jobs 0/0. Testcontainers (fresh DB) applies
V1–V22 + seed on every test run.

**Status transitions (implemented and observed):** `queued → sending → accepted` (provider accepted) → `sent` → `delivered`
→ `read` only from provider webhooks; `sending → queued` (retryable, back-off) → … → `dead` after 6 attempts;
`sending → failed` (permanent); `queued → suppressed` (suppression list / channel disabled). OTP rows:
`pending → accepted | failed`, then webhook `sent/delivered/read/failed`.

## 4. Test results (actual runs, 2026-11-14)

| Suite | Result |
|---|---|
| API full `mvn verify` (before final additions) | **144 tests, 0 failed, 0 skipped** — 24 unit + 120 integration, incl. every existing CRM/customer/security IT |
| Added afterwards and run | NotificationsIT **14/14** (2 new: backlog guard, provider outage), NotificationsConfigTest **6/6**, SmtpEmailProviderTest **1/1** |
| New API tests by area | Meta adapter 5 (request shape, OTP button, 9 error mappings, timeout, unreachable); SES adapter 3 (real SDK against a local stub: SigV4, ap-south-1, configuration set, tag; 6 error mappings; unreachable); SNS verifier 2 (v1/v2, tampering, wrong key, 5 untrusted cert URLs); renderer 4 (all 16 templates × en/hi, escaping); OTP 3 (provider called outside transaction, failure leaves no usable code, pending/expired/replay refused) |
| NotificationsIT (real PostgreSQL + real Mailpit container) | enquiry → customer + staff e-mail in Mailpit (From, Reply-To, subject, HTML, text); enquiry/callback/site-visit distinct + WhatsApp only to verified numbers; visit scheduled/rescheduled → customer + assignee; no service consent → no customer message; duplicate/replayed event → no second message; retry back-off → dead after 6; permanent failure → failed; crashed worker lease reclaimed; 4 concurrent workers → each job sent once; suppression list honoured; WhatsApp webhook handshake/signature/dedupe/no-backwards; SES/SNS signature, wrong topic, redelivery, permanent bounce → failed + suppression; marketing withdrawal; customer history ownership; backlog guard; business record saved while providers are down |
| Web | tsc clean; Vitest 21/21; production build OK |
| Playwright `communication.spec.ts` (mobile + desktop) | **2/2 pass** (first mobile attempt failed only because the worker was still working through the 1,013-event local backlog; passed once it drained) |
| Playwright `customer-signup.spec.ts` | 6/6 pass |
| Playwright full suite | see §9 |
| UI check en/hi × 390/1280 (`docs/ui-review/communication/`) | all states rendered; 0 console errors; 0 page overflow; only aborted Next.js prefetches on reload |

## 5. Mailpit delivery evidence (local only)

Mailpit at http://localhost:8025 received ~500 messages from the local worker (customer acknowledgements, welcome,
WhatsApp-verified notices, staff alerts). Example customer acknowledgement (English): From `UNAVORA ANANT REAL ESTATE
<Rahul.Shukla@uainfrarealestate.com>` (placeholder sender, not verified), Reply-To `Rahul.Shukla@uainfrarealestate.com`,
To `e2e.comms.mobile-…@example.test`, Subject `Your callback request (LEAD-000577)`, header `X-Unavora-Ref` = job id,
HTML 2.6 kB with viewport + 600 px column, no unfilled placeholders, text part with greeting, reference and account link.
Hindi customer (signed up on /hi): Subject `आपका कॉलबैक अनुरोध (LEAD-000576)`, Hindi body, link `/hi/account`.
Staff alert: To `sales-alerts@example.test`, `New Site visit request - LEAD-000556`, link `/en/staff/leads/<id>` (route exists).
No external provider: the only e-mail provider bean locally is SMTP to 127.0.0.1:1025. E-mail failure: an unreachable
SMTP server is a retryable error (`smtp_unavailable`) — job re-queued with back-off (SmtpEmailProviderTest, NotificationsIT).

Mock WhatsApp evidence: `GET /internal/v1/dev/mock-whatsapp/messages?phone=…` (service credential required; 401 without)
returned `unavora_callback_requested`, language `en`, params `["E2E Comms Buyer","LEAD-000577"]`, number masked.

Local worker outcome after enabling it on the existing database: 743 events older than 48 h closed without messages
(`skipped: older than max-event-age`), 270 recent events → 714 jobs, **all `accepted`, 0 failed**.
Measured send latency (creation → accepted, incl. the 5 s poll): e-mail ≈ 3.4 s, WhatsApp mock ≈ 2.5 s.

## 6. Security findings

| Check | Result |
|---|---|
| OTP in logs / responses | Code never logged (mock logs masked number only; `TemplateMessage.toString` hides params); API response verified not to contain it; stored only as HMAC |
| OTP replay / limits | single use, 5 attempts, 10 min expiry, 30 s cooldown, 5/h; undelivered or pending codes unusable (tests) |
| Credentials in Git | none: only `${ENV}` references, documented local dev placeholders (`*-not-a-secret`), test-only stub values |
| Frontend secrets | no provider variable or token in `apps/web/src`; all calls server-side through the BFF |
| WhatsApp webhook | HMAC-SHA256 over raw body with the app secret, constant time; unsigned → 401, wrong token → 403 (live checks) |
| SES/SNS webhook | signature v1/v2 verified; cert URL limited to `https://sns.<region>.amazonaws.com/*.pem`; topic must match; off (404) without a topic |
| Ownership | customers see only `notification_jobs.customer_id = own id`, audience customer, addresses masked (IT) |
| Startup safety | refuses SES without `SES_ENABLED`, Meta without `WHATSAPP_ENABLED` + credentials, mocks in staging/production, internal alert = sender number (NotificationsConfigTest) |
| Found and fixed during this work | (1) OTP provider call inside a locked transaction; (2) backlog of old events would have been messaged on first start → 48 h guard; (3) `localhost` SMTP host cost ~2 s per e-mail on Windows (IPv6 first) → `127.0.0.1`; (4) OTP countdown started 1 s high |

## 7. Configuration

| Variable | Default | Purpose |
|---|---|---|
| `NOTIFICATIONS_ENABLED` | false (local: true) | relay + dispatcher |
| `EMAIL_PROVIDER` | disabled (local: smtp) | `disabled` / `smtp` / `ses` |
| `EMAIL_FROM`, `EMAIL_REPLY_TO` | `UNAVORA ANANT REAL ESTATE <Rahul.Shukla@uainfrarealestate.com>` | placeholders until verified in SES |
| `EMAIL_INTERNAL_RECIPIENTS` | — | extra staff alert addresses (directors come from the CRM) |
| `MAIL_HOST`, `MAIL_PORT` | 127.0.0.1, 1025 (local) | Mailpit |
| `SES_ENABLED` | **false** | must be true for `EMAIL_PROVIDER=ses` |
| `SES_REGION`, `SES_CONFIGURATION_SET`, `SES_SNS_TOPIC_ARN` | ap-south-1, —, — | SES sending + events |
| `WHATSAPP_PROVIDER` | disabled (local: mock) | `disabled` / `mock` / `meta` |
| `WHATSAPP_ENABLED` | **false** | must be true for `meta` |
| `WHATSAPP_PHONE_NUMBER_ID`, `WHATSAPP_ACCESS_TOKEN`, `WHATSAPP_APP_SECRET`, `WHATSAPP_VERIFY_TOKEN` | — | Meta (secrets manager only) |
| `WHATSAPP_SENDER_NUMBER`, `WHATSAPP_INTERNAL_ALERT_RECIPIENTS` | — | separate settings; alerts may not go to the sender |
| `WHATSAPP_OTP_MODE` | disabled (local/test: mock) | `meta` for real OTP |
| `max-event-age-hours` | 48 | backlog guard |

## 8. Local commands

```powershell
docker compose up -d postgres mailpit
```
```powershell
java -Xmx448m -jar services\api\target\unavora-api-0.1.0-SNAPSHOT.jar --spring.profiles.active=local
```
Web: see README §3. Mailpit inbox: http://localhost:8025 · API http://localhost:8080 · site http://localhost:3000 ·
Swagger http://localhost:8080/swagger-ui.html. Tests: `mvn -B verify` (API), `node node_modules/@playwright/test/cli.js test e2e/communication.spec.ts` (web).

## 9. Full Playwright regression

Full suite (mobile + desktop, local stack with the new API and web build): **96 passed, 13 skipped (by design), 5 failed**.
The PC went to sleep during this run (test durations of 24 min, 17 h and 3.4 days for tests that normally take seconds),
which explains four failures; the fifth (`showcase.spec` mobile, 5.9 s) did not reproduce. Re-run of all five affected
spec files: **51 passed, 7 skipped, 0 failed** (4.5 min), and `showcase.spec` on mobile 3 × repeated: 9 passed.
No existing test was disabled or skipped to obtain these results. Changes made to existing specs in this work:
none for the communication system (earlier, for the stepped carousel: selectors only).

## 10. Known limitations

- No live delivery has been tested: no SES identity, no Meta number, no public webhook URL. "Accepted" in Mailpit/mock
  is not provider delivery; delivered/read states were tested only with signed simulated webhooks.
- Hindi notification wording is a DRAFT (native-speaker review pending); WhatsApp templates must be approved by Meta in
  both languages before use, and their final wording must match the parameter order in `Templates.java`.
- Customers who only used a public form (unverified number) receive e-mail only, never WhatsApp.
- If a provider accepts a message and the worker crashes before recording it, the reclaimed job can be sent twice
  (at-least-once delivery; documented trade-off).
- Inbound WhatsApp messages (e.g. "STOP") are stored only as webhook events; no automatic opt-out handling yet.
- SES account-level suspension is treated as retryable; prolonged suspension ends in `dead` jobs.
- Staff screens for the delivery log / retry / suppression list are not built (data and API are in place).

## 11. Live activation (only after your separate approval)

**Amazon SES:** (1) AWS account; SES in `ap-south-1`; create domain identity `uainfrarealestate.com` → add the 3 DKIM
CNAMEs in Hostinger DNS (DNS change — approval); optional custom MAIL FROM. (2) Configuration set with an event
destination → SNS topic → HTTPS subscription `https://<api-host>/webhooks/ses`. (3) IAM role/user with only
`ses:SendEmail` on the identity + configuration set ARNs. (4) Sandbox test to verified addresses you control, then request
production access. (5) Set `EMAIL_PROVIDER=ses`, `SES_ENABLED=true`, `SES_CONFIGURATION_SET`, `SES_SNS_TOPIC_ARN`.
**Meta WhatsApp:** (1) Business verification, WhatsApp Business Account, register the sender number. (2) System-user
permanent token, app secret, verify token. (3) Create and get approval for `unavora_otp_login` (authentication,
copy-code) and the utility templates `unavora_enquiry_received`, `unavora_callback_requested`,
`unavora_site_visit_requested`, `unavora_visit_scheduled`, `unavora_visit_rescheduled`, `unavora_visit_cancelled`,
`unavora_internal_new_lead` (en + hi; parameters as in `Templates.java`). (4) Webhook URL `https://<api-host>/webhooks/whatsapp`
subscribed to `messages`. (5) Test with Meta test recipients first. (6) Set `WHATSAPP_PROVIDER=meta`, `WHATSAPP_ENABLED=true`,
credentials, `WHATSAPP_OTP_MODE=meta`, internal alert numbers.

**Recurring cost (estimate; check official pricing before go-live):** SES ≈ US$0.10 per 1,000 e-mails (+ data transfer);
SNS HTTPS notifications ≈ US$0.60 per million; WhatsApp authentication/utility messages ≈ ₹0.115 each in India
(MASTER_PLAN §5), service-window replies free, marketing not used. At 1,000 enquiries/month (~3 e-mails + 2 WhatsApp
each): e-mail < US$1, WhatsApp ≈ ₹230.

**Production checklist:** secrets in a secret manager; `SITE_URL` set to the real domain; Hindi wording reviewed;
templates approved; DKIM verified; SNS subscription confirmed; webhook endpoints reachable over HTTPS; `max-event-age-hours`
reviewed; first live message to an owner-controlled recipient; monitoring of `dead`/`failed` jobs.

## 12. Rollback

Set `NOTIFICATIONS_ENABLED=false` (events wait in the outbox, nothing is sent) and/or `EMAIL_PROVIDER=disabled`,
`WHATSAPP_PROVIDER=disabled`, `WHATSAPP_OTP_MODE=mock|disabled`. The code change is self-contained (revert the commit);
V22 is additive and can stay in place for older code (old code never reads the new columns; the widened status check
accepts every old status except `provider_accepted`, which old code never wrote). No data migration to undo.
