package com.unavora.notifications.internal;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns one outbox event into the concrete messages to send (one {@link Job} per recipient × channel × template).
 *
 * Rules (docs/COMMUNICATION_IMPLEMENTATION_REPORT.md §events):
 *  - customer messages only to an ACTIVE customer; enquiry/visit/submission messages only when the customer's latest
 *    {@code service_contact} consent is granted; account messages (welcome, phone verified) are service messages of
 *    the account itself;
 *  - customer WhatsApp only to a number the customer VERIFIED by one-time code; e-mail only to the stored address;
 *  - internal alerts: the assigned salesperson, otherwise every active director, plus the configured internal
 *    addresses/numbers (never the WhatsApp sender number — enforced in NotificationsConfig);
 *  - no marketing, ever, in this release.
 * Template variables are fixed at planning time and stored with the job, so a retry sends the same content.
 */
@Component
class NotificationPlanner {
    static final JsonMapper JSON = JsonMapper.builder().build();
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    record Job(String channel, String audience, String recipient, String template, String locale,
               UUID customerId, UUID userId, Map<String, String> data) {}

    private record Customer(UUID id, String name, String email, String lang, String whatsapp, boolean active) {}

    private final JdbcClient jdbc;
    private final EmailRenderer renderer;
    private final NotificationsConfig.Settings settings;

    NotificationPlanner(JdbcClient jdbc, EmailRenderer renderer, NotificationsConfig.Settings settings) {
        this.jdbc = jdbc;
        this.renderer = renderer;
        this.settings = settings;
    }

    List<Job> plan(String eventType, String payloadJson) {
        JsonNode p = JSON.readTree(payloadJson);
        return switch (eventType) {
            case "lead.created" -> leadCreated(id(p, "leadId"));
            case "lead.assigned" -> leadAssigned(id(p, "leadId"), id(p, "assignedTo"));
            case "lead.stage_changed" -> leadStageChanged(id(p, "leadId"), p.path("to").asString(""));
            case "visit.scheduled", "visit.rescheduled", "visit.cancelled" -> visit(eventType.substring(6), id(p, "visitId"));
            case "customer.registered" -> account("customer.registered", id(p, "customerId"), Map.of());
            case "customer.phone_verified" -> {
                String phone = jdbc.sql("SELECT whatsapp_e164 FROM customers WHERE id = :c").param("c", id(p, "customerId"))
                        .query(String.class).optional().orElse("");
                yield account("customer.phone_verified", id(p, "customerId"),
                        Map.of("phoneLast4", phone.length() >= 4 ? phone.substring(phone.length() - 4) : ""));
            }
            case "owner_submission.decided" -> submissionDecided(id(p, "submissionId"), p.path("decision").asString(""));
            default -> List.of();   // visit.completed, visit.no_show, … : nothing to tell anyone (yet)
        };
    }

    // ---------------------------------------------------------------- events

    private List<Job> leadCreated(UUID leadId) {
        record Lead(String ref, String type, String source, UUID customerId, UUID assignee, String property) {}
        Optional<Lead> lead = jdbc.sql("""
                SELECT l.public_ref, l.enquiry_type, s.code AS source, l.customer_id, l.assigned_user_id,
                       (SELECT t.title FROM property_translations t WHERE t.property_id = l.interested_property_id
                        ORDER BY (t.language = 'en') DESC LIMIT 1) AS property
                FROM leads l JOIN lead_sources s ON s.id = l.source_id WHERE l.id = :id""")
                .param("id", leadId)
                .query((rs, n) -> new Lead(rs.getString(1), rs.getString(2), rs.getString(3), rs.getObject(4, UUID.class),
                        rs.getObject(5, UUID.class), rs.getString(6)))
                .optional();
        if (lead.isEmpty()) return List.of();
        Lead l = lead.get();
        String template = switch (l.type()) {
            case "callback" -> "customer.callback_requested";
            case "site_visit" -> "customer.site_visit_requested";
            case "channel_partner" -> "customer.partner_application_received";
            case "property_owner" -> "customer.property_submission_received";
            default -> "customer.enquiry_received";
        };
        List<Job> jobs = new ArrayList<>();
        Optional<Customer> c = customer(l.customerId());
        if (c.isPresent() && serviceConsent(c.get().id())) {
            Map<String, String> d = data("name", c.get().name(), "reference", l.ref(),
                    "requestType", renderer.typeLabel(c.get().lang(), l.type()), "property", l.property(), "leadId", leadId.toString());
            jobs.addAll(customerJobs(c.get(), template, d));
        }
        Map<String, String> internal = data("reference", l.ref(), "requestType", renderer.typeLabel("en", l.type()),
                "source", l.source(), "property", l.property(), "customer", c.map(Customer::name).orElse(null), "leadId", leadId.toString());
        jobs.addAll(internalJobs("internal.new_lead", l.assignee() != null ? List.of(l.assignee()) : directors(), internal, true));
        return jobs;
    }

    private List<Job> leadAssigned(UUID leadId, UUID assignee) {
        if (assignee == null) return List.of();
        Map<String, String> d = leadData(leadId);
        return d == null ? List.of() : internalJobs("internal.lead_assigned", List.of(assignee), d, false);
    }

    private List<Job> leadStageChanged(UUID leadId, String to) {
        // Relevant stage changes: the outcome of a lead. Customers are not messaged about internal pipeline stages.
        if (!"won".equals(to) && !"lost".equals(to)) return List.of();
        Map<String, String> d = leadData(leadId);
        if (d == null) return List.of();
        d.put("stage", "won".equals(to) ? "won" : "lost");
        return internalJobs("internal.lead_closed", directors(), d, false);
    }

    private List<Job> visit(String what, UUID visitId) {
        record Visit(String ref, UUID customerId, UUID assignee, OffsetDateTime at, String property, String leadRef, UUID leadId) {}
        Optional<Visit> v = jdbc.sql("""
                SELECT v.public_ref, v.customer_id, v.assigned_user_id, v.scheduled_at,
                       coalesce((SELECT t.title FROM property_translations t WHERE t.property_id = v.property_id ORDER BY (t.language = 'en') DESC LIMIT 1),
                                (SELECT t.name FROM project_translations t WHERE t.project_id = v.project_id ORDER BY (t.language = 'en') DESC LIMIT 1)) AS property,
                       l.public_ref AS lead_ref, l.id AS lead_id
                FROM site_visits v JOIN leads l ON l.id = v.lead_id WHERE v.id = :id""")
                .param("id", visitId)
                .query((rs, n) -> new Visit(rs.getString(1), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                        rs.getObject(4, OffsetDateTime.class), rs.getString(5), rs.getString(6), rs.getObject(7, UUID.class)))
                .optional();
        if (v.isEmpty()) return List.of();
        Visit x = v.get();
        List<Job> jobs = new ArrayList<>();
        Optional<Customer> c = customer(x.customerId());
        if (c.isPresent() && serviceConsent(c.get().id())) {
            jobs.addAll(customerJobs(c.get(), "customer.visit_" + what, data("name", c.get().name(), "reference", x.leadRef(),
                    "property", x.property(), "visitTime", when(x.at(), c.get().lang()), "leadId", x.leadId().toString())));
        }
        if (x.assignee() != null && !"cancelled".equals(what)) {
            jobs.addAll(internalJobs("internal.visit_scheduled", List.of(x.assignee()), data("reference", x.leadRef(),
                    "property", x.property(), "visitTime", when(x.at(), "en"), "customer", c.map(Customer::name).orElse(null),
                    "leadId", x.leadId().toString()), false));
        }
        return jobs;
    }

    private List<Job> account(String template, UUID customerId, Map<String, String> extra) {
        Optional<Customer> c = customer(customerId);
        if (c.isEmpty() || c.get().email() == null) return List.of();
        Map<String, String> d = data("name", c.get().name());
        d.putAll(extra);
        return List.of(new Job("email", "customer", c.get().email(), template, c.get().lang(), c.get().id(), null, d));
    }

    private List<Job> submissionDecided(UUID submissionId, String decision) {
        if (!"approved".equals(decision) && !"rejected".equals(decision)) return List.of();
        record Sub(UUID customerId, String ref) {}
        Optional<Sub> s = jdbc.sql("""
                SELECT l.customer_id, l.public_ref FROM property_submissions ps JOIN leads l ON l.id = ps.lead_id WHERE ps.id = :id""")
                .param("id", submissionId).query((rs, n) -> new Sub(rs.getObject(1, UUID.class), rs.getString(2))).optional();
        if (s.isEmpty()) return List.of();
        Optional<Customer> c = customer(s.get().customerId());
        if (c.isEmpty() || !serviceConsent(c.get().id()) || c.get().email() == null) return List.of();
        return List.of(new Job("email", "customer", c.get().email(), "customer.submission_" + decision, c.get().lang(), c.get().id(), null,
                data("name", c.get().name(), "reference", s.get().ref())));
    }

    // ---------------------------------------------------------------- recipients

    private List<Job> customerJobs(Customer c, String template, Map<String, String> d) {
        List<Job> jobs = new ArrayList<>();
        if (c.email() != null) jobs.add(new Job("email", "customer", c.email(), template, c.lang(), c.id(), null, d));
        if (c.whatsapp() != null && Templates.get(template).whatsApp()) {
            jobs.add(new Job("whatsapp", "customer", c.whatsapp(), template, c.lang(), c.id(), null, d));
        }
        return jobs;
    }

    private List<Job> internalJobs(String template, List<UUID> users, Map<String, String> d, boolean withConfiguredRecipients) {
        List<Job> jobs = new ArrayList<>();
        for (UUID u : users) {
            jdbc.sql("SELECT email FROM users WHERE id = :u AND status = 'active'").param("u", u).query(String.class).optional()
                    .ifPresent(email -> jobs.add(new Job("email", "internal", email.toLowerCase(Locale.ROOT), template, "en", null, u, d)));
        }
        if (withConfiguredRecipients) {
            for (String e : settings.internalEmails()) {
                if (jobs.stream().noneMatch(j -> j.recipient().equalsIgnoreCase(e))) {
                    jobs.add(new Job("email", "internal", e.toLowerCase(Locale.ROOT), template, "en", null, null, d));
                }
            }
            if (Templates.get(template).whatsApp()) {
                for (String phone : settings.internalWhatsApp()) jobs.add(new Job("whatsapp", "internal", phone, template, "en", null, null, d));
            }
        }
        return jobs;
    }

    private List<UUID> directors() {
        return jdbc.sql("""
                SELECT u.id FROM users u JOIN user_roles ur ON ur.user_id = u.id JOIN roles r ON r.id = ur.role_id
                WHERE r.code = 'director' AND u.status = 'active' ORDER BY u.created_at""").query(UUID.class).list();
    }

    private Optional<Customer> customer(UUID id) {
        if (id == null) return Optional.empty();
        return jdbc.sql("""
                SELECT id, full_name, email_normalized, preferred_language,
                       CASE WHEN whatsapp_verified_at IS NOT NULL THEN whatsapp_e164 END AS whatsapp, status
                FROM customers WHERE id = :id""")
                .param("id", id)
                .query((rs, n) -> new Customer(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), "active".equals(rs.getString(6))))
                .optional().filter(Customer::active);
    }

    /** Latest service-contact consent row decides (append-only history). */
    private boolean serviceConsent(UUID customerId) {
        return jdbc.sql("""
                SELECT granted FROM customer_consents WHERE customer_id = :c AND purpose = 'service_contact'
                ORDER BY recorded_at DESC, id DESC LIMIT 1""").param("c", customerId).query(Boolean.class).optional().orElse(false);
    }

    private Map<String, String> leadData(UUID leadId) {
        return jdbc.sql("""
                SELECT l.public_ref, l.enquiry_type, c.full_name FROM leads l LEFT JOIN customers c ON c.id = l.customer_id WHERE l.id = :id""")
                .param("id", leadId)
                .query((rs, n) -> data("reference", rs.getString(1), "requestType", renderer.typeLabel("en", rs.getString(2)),
                        "customer", rs.getString(3), "leadId", leadId.toString()))
                .optional().orElse(null);
    }

    private static String when(OffsetDateTime at, String lang) {
        if (at == null) return null;
        Locale loc = "hi".equals(lang) ? Locale.forLanguageTag("hi-IN") : Locale.forLanguageTag("en-IN");
        return at.atZoneSameInstant(IST).format(DateTimeFormatter.ofPattern("EEE d MMM yyyy, h:mm a", loc)) + " IST";
    }

    private static UUID id(JsonNode p, String key) {
        String v = p.path(key).asString("");
        return v.isBlank() ? null : UUID.fromString(v);
    }

    private static Map<String, String> data(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) if (kv[i + 1] != null) m.put(kv[i], kv[i + 1]);
        return m;
    }
}
