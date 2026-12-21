package com.unavora.notifications.internal.webhooks;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Applies provider delivery reports to {@code notification_jobs} and {@code phone_verifications}. Only these reports can
 * move a message to sent / delivered / read / failed — an API "accepted" response never does.
 * States never move backwards (a late "sent" after "read" is ignored); "failed" does not overwrite delivered/read.
 * Every webhook item is first recorded in {@code webhook_events} under the provider's own event identity, so replays
 * and duplicate deliveries are acknowledged without changing anything.
 */
@Service
public class DeliveryStatusService {
    private static final List<String> ORDER = List.of("accepted", "sent", "delivered", "read");

    private final JdbcClient jdbc;

    public DeliveryStatusService(JdbcClient jdbc) { this.jdbc = jdbc; }

    /** @return false if this provider event was already received (duplicate) */
    @Transactional
    public boolean record(String provider, String eventKey, String eventType, String payload) {
        return jdbc.sql("""
                INSERT INTO webhook_events (provider, event_key, event_type, payload_json) VALUES (:p, :k, :t, :j)
                ON CONFLICT (provider, event_key) DO NOTHING""")
                .param("p", provider).param("k", eventKey).param("t", eventType).param("j", payload).update() == 1;
    }

    /**
     * @param provider    job provider name ({@code meta} / {@code ses}; the mock provider never receives webhooks)
     * @param status      sent | delivered | read | failed
     * @return number of jobs/verifications updated (0 = unknown message id)
     */
    @Transactional
    public int apply(String provider, String messageId, String status, String errorCode, String eventKey) {
        String webhookProvider = "meta".equals(provider) ? "whatsapp" : provider;
        if ("none".equals(status)) {   // informational event (e.g. SES Send, DeliveryDelay, transient bounce): recorded only
            jdbc.sql("UPDATE webhook_events SET processed_at = now(), outcome = 'recorded' WHERE provider = :p AND event_key = :k")
                    .param("p", webhookProvider).param("k", eventKey).update();
            return 0;
        }
        int n = 0;
        var job = jdbc.sql("SELECT id, status FROM notification_jobs WHERE provider = :p AND provider_message_id = :m FOR UPDATE")
                .param("p", provider).param("m", messageId)
                .query((rs, i) -> new Object[]{rs.getObject(1, java.util.UUID.class), rs.getString(2)}).optional();
        if (job.isPresent() && allowed((String) job.get()[1], status)) {
            jdbc.sql("""
                    UPDATE notification_jobs SET status = :s, error_code = coalesce(:e, error_code),
                           sent_at = CASE WHEN :s = 'sent' THEN now() ELSE sent_at END,
                           delivered_at = CASE WHEN :s = 'delivered' THEN now() ELSE delivered_at END,
                           read_at = CASE WHEN :s = 'read' THEN now() ELSE read_at END,
                           failed_at = CASE WHEN :s = 'failed' THEN now() ELSE failed_at END
                    WHERE id = :id""")
                    .param("s", status).param("e", errorCode).param("id", job.get()[0]).update();
            jdbc.sql("INSERT INTO notification_logs (job_id, status, detail, source) VALUES (:j, :s, :d, 'webhook')")
                    .param("j", job.get()[0]).param("s", status).param("d", provider + " report " + eventKey + (errorCode != null ? " (" + errorCode + ")" : ""))
                    .update();
            n++;
        }
        var otp = jdbc.sql("SELECT id, delivery_status FROM phone_verifications WHERE provider = :p AND provider_message_id = :m FOR UPDATE")
                .param("p", provider).param("m", messageId)
                .query((rs, i) -> new Object[]{rs.getObject(1, java.util.UUID.class), rs.getString(2)}).optional();
        if (otp.isPresent() && allowed((String) otp.get()[1], status)) {
            jdbc.sql("UPDATE phone_verifications SET delivery_status = :s, delivery_error = coalesce(:e, delivery_error) WHERE id = :id")
                    .param("s", status).param("e", errorCode).param("id", otp.get()[0]).update();
            n++;
        }
        jdbc.sql("UPDATE webhook_events SET processed_at = now(), outcome = :o WHERE provider = :p AND event_key = :k")
                .param("o", n > 0 ? "applied" : "unknown_message").param("p", webhookProvider).param("k", eventKey).update();
        return n;
    }

    /** Adds an address to the suppression list (hash only). */
    @Transactional
    public void suppress(String channel, String address, String reason, String source) {
        jdbc.sql("""
                INSERT INTO suppression_list (channel, address_hash, reason, source) VALUES (:c, :h, :r, :s)
                ON CONFLICT (channel, address_hash) DO NOTHING""")
                .param("c", channel).param("h", sha256(address)).param("r", reason).param("s", source).update();
    }

    static boolean allowed(String current, String next) {
        if ("failed".equals(next)) return !"delivered".equals(current) && !"read".equals(current) && !"failed".equals(current);
        int a = ORDER.indexOf(current), b = ORDER.indexOf(next);
        if (b < 0) return false;
        if (a < 0) return "sending".equals(current) || "queued".equals(current) || "pending".equals(current);   // report raced the send result
        return b > a;
    }

    static byte[] sha256(String address) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(address.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
