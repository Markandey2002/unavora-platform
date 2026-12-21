package com.unavora.notifications.internal;

import com.unavora.notifications.api.WhatsAppProvider.Category;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Catalogue of notification templates. One code = one business message; it can be delivered by e-mail and, where a
 * Meta-approved template exists, by WhatsApp.
 *
 * WhatsApp template names below must be created and approved in WhatsApp Manager (en + hi) before live use — see
 * docs/COMMUNICATION_IMPLEMENTATION_REPORT.md. {@code whatsAppParams} lists the payload keys for {{1}}, {{2}}, ….
 * There are no MARKETING templates in this release; the dispatcher refuses that category anyway.
 */
final class Templates {
    private Templates() {}

    record Def(String code, Category category, String ctaPath, List<String> detailKeys, String whatsAppTemplate,
               List<String> whatsAppParams) {
        boolean whatsApp() { return whatsAppTemplate != null; }
        boolean internal() { return code.startsWith("internal."); }
    }

    private static Def email(String code, String cta, List<String> details) {
        return new Def(code, Category.UTILITY, cta, details, null, List.of());
    }

    private static Def both(String code, String cta, List<String> details, String wa, List<String> waParams) {
        return new Def(code, Category.UTILITY, cta, details, wa, waParams);
    }

    /** WhatsApp authentication template for the one-time code (copy-code button). Not an e-mail. */
    static final String OTP_TEMPLATE_DEFAULT = "unavora_otp_login";

    static final Map<String, Def> ALL = Map.ofEntries(
            Map.entry("customer.registered", email("customer.registered", "/account", List.of())),
            Map.entry("customer.phone_verified", email("customer.phone_verified", "/account", List.of())),
            Map.entry("customer.enquiry_received", both("customer.enquiry_received", "/account", List.of("reference", "requestType", "property"),
                    "unavora_enquiry_received", List.of("name", "reference"))),
            Map.entry("customer.callback_requested", both("customer.callback_requested", "/account", List.of("reference", "property"),
                    "unavora_callback_requested", List.of("name", "reference"))),
            Map.entry("customer.site_visit_requested", both("customer.site_visit_requested", "/account", List.of("reference", "property"),
                    "unavora_site_visit_requested", List.of("name", "reference"))),
            Map.entry("customer.partner_application_received", email("customer.partner_application_received", null, List.of("reference"))),
            Map.entry("customer.property_submission_received", email("customer.property_submission_received", null, List.of("reference"))),
            Map.entry("customer.visit_scheduled", both("customer.visit_scheduled", "/account", List.of("reference", "property", "visitTime"),
                    "unavora_visit_scheduled", List.of("name", "visitTime", "reference"))),
            Map.entry("customer.visit_rescheduled", both("customer.visit_rescheduled", "/account", List.of("reference", "property", "visitTime"),
                    "unavora_visit_rescheduled", List.of("name", "visitTime", "reference"))),
            Map.entry("customer.visit_cancelled", both("customer.visit_cancelled", "/account", List.of("reference", "property"),
                    "unavora_visit_cancelled", List.of("name", "reference"))),
            Map.entry("customer.submission_approved", email("customer.submission_approved", null, List.of("reference"))),
            Map.entry("customer.submission_rejected", email("customer.submission_rejected", null, List.of("reference"))),
            Map.entry("internal.new_lead", both("internal.new_lead", "/staff/leads/{leadId}", List.of("reference", "requestType", "source", "property", "customer"),
                    "unavora_internal_new_lead", List.of("requestType", "reference"))),
            Map.entry("internal.lead_assigned", email("internal.lead_assigned", "/staff/leads/{leadId}", List.of("reference", "requestType", "customer"))),
            Map.entry("internal.lead_closed", email("internal.lead_closed", "/staff/leads/{leadId}", List.of("reference", "stage", "customer"))),
            Map.entry("internal.visit_scheduled", email("internal.visit_scheduled", "/staff/visits", List.of("reference", "property", "visitTime", "customer"))));

    static Optional<Def> find(String code) { return Optional.ofNullable(ALL.get(code)); }

    static Def get(String code) {
        return find(code).orElseThrow(() -> new IllegalArgumentException("Unknown template " + code));
    }
}
