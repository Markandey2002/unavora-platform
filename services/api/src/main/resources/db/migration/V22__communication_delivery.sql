-- V22: email + WhatsApp delivery on top of the V6 transactional outbox (docs/COMMUNICATION_GAP_REPORT.md §4).
-- Additive: no table is dropped or renamed; existing rows are kept. The only replaced object is the
-- notification_jobs status CHECK, widened to tell provider acceptance apart from real delivery.
--
-- Job states
--   queued     waiting to be sent (first try or a scheduled retry, see next_attempt_at)
--   sending    claimed by a worker (lease in locked_until; an expired lease is reclaimed after a restart)
--   accepted   provider accepted the request and returned a message id — NOT proof of delivery
--   sent       provider reports the message left its platform (WhatsApp "sent")
--   delivered  provider delivery report (WhatsApp "delivered", SES "Delivery")
--   read       WhatsApp read receipt
--   failed     permanent failure (invalid recipient, rejected template, bounce, complaint, provider delivery failure)
--   dead       retryable errors until max_attempts was reached (dead letter; staff can re-queue)
--   suppressed not sent on purpose (no consent, suppression list, channel disabled)
--   cancelled  withdrawn before sending

UPDATE notification_jobs SET status = 'accepted' WHERE status = 'provider_accepted';
ALTER TABLE notification_jobs DROP CONSTRAINT ck_notification_jobs_status;
ALTER TABLE notification_jobs ADD CONSTRAINT ck_notification_jobs_status
    CHECK (status IN ('queued','sending','accepted','sent','delivered','read','failed','dead','suppressed','cancelled'));

ALTER TABLE notification_jobs
    ADD COLUMN customer_id     uuid REFERENCES customers(id) ON DELETE SET NULL,   -- customer messages (ownership)
    ADD COLUMN user_id         uuid REFERENCES users(id) ON DELETE SET NULL,       -- internal alerts to a staff user
    ADD COLUMN audience        varchar(10) NOT NULL DEFAULT 'customer',
    ADD COLUMN locale          char(2) NOT NULL DEFAULT 'en',
    ADD COLUMN payload_json    text,                                               -- template variables, fixed at planning
    ADD COLUMN next_attempt_at timestamptz NOT NULL DEFAULT now(),
    ADD COLUMN locked_until    timestamptz,
    ADD COLUMN max_attempts    smallint NOT NULL DEFAULT 6,
    ADD COLUMN error_code      varchar(60),
    ADD COLUMN accepted_at     timestamptz,
    ADD COLUMN sent_at         timestamptz,
    ADD COLUMN delivered_at    timestamptz,
    ADD COLUMN read_at         timestamptz,
    ADD COLUMN failed_at       timestamptz,
    ADD CONSTRAINT ck_notification_jobs_audience CHECK (audience IN ('customer','internal')),
    ADD CONSTRAINT ck_notification_jobs_locale CHECK (locale IN ('en','hi')),
    ADD CONSTRAINT ck_notification_jobs_attempts CHECK (attempts >= 0 AND max_attempts BETWEEN 1 AND 20);

-- Dispatcher scan: due queued jobs and expired leases.
CREATE INDEX idx_notification_jobs_due ON notification_jobs (next_attempt_at) WHERE status IN ('queued','sending');
CREATE INDEX idx_notification_jobs_customer ON notification_jobs (customer_id, created_at DESC) WHERE customer_id IS NOT NULL;
-- Webhooks find a job by the provider's message id.
CREATE UNIQUE INDEX uq_notification_jobs_provider_msg ON notification_jobs (provider, provider_message_id)
    WHERE provider_message_id IS NOT NULL;

ALTER TABLE notification_logs ADD COLUMN source varchar(15) NOT NULL DEFAULT 'worker';
ALTER TABLE notification_logs ADD CONSTRAINT ck_notification_logs_source CHECK (source IN ('worker','webhook','staff','system'));

-- Relay retries for outbox rows (attempts/next_attempt_at already exist on outbox_events).
ALTER TABLE outbox_events ADD COLUMN last_error varchar(300);

-- Every inbound provider webhook, deduplicated by the provider's own event identity (replays are acknowledged and ignored).
CREATE TABLE webhook_events (
    id               bigserial PRIMARY KEY,
    provider         varchar(20)  NOT NULL,
    event_key        varchar(200) NOT NULL,
    event_type       varchar(60),
    payload_json     text NOT NULL,
    received_at      timestamptz NOT NULL DEFAULT now(),
    processed_at     timestamptz,
    outcome          varchar(30),
    CONSTRAINT uq_webhook_events UNIQUE (provider, event_key),
    CONSTRAINT ck_webhook_events_provider CHECK (provider IN ('whatsapp','ses'))
);

-- Addresses that must not receive messages (bounces, complaints, opt-outs). Only a hash of the address is stored.
CREATE TABLE suppression_list (
    channel      varchar(15) NOT NULL,
    address_hash bytea       NOT NULL,
    reason       varchar(30) NOT NULL,
    source       varchar(30) NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (channel, address_hash),
    CONSTRAINT ck_suppression_channel CHECK (channel IN ('email','whatsapp')),
    CONSTRAINT ck_suppression_reason CHECK (reason IN ('bounce','complaint','opt_out','invalid','manual'))
);

-- OTP delivery state, separate from verification state (a code can be valid while its message is still in transit).
ALTER TABLE phone_verifications
    ADD COLUMN delivery_status varchar(15) NOT NULL DEFAULT 'accepted',   -- rows before V22 were all handed to the mock
    ADD COLUMN delivery_error  varchar(60),
    ADD CONSTRAINT ck_phone_verif_delivery CHECK (delivery_status IN ('pending','accepted','sent','delivered','read','failed'));
ALTER TABLE phone_verifications ALTER COLUMN delivery_status SET DEFAULT 'pending';
CREATE UNIQUE INDEX uq_phone_verif_provider_msg ON phone_verifications (provider, provider_message_id)
    WHERE provider_message_id IS NOT NULL;
