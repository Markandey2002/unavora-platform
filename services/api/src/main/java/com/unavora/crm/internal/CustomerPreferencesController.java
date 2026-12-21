package com.unavora.crm.internal;

import com.unavora.customers.api.CustomerSessions;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Customer contact preferences (signed-in customers, through the BFF).
 *  - Service contact (about the customer's own requests) and marketing are separate consents (append-only history in
 *    customer_consents; the latest row per purpose is current).
 *  - This release lets a customer WITHDRAW marketing consent at any time; it never grants marketing consent (that is
 *    asked, with its own wording, on the enquiry forms) and no marketing message is sent anyway.
 */
@RestController
@RequestMapping("/internal/v1/customer/preferences")
class CustomerPreferencesController {

    record Consent(String purpose, boolean granted, OffsetDateTime recordedAt) {}
    record Preferences(boolean serviceContact, boolean marketing, List<Consent> history) {}

    static final List<String> MARKETING = List.of("marketing_whatsapp", "marketing_email", "marketing_sms");

    private final CustomerSessions sessions;
    private final LeadWriter leads;
    private final JdbcClient jdbc;

    CustomerPreferencesController(CustomerSessions sessions, LeadWriter leads, JdbcClient jdbc) {
        this.sessions = sessions;
        this.leads = leads;
        this.jdbc = jdbc;
    }

    @GetMapping
    Preferences get(@RequestHeader(value = CustomerSessions.HEADER, required = false) String session) {
        return load(sessions.require(session));
    }

    /** Withdraws every marketing consent (WhatsApp, e-mail, SMS). Idempotent. */
    @PostMapping("/marketing/withdraw")
    @Transactional
    Preferences withdrawMarketing(@RequestHeader(value = CustomerSessions.HEADER, required = false) String session) {
        UUID customerId = sessions.require(session);
        for (String purpose : MARKETING) {
            Boolean current = latest(customerId, purpose);
            if (current == null || current) leads.recordConsent(customerId, purpose, false, "account_preferences");
        }
        jdbc.sql("""
                INSERT INTO audit_logs (actor_label, action, entity_type, entity_id)
                VALUES ('customer', 'customer.marketing_withdrawn', 'customer', :id)""").param("id", customerId.toString()).update();
        return load(customerId);
    }

    private Preferences load(UUID customerId) {
        List<Consent> history = jdbc.sql("""
                SELECT purpose, granted, recorded_at FROM customer_consents WHERE customer_id = :c
                ORDER BY recorded_at DESC, id DESC LIMIT 50""")
                .param("c", customerId)
                .query((rs, n) -> new Consent(rs.getString(1), rs.getBoolean(2), rs.getObject(3, OffsetDateTime.class))).list();
        boolean service = Boolean.TRUE.equals(latest(customerId, "service_contact"));
        boolean marketing = MARKETING.stream().anyMatch(p -> Boolean.TRUE.equals(latest(customerId, p)));
        return new Preferences(service, marketing, history);
    }

    private Boolean latest(UUID customerId, String purpose) {
        return jdbc.sql("""
                SELECT granted FROM customer_consents WHERE customer_id = :c AND purpose = :p
                ORDER BY recorded_at DESC, id DESC LIMIT 1""")
                .param("c", customerId).param("p", purpose).query(Boolean.class).optional().orElse(null);
    }
}
