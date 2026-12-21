package com.unavora.notifications.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EmailRendererTest {
    final EmailRenderer r = new EmailRenderer("https://example.test/");
    final Map<String, String> data = Map.of("name", "Asha <script>alert(1)</script>", "reference", "LEAD-000042",
            "requestType", "Callback request", "property", "3 BHK & terrace", "visitTime", "Sat 21 Nov 2026, 11:00 am IST",
            "customer", "Asha", "source", "website_public", "stage", "won", "phoneLast4", "5678", "leadId", "abc");

    @Test
    void everyTemplateRendersInEnglishAndHindiWithHtmlAndPlainText() {
        Map<String, String> plain = new java.util.HashMap<>(data);
        plain.put("name", "Asha Verma");   // the escaping test below covers markup in values
        for (String code : Templates.ALL.keySet()) {
            for (String lang : new String[]{"en", "hi"}) {
                EmailRenderer.Rendered x = r.render(code, lang, plain);
                assertFalse(x.subject().isBlank(), code);
                assertTrue(x.html().startsWith("<!doctype html>"), code);
                assertTrue(x.html().contains("max-width:600px"), "responsive single column " + code);
                assertTrue(x.html().contains("name=\"viewport\""), code);
                assertFalse(x.text().contains("<"), "plain text has no markup " + code);
                assertFalse(x.html().contains("{"), "no unfilled placeholder " + code);
            }
        }
    }

    @Test
    void valuesAreEscapedInHtml() {
        var x = r.render("customer.callback_requested", "en", data);
        assertFalse(x.html().contains("<script>"));
        assertTrue(x.html().contains("Asha &lt;script&gt;"));
        assertTrue(x.html().contains("LEAD-000042"));
        assertTrue(x.text().contains("Reference: LEAD-000042"));
        assertTrue(x.html().contains("https://example.test/en/account"));
    }

    @Test
    void hindiForCustomersEnglishForInternalAlerts() {
        assertTrue(r.render("customer.enquiry_received", "hi", data).subject().contains("पूछताछ"));
        var internal = r.render("internal.new_lead", "hi", data);
        assertEquals("New Callback request - LEAD-000042", internal.subject());
        assertTrue(internal.html().contains("https://example.test/en/staff/leads/abc"));
        assertFalse(internal.html().contains("Manage your contact preferences"));
    }

    @Test
    void backoffGrowsAndIsBounded() {
        assertEquals(Duration.ofMinutes(1), NotificationWorker.backoff(1));
        assertEquals(Duration.ofMinutes(5), NotificationWorker.backoff(2));
        assertEquals(Duration.ofHours(12), NotificationWorker.backoff(5));
        assertEquals(Duration.ofHours(12), NotificationWorker.backoff(50));
    }
}
