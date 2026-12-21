package com.unavora.notifications.internal;

import com.unavora.notifications.api.EmailProvider;
import com.unavora.notifications.api.ProviderException;
import com.unavora.notifications.api.WhatsAppProvider;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;

/**
 * The notification worker inside the API process (no extra service, no Redis/Kafka).
 *
 * <b>Relay</b> (outbox_events → notification_jobs): one event per short transaction, claimed with
 * {@code FOR UPDATE SKIP LOCKED} so any number of API instances can run it. Jobs are inserted with
 * {@code ON CONFLICT DO NOTHING} on the V6 unique key (event, channel, recipient, template) and the event is recorded in
 * {@code processed_events}: replaying an event can never create a second message. Planning errors are retried with
 * back-off and finally mark the event {@code failed} with the error.
 *
 * <b>Dispatcher</b> (notification_jobs → providers): claims due jobs by setting {@code sending} + a lease
 * ({@code locked_until}) in a short transaction, then calls the provider with NO transaction or lock held. The result
 * is written in a second short transaction. A worker that dies mid-send leaves {@code sending} with an expired lease;
 * the job is reclaimed on the next run (restart recovery). Retryable errors back off exponentially
 * (1 min, 5 min, 30 min, 2 h, 12 h) up to {@code max_attempts}, then the job is {@code dead}; permanent errors are
 * {@code failed}. Every state change is logged in {@code notification_logs}.
 *
 * <b>Transport</b>: the database poller is the only transport today. Replacing it with SQS later means publishing the
 * claimed event ids to a queue in {@link #relayOnce()} — CRM modules keep writing the outbox unchanged.
 */
@Component
class NotificationWorker {
    private static final Logger log = LoggerFactory.getLogger(NotificationWorker.class);
    static final String RELAY = "notification-relay";
    static final Duration[] BACKOFF = {Duration.ofMinutes(1), Duration.ofMinutes(5), Duration.ofMinutes(30), Duration.ofHours(2), Duration.ofHours(12)};

    record Claimed(UUID id, String channel, String audience, String recipient, String template, String locale,
                   String payload, int attempts, int maxAttempts) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final NotificationPlanner planner;
    private final EmailRenderer renderer;
    private final EmailProvider email;
    private final WhatsAppProvider whatsapp;
    private final NotificationsConfig.Settings settings;

    NotificationWorker(JdbcClient jdbc, TransactionTemplate tx, NotificationPlanner planner, EmailRenderer renderer,
                       EmailProvider email, WhatsAppProvider whatsapp, NotificationsConfig.Settings settings) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.planner = planner;
        this.renderer = renderer;
        this.email = email;
        this.whatsapp = whatsapp;
        this.settings = settings;
    }

    @Scheduled(fixedDelayString = "${unavora.notifications.poll-ms:5000}", initialDelayString = "${unavora.notifications.poll-ms:5000}")
    void tick() {
        if (!settings.enabled()) return;   // worker off: events simply wait in the outbox
        try {
            relayOnce();
            dispatchOnce();
        } catch (RuntimeException e) {
            log.warn("Notification worker run failed: {}", e.getClass().getSimpleName());
        }
    }

    // ================================================================ relay

    /** @return number of events processed */
    int relayOnce() {
        int done = 0;
        for (int i = 0; i < settings.batchSize(); i++) {
            Boolean any;
            try {
                any = tx.execute(s -> relayOne());
            } catch (RuntimeException e) {
                // unexpected database error on the oldest due event: push it back so later events are not blocked
                tx.executeWithoutResult(s -> jdbc.sql("""
                        UPDATE outbox_events SET attempts = attempts + 1, last_error = :err,
                               status = CASE WHEN attempts + 1 >= :max THEN 'failed' ELSE 'pending' END,
                               next_attempt_at = now() + interval '1 minute'
                        WHERE id = (SELECT id FROM outbox_events WHERE status = 'pending' AND next_attempt_at <= now()
                                    ORDER BY created_at LIMIT 1 FOR UPDATE SKIP LOCKED)""")
                        .param("err", e.getClass().getSimpleName()).param("max", settings.maxAttempts()).update());
                any = true;
            }
            if (!Boolean.TRUE.equals(any)) break;
            done++;
        }
        return done;
    }

    private boolean relayOne() {
        record Ev(UUID id, String type, String payload, int attempts, boolean stale) {}
        var ev = jdbc.sql("""
                SELECT id, event_type, payload_json, attempts, created_at < now() - CAST(:age AS interval) AS stale FROM outbox_events
                WHERE status = 'pending' AND next_attempt_at <= now() AND (locked_until IS NULL OR locked_until < now())
                ORDER BY created_at LIMIT 1 FOR UPDATE SKIP LOCKED""")
                .param("age", settings.maxEventAge().toSeconds() + " seconds")
                .query((rs, n) -> new Ev(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getBoolean(5))).optional();
        if (ev.isEmpty()) return false;
        Ev e = ev.get();
        if (e.stale()) {
            // Backlog guard: an event older than max-event-age (default 48 h) is closed WITHOUT messages, so switching
            // the worker on (or recovering from a long outage) never messages people about old events.
            jdbc.sql("INSERT INTO processed_events (consumer_name, event_id, outcome) VALUES (:c, :e, 'stale') ON CONFLICT DO NOTHING")
                    .param("c", RELAY).param("e", e.id()).update();
            jdbc.sql("UPDATE outbox_events SET status = 'published', published_at = now(), last_error = 'skipped: older than max-event-age' WHERE id = :id")
                    .param("id", e.id()).update();
            return true;
        }
        boolean seen = jdbc.sql("SELECT EXISTS (SELECT 1 FROM processed_events WHERE consumer_name = :c AND event_id = :e)")
                .param("c", RELAY).param("e", e.id()).query(Boolean.class).single();
        if (seen) {   // already expanded (e.g. replayed or re-opened event): close it, create nothing
            jdbc.sql("UPDATE outbox_events SET status = 'published', published_at = coalesce(published_at, now()) WHERE id = :id").param("id", e.id()).update();
            return true;
        }
        List<NotificationPlanner.Job> jobs;
        try {
            jobs = planner.plan(e.type(), e.payload());
        } catch (RuntimeException ex) {
            int attempts = e.attempts() + 1;
            boolean giveUp = attempts >= settings.maxAttempts();
            jdbc.sql("""
                    UPDATE outbox_events SET attempts = :a, last_error = :err, status = :st,
                           next_attempt_at = now() + CAST(:wait AS interval) WHERE id = :id""")
                    .param("a", attempts).param("err", ex.getClass().getSimpleName()).param("st", giveUp ? "failed" : "pending")
                    .param("wait", backoff(attempts).toSeconds() + " seconds").param("id", e.id()).update();
            return true;
        }
        jdbc.sql("INSERT INTO processed_events (consumer_name, event_id) VALUES (:c, :e)").param("c", RELAY).param("e", e.id()).update();
        for (NotificationPlanner.Job j : jobs) {
            UUID jobId = jdbc.sql("""
                    INSERT INTO notification_jobs (event_id, channel, recipient, template_code, status, customer_id, user_id, audience,
                                                   locale, payload_json, max_attempts)
                    VALUES (:e, :ch, :r, :t, :st, :c, :u, :aud, :loc, :p, :max)
                    ON CONFLICT (event_id, channel, recipient, template_code) DO NOTHING RETURNING id""")
                    .param("e", e.id()).param("ch", j.channel()).param("r", j.recipient()).param("t", j.template())
                    .param("st", suppressed(j.channel(), j.recipient()) ? "suppressed" : "queued")
                    .param("c", j.customerId()).param("u", j.userId()).param("aud", j.audience()).param("loc", j.locale())
                    .param("p", NotificationPlanner.JSON.writeValueAsString(j.data())).param("max", settings.maxAttempts())
                    .query(UUID.class).optional().orElse(null);
            if (jobId != null) logState(jobId, suppressed(j.channel(), j.recipient()) ? "suppressed" : "queued", "planned from " + e.type(), "worker");
        }
        jdbc.sql("UPDATE outbox_events SET status = 'published', published_at = now(), attempts = attempts + 1 WHERE id = :id")
                .param("id", e.id()).update();
        return true;
    }

    // ================================================================ dispatcher

    /** @return number of jobs attempted */
    int dispatchOnce() {
        List<Claimed> claimed = tx.execute(s -> jdbc.sql("""
                UPDATE notification_jobs j SET status = 'sending', attempts = j.attempts + 1,
                       locked_until = now() + CAST(:lease AS interval)
                WHERE j.id IN (SELECT id FROM notification_jobs
                               WHERE (status = 'queued' AND next_attempt_at <= now())
                                  OR (status = 'sending' AND locked_until < now())
                               ORDER BY next_attempt_at LIMIT :n FOR UPDATE SKIP LOCKED)
                RETURNING j.id, j.channel, j.audience, j.recipient, j.template_code, j.locale, j.payload_json, j.attempts, j.max_attempts""")
                .param("lease", settings.lease().toSeconds() + " seconds").param("n", settings.batchSize())
                .query((rs, n) -> new Claimed(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getString(7), rs.getInt(8), rs.getInt(9)))
                .list());
        if (claimed == null) return 0;
        for (Claimed c : claimed) send(c);
        return claimed.size();
    }

    private void send(Claimed c) {
        // No transaction and no row lock here: the provider call can be slow.
        try {
            Templates.Def def = Templates.find(c.template()).orElseThrow(() -> new ProviderException("unknown_template", false, "Unknown template"));
            if (def.category() == WhatsAppProvider.Category.MARKETING) throw new ProviderException("marketing_disabled", false, "Marketing is disabled in this release");
            if (suppressed(c.channel(), c.recipient())) { finish(c, "suppressed", null, null, "suppression_list", "address is on the suppression list"); return; }
            Map<String, String> data = c.payload() == null ? Map.of() : NotificationPlanner.JSON.readValue(c.payload(), new TypeReference<Map<String, String>>() {});
            String provider, messageId;
            switch (c.channel()) {
                case "email" -> {
                    EmailRenderer.Rendered r = renderer.render(c.template(), c.locale(), data);
                    EmailProvider.Accepted a = email.send(new EmailProvider.Email(c.recipient(), r.subject(), r.html(), r.text(), c.id().toString()));
                    provider = a.provider(); messageId = a.messageId();
                }
                case "whatsapp" -> {
                    if (!def.whatsApp()) throw new ProviderException("no_whatsapp_template", false, "No WhatsApp template for " + c.template());
                    List<String> params = new ArrayList<>();
                    for (String k : def.whatsAppParams()) params.add(data.getOrDefault(k, "-"));
                    WhatsAppProvider.Accepted a = whatsapp.send(new WhatsAppProvider.TemplateMessage(c.recipient(), def.whatsAppTemplate(),
                            c.locale(), def.category(), params, null));
                    provider = a.provider(); messageId = a.messageId();
                }
                default -> throw new ProviderException("unsupported_channel", false, "Channel " + c.channel() + " is not supported");
            }
            finish(c, "accepted", provider, messageId, null, "accepted by " + provider);
        } catch (ProviderException e) {
            if (e.retryable() && c.attempts() < c.maxAttempts()) {
                Duration wait = backoff(c.attempts());
                tx.executeWithoutResult(s -> {
                    jdbc.sql("""
                            UPDATE notification_jobs SET status = 'queued', locked_until = NULL, error_code = :code, last_error = :err,
                                   next_attempt_at = now() + CAST(:wait AS interval) WHERE id = :id AND status = 'sending'""")
                            .param("code", e.code()).param("err", trim(e.getMessage())).param("wait", wait.toSeconds() + " seconds")
                            .param("id", c.id()).update();
                    logState(c.id(), "queued", "retry " + c.attempts() + "/" + c.maxAttempts() + " in " + wait.toMinutes() + " min: " + e.code(), "worker");
                });
            } else {
                finish(c, e.retryable() ? "dead" : ("channel_disabled".equals(e.code()) ? "suppressed" : "failed"), null, null, e.code(), trim(e.getMessage()));
            }
        } catch (RuntimeException e) {   // rendering/data bug: never loop forever
            finish(c, "failed", null, null, "internal_error", e.getClass().getSimpleName());
        }
    }

    private void finish(Claimed c, String status, String provider, String messageId, String code, String detail) {
        tx.executeWithoutResult(s -> {
            jdbc.sql("""
                    UPDATE notification_jobs SET status = :st, locked_until = NULL, provider = coalesce(:prov, provider),
                           provider_message_id = coalesce(:msg, provider_message_id), error_code = :code,
                           last_error = CASE WHEN :st IN ('failed','dead') THEN :detail ELSE last_error END,
                           accepted_at = CASE WHEN :st = 'accepted' THEN now() ELSE accepted_at END,
                           failed_at = CASE WHEN :st IN ('failed','dead') THEN now() ELSE failed_at END
                    WHERE id = :id AND status = 'sending'""")
                    .param("st", status).param("prov", provider).param("msg", messageId).param("code", code)
                    .param("detail", detail).param("id", c.id()).update();
            logState(c.id(), status, detail, "worker");
        });
    }

    // ================================================================ helpers

    void logState(UUID jobId, String status, String detail, String source) {
        jdbc.sql("INSERT INTO notification_logs (job_id, status, detail, source) VALUES (:j, :s, :d, :src)")
                .param("j", jobId).param("s", status).param("d", trim(detail)).param("src", source).update();
    }

    boolean suppressed(String channel, String address) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM suppression_list WHERE channel = :c AND address_hash = :h)")
                .param("c", channel).param("h", addressHash(address)).query(Boolean.class).single();
    }

    static byte[] addressHash(String address) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(address.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static Duration backoff(int attempt) { return BACKOFF[Math.min(Math.max(attempt, 1), BACKOFF.length) - 1]; }

    private static String trim(String s) { return s == null ? null : s.length() > 480 ? s.substring(0, 480) : s; }
}
