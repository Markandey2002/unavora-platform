package com.unavora.notifications.internal;

import com.unavora.customers.api.CustomerSessions;
import com.unavora.notifications.api.WhatsAppProvider;
import com.unavora.notifications.internal.whatsapp.MockWhatsAppProvider;
import com.unavora.platform.ApiException;
import com.unavora.platform.PhoneNumbers;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Signed-in customers see the service messages sent to THEM (ownership: {@code notification_jobs.customer_id} equals
 * the session's customer; internal alerts are never listed). Addresses are masked; message bodies are not returned.
 * Reached only through the Next.js BFF (service credential + customer session header).
 */
@RestController
class CustomerNotificationsController {

    record Item(UUID id, String template, String channel, String to, String status, OffsetDateTime createdAt,
                OffsetDateTime acceptedAt, OffsetDateTime deliveredAt, OffsetDateTime readAt) {}

    record MockItem(String messageId, String to, String template, String language, List<String> params) {}

    private final CustomerSessions sessions;
    private final JdbcClient jdbc;
    private final WhatsAppProvider whatsapp;

    CustomerNotificationsController(CustomerSessions sessions, JdbcClient jdbc, WhatsAppProvider whatsapp) {
        this.sessions = sessions;
        this.jdbc = jdbc;
        this.whatsapp = whatsapp;
    }

    @GetMapping("/internal/v1/customer/notifications")
    List<Item> mine(@RequestHeader(value = CustomerSessions.HEADER, required = false) String session) {
        UUID customerId = sessions.require(session);
        return jdbc.sql("""
                SELECT id, template_code, channel, recipient, status, created_at, accepted_at, delivered_at, read_at
                FROM notification_jobs WHERE customer_id = :c AND audience = 'customer'
                ORDER BY created_at DESC LIMIT 50""")
                .param("c", customerId)
                .query((rs, n) -> new Item(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        mask(rs.getString(3), rs.getString(4)), rs.getString(5), rs.getObject(6, OffsetDateTime.class),
                        rs.getObject(7, OffsetDateTime.class), rs.getObject(8, OffsetDateTime.class), rs.getObject(9, OffsetDateTime.class)))
                .list();
    }

    /** LOCAL/TEST ONLY: what the mock WhatsApp provider accepted for a number (404 unless the provider is the mock). */
    @GetMapping("/internal/v1/dev/mock-whatsapp/messages")
    List<MockItem> mockMessages(@RequestParam String phone) {
        if (!(whatsapp instanceof MockWhatsAppProvider mock)) throw new ApiException(HttpStatus.NOT_FOUND, "not_found", "Mock WhatsApp is not active");
        String to = PhoneNumbers.toE164(phone);
        return mock.sent().stream().filter(s -> s.message().toE164().equals(to))
                .map(s -> new MockItem(s.messageId(), WhatsAppProvider.mask(to), s.message().template(), s.message().language(),
                        s.message().category() == WhatsAppProvider.Category.AUTHENTICATION ? List.of() : s.message().bodyParams()))
                .toList();
    }

    static String mask(String channel, String address) {
        if (address == null) return null;
        if ("email".equals(channel)) {
            int at = address.indexOf('@');
            return at <= 1 ? "***" + address.substring(Math.max(at, 0)) : address.charAt(0) + "***" + address.substring(at);
        }
        return WhatsAppProvider.mask(address);
    }
}
