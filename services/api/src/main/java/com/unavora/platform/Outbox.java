package com.unavora.platform;

import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Writes a transactional outbox event in the CALLER's transaction: the event exists if and only if the business change
 * committed. The notification relay (notifications module) turns events into messages later, so a provider outage never
 * blocks or rolls back the business action. Payloads carry identifiers only, never personal data.
 */
@Component
public class Outbox {
    private final JdbcClient jdbc;

    public Outbox(JdbcClient jdbc) { this.jdbc = jdbc; }

    /** @param dedupeKey unique per real-world occurrence; a second publish with the same key is ignored */
    public void publish(String aggregateType, String aggregateId, String eventType, Map<String, String> ids, String dedupeKey) {
        jdbc.sql("""
                INSERT INTO outbox_events (aggregate_type, aggregate_id, event_type, payload_json, dedupe_key)
                VALUES (:at, :id, :t, :p, :d) ON CONFLICT (dedupe_key) DO NOTHING""")
                .param("at", aggregateType).param("id", aggregateId).param("t", eventType)
                .param("p", json(ids)).param("d", dedupeKey).update();
    }

    /** Flat JSON object of string values (identifiers and codes only). */
    public static String json(Map<String, String> ids) {
        return ids.entrySet().stream()
                .map(e -> quote(e.getKey()) + ":" + (e.getValue() == null ? "null" : quote(e.getValue())))
                .collect(Collectors.joining(",", "{", "}"));
    }

    private static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                default -> { if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c); }
            }
        }
        return b.append('"').toString();
    }
}
