package com.unavora.notifications.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.unavora.IntegrationTestBase;
import com.unavora.notifications.api.ProviderException;
import com.unavora.notifications.api.WhatsAppProvider;
import com.unavora.notifications.internal.webhooks.SnsMessageVerifier;
import com.unavora.notifications.internal.whatsapp.MockWhatsAppProvider;
import com.unavora.platform.RateLimiter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * End-to-end notification pipeline against REAL PostgreSQL and a REAL Mailpit (Testcontainers): outbox → relay →
 * jobs → dispatcher → SMTP/Mailpit and the mock WhatsApp provider → webhooks. Nothing leaves the test machine.
 */
class NotificationsIT extends IntegrationTestBase {

    static final GenericContainer<?> MAILPIT = new GenericContainer<>("axllent/mailpit:latest").withExposedPorts(1025, 8025);
    static final KeyPair SNS_KEYS;
    static final String TOKEN = "test-internal-token";
    static final String APP_SECRET = "test-app-secret";
    static final String TOPIC = "arn:aws:sns:ap-south-1:000000000000:unavora-ses-events-test";
    static final JsonMapper JSON = JsonMapper.builder().build();

    static {
        MAILPIT.start();
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            SNS_KEYS = g.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void mail(DynamicPropertyRegistry r) {
        r.add("unavora.notifications.email.provider", () -> "smtp");
        r.add("unavora.notifications.email.from", () -> "UNAVORA ANANT REAL ESTATE <sender@example.test>");
        r.add("unavora.notifications.email.reply-to", () -> "reply@example.test");
        r.add("unavora.notifications.email.internal-recipients", () -> "sales-alerts@example.test");
        r.add("spring.mail.host", MAILPIT::getHost);
        r.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
    }

    @TestConfiguration
    static class SignedByTestKey {
        @Bean @Primary
        SnsMessageVerifier testSnsVerifier() { return new SnsMessageVerifier(uri -> SNS_KEYS.getPublic()); }
    }

    @Autowired NotificationWorker worker;
    @Autowired WhatsAppProvider whatsapp;
    @Autowired JdbcClient jdbc;
    @Autowired RateLimiter limiter;
    MockWhatsAppProvider mock;

    @BeforeEach
    void reset() {
        limiter.reset();
        mock = (MockWhatsAppProvider) whatsapp;
        mock.clear();
    }

    // ---------------------------------------------------------------- helpers

    static MockHttpServletRequestBuilder internal(MockHttpServletRequestBuilder b) {
        return b.header("X-Internal-Service-Token", TOKEN).contentType(MediaType.APPLICATION_JSON);
    }

    static String phone() { return "+9195" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000)); }

    static String unique() { return UUID.randomUUID().toString().substring(0, 8); }

    /** Runs relay and dispatcher until nothing is left (other test classes share the database). */
    void drain() {
        for (int i = 0; i < 200 && worker.relayOnce() > 0; i++) { }
        for (int i = 0; i < 200 && worker.dispatchOnce() > 0; i++) { }
    }

    List<Map<String, Object>> jobsForLead(String reference) {
        return jdbc.sql("""
                SELECT j.id, j.channel, j.audience, j.recipient, j.template_code, j.status, j.provider, j.provider_message_id, j.attempts
                FROM notification_jobs j JOIN outbox_events e ON e.id = j.event_id
                WHERE e.aggregate_id = (SELECT id::text FROM leads WHERE public_ref = :r) ORDER BY j.channel, j.recipient""")
                .param("r", reference).query().listOfRows();
    }

    String customerLogin(String email) throws Exception {
        String cred = "mock-google:" + b64("mock-" + UUID.randomUUID()) + ":" + b64(email) + ":" + b64("Synthetic Customer");
        String res = mvc.perform(internal(post("/internal/v1/customer-auth/google")).content("{\"credential\":\"" + cred + "\",\"language\":\"en\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(res, "$.sessionToken");
    }

    String verifiedCustomer(String email, String phone) throws Exception {
        String s = customerLogin(email);
        mvc.perform(internal(post("/internal/v1/customer/whatsapp/otp")).header("X-Customer-Session", s).content("{\"phone\":\"" + phone + "\"}"))
                .andExpect(status().isAccepted());
        String code = JsonPath.read(mvc.perform(internal(get("/internal/v1/dev/mock-whatsapp/latest")).param("phone", phone))
                .andReturn().getResponse().getContentAsString(), "$.code");
        mvc.perform(internal(post("/internal/v1/customer/whatsapp/verify")).header("X-Customer-Session", s)
                .content("{\"phone\":\"" + phone + "\",\"code\":\"" + code + "\"}")).andExpect(status().isOk());
        return s;
    }

    static String b64(String s) { return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8)); }

    String publicEnquiry(String email, String type, boolean marketing) throws Exception {
        String res = mvc.perform(post("/api/v1/public/enquiries").contentType(MediaType.APPLICATION_JSON).content("""
                        {"name":"Notify Test","phone":"%s","email":"%s","consent":true,"marketingConsent":%s,"enquiryType":"%s","language":"en"}"""
                        .formatted(phone(), email, marketing, type)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(res, "$.reference");
    }

    /** Mailpit HTTP API: the newest message to this address (JSON), or null. */
    Map<String, Object> mailpitMessageTo(String to) throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        String base = "http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025);
        String list = http.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/search?query=" + java.net.URLEncoder.encode("to:" + to, StandardCharsets.UTF_8))).build(),
                HttpResponse.BodyHandlers.ofString()).body();
        List<String> ids = JsonPath.read(list, "$.messages[*].ID");
        if (ids.isEmpty()) return null;
        String msg = http.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/message/" + ids.get(0))).build(), HttpResponse.BodyHandlers.ofString()).body();
        return JsonPath.read(msg, "$");
    }

    static String hubSignature(String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(APP_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }

    static String whatsAppStatus(String messageId, String status, String errorCode) {
        String errors = errorCode == null ? "" : ",\"errors\":[{\"code\":" + errorCode + ",\"title\":\"x\"}]";
        return """
                {"object":"whatsapp_business_account","entry":[{"id":"WABA","changes":[{"field":"messages","value":{
                 "messaging_product":"whatsapp","metadata":{"phone_number_id":"PHONE_ID"},
                 "statuses":[{"id":"%s","status":"%s","timestamp":"1794643200","recipient_id":"919500000000"%s}]}}]}]}"""
                .formatted(messageId, status, errors);
    }

    static String snsNotification(String snsMessageId, String sesEvent) throws Exception {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Type", "Notification");
        m.put("MessageId", snsMessageId);
        m.put("TopicArn", TOPIC);
        m.put("Message", sesEvent);
        m.put("Timestamp", "2026-11-14T10:00:00.000Z");
        m.put("SignatureVersion", "2");
        m.put("SigningCertURL", "https://sns.ap-south-1.amazonaws.com/SimpleNotificationService-test.pem");
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(SNS_KEYS.getPrivate());
        StringBuilder canonical = new StringBuilder();
        for (String f : List.of("Message", "MessageId", "Timestamp", "TopicArn", "Type")) canonical.append(f).append('\n').append(m.get(f)).append('\n');
        s.update(canonical.toString().getBytes(StandardCharsets.UTF_8));
        m.put("Signature", Base64.getEncoder().encodeToString(s.sign()));
        return JSON.writeValueAsString(m);
    }

    UUID insertJob(String provider, String messageId, String status) {
        UUID event = jdbc.sql("""
                INSERT INTO outbox_events (aggregate_type, aggregate_id, event_type, payload_json, status, published_at)
                VALUES ('test', :a, 'test.event', '{}', 'published', now()) RETURNING id""").param("a", unique()).query(UUID.class).single();
        return jdbc.sql("""
                INSERT INTO notification_jobs (event_id, channel, recipient, template_code, status, provider, provider_message_id, payload_json)
                VALUES (:e, 'email', :r, 'customer.enquiry_received', :s, :p, :m, '{"name":"T","reference":"LEAD-T"}') RETURNING id""")
                .param("e", event).param("r", "hook." + unique() + "@example.test").param("s", status).param("p", provider).param("m", messageId)
                .query(UUID.class).single();
    }

    String jobStatus(UUID id) { return jdbc.sql("SELECT status FROM notification_jobs WHERE id = :id").param("id", id).query(String.class).single(); }

    // ---------------------------------------------------------------- tests

    @Test
    void publicEnquiryAcknowledgesTheCustomerAndAlertsStaffThroughMailpitAfterTheLeadIsSaved() throws Exception {
        String email = "enq." + unique() + "@example.test";
        String ref = publicEnquiry(email, "general", false);
        // business record exists immediately; nothing sent yet (worker runs separately)
        assertEquals(0, jobsForLead(ref).size());
        drain();
        var jobs = jobsForLead(ref);
        var customer = jobs.stream().filter(j -> email.equals(j.get("recipient"))).findFirst().orElseThrow();
        assertEquals("customer.enquiry_received", customer.get("template_code"));
        assertEquals("accepted", customer.get("status"));                       // accepted by SMTP, NOT "delivered"
        assertEquals("smtp", customer.get("provider"));
        assertNotNull(customer.get("provider_message_id"));
        // unverified phone from a public form: no customer WhatsApp
        assertTrue(jobs.stream().noneMatch(j -> "whatsapp".equals(j.get("channel")) && "customer".equals(j.get("audience"))));
        // internal: directors (unassigned lead) + configured address by e-mail, configured alert number by WhatsApp
        assertTrue(jobs.stream().anyMatch(j -> "director.local@example.test".equals(j.get("recipient")) && "internal.new_lead".equals(j.get("template_code"))));
        assertTrue(jobs.stream().anyMatch(j -> "sales-alerts@example.test".equals(j.get("recipient"))));
        assertTrue(jobs.stream().anyMatch(j -> "+919000000002".equals(j.get("recipient")) && "whatsapp".equals(j.get("channel"))));
        assertTrue(mock.sent().stream().anyMatch(s -> s.message().template().equals("unavora_internal_new_lead") && s.message().bodyParams().contains(ref)));

        Map<String, Object> mail = mailpitMessageTo(email);
        assertNotNull(mail, "message reached Mailpit");
        assertEquals("We received your enquiry (" + ref + ")", mail.get("Subject"));
        assertTrue(((String) mail.get("HTML")).contains(ref));
        assertTrue(((String) mail.get("Text")).contains("Reference: " + ref));
        assertTrue(JSON.writeValueAsString(mail.get("ReplyTo")).contains("reply@example.test"));
        assertTrue(JSON.writeValueAsString(mail.get("From")).contains("sender@example.test"));
        // every state change is logged
        assertTrue(jdbc.sql("SELECT count(*) FROM notification_logs WHERE job_id = :j").param("j", customer.get("id")).query(Integer.class).single() >= 2);
    }

    @Test
    void enquiryCallbackAndSiteVisitRequestsAreDistinctAndVerifiedNumbersGetWhatsApp() throws Exception {
        String phone = phone();
        String email = "req." + unique() + "@example.test";
        String s = verifiedCustomer(email, phone);
        for (String type : List.of("enquiry", "callback", "site_visit")) {
            mvc.perform(internal(post("/internal/v1/customer/requests")).header("X-Customer-Session", s)
                    .content("{\"type\":\"" + type + "\"," + ("site_visit".equals(type) ? "\"propertyId\":\"" + PUBLISHED_PROPERTY + "\",\"preferredDate\":\"" + java.time.LocalDate.now().plusDays(3) + "\"," : "")
                            + "\"enquiryConsent\":true,\"marketingConsent\":false}")).andExpect(status().isCreated());
        }
        drain();
        List<String> templates = jdbc.sql("""
                SELECT DISTINCT template_code FROM notification_jobs WHERE recipient = :e ORDER BY 1""").param("e", email).query(String.class).list();
        assertTrue(templates.containsAll(List.of("customer.registered", "customer.phone_verified", "customer.enquiry_received",
                "customer.callback_requested", "customer.site_visit_requested")), templates.toString());
        List<String> wa = mock.sent().stream().filter(m -> m.message().toE164().equals(phone)).map(m -> m.message().template()).toList();
        assertTrue(wa.containsAll(List.of("unavora_enquiry_received", "unavora_callback_requested", "unavora_site_visit_requested")), wa.toString());
        assertEquals(0, mock.sent().stream().filter(m -> m.message().toE164().equals(phone) && m.message().category() == WhatsAppProvider.Category.MARKETING).count());
        // the site-visit request is assigned to the property's owner (employee 1), who gets the internal alert
        assertTrue(jdbc.sql("SELECT count(*) FROM notification_jobs WHERE user_id = :u AND template_code = 'internal.new_lead' AND payload_json LIKE '%Site visit request%'")
                .param("u", UUID.fromString(EMPLOYEE_1)).query(Integer.class).single() >= 1);
        // the customer sees their own history (masked), not internal alerts
        mvc.perform(internal(get("/internal/v1/customer/notifications")).header("X-Customer-Session", s))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.template == 'internal.new_lead')]").isEmpty())
                .andExpect(jsonPath("$[?(@.template == 'customer.callback_requested' && @.channel == 'whatsapp')].to").value(org.hamcrest.Matchers.hasItem(WhatsAppProvider.mask(phone))));
        // another customer sees none of it
        String other = customerLogin("other." + unique() + "@example.test");
        mvc.perform(internal(get("/internal/v1/customer/notifications")).header("X-Customer-Session", other))
                .andExpect(jsonPath("$[?(@.template == 'customer.callback_requested')]").isEmpty());
    }

    @Test
    void scheduledAndRescheduledVisitsNotifyCustomerAndAssignee() throws Exception {
        String phone = phone();
        String email = "visit." + unique() + "@example.test";
        String s = verifiedCustomer(email, phone);
        String res = mvc.perform(internal(post("/internal/v1/customer/requests")).header("X-Customer-Session", s)
                .content("{\"type\":\"site_visit\",\"propertyId\":\"" + PUBLISHED_PROPERTY + "\",\"preferredDate\":\"" + java.time.LocalDate.now().plusDays(3)
                        + "\",\"enquiryConsent\":true,\"marketingConsent\":false}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID lead = jdbc.sql("SELECT id FROM leads WHERE public_ref = :r").param("r", JsonPath.<String>read(res, "$.reference")).query(UUID.class).single();
        OffsetDateTime at = OffsetDateTime.now().plusDays(ThreadLocalRandom.current().nextInt(120, 170)).plusMinutes(ThreadLocalRandom.current().nextInt(0, 1400)).withNano(0);   // allowed window: up to 180 days
        String visit = mvc.perform(post("/api/v1/staff/site-visits").with(bearer(DIRECTOR)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"leadId\":\"" + lead + "\",\"scheduledAt\":\"" + at + "\",\"assignedUserId\":\"" + EMPLOYEE_1 + "\"}"))
                .andReturn().getResponse().getContentAsString();
        assertTrue(visit.contains("\"id\""), visit);
        String visitId = JsonPath.read(visit, "$.id");
        mvc.perform(post("/api/v1/staff/site-visits/" + visitId + "/reschedule").with(bearer(DIRECTOR)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"scheduledAt\":\"" + at.plusDays(1) + "\",\"reason\":\"Customer asked\"}")).andExpect(status().isOk());
        drain();
        List<String> mine = jdbc.sql("SELECT template_code || ':' || channel FROM notification_jobs WHERE recipient IN (:e, :p) ORDER BY created_at")
                .param("e", email).param("p", phone).query(String.class).list();
        assertTrue(mine.containsAll(List.of("customer.visit_scheduled:email", "customer.visit_scheduled:whatsapp",
                "customer.visit_rescheduled:email", "customer.visit_rescheduled:whatsapp")), mine.toString());
        assertTrue(mock.sent().stream().anyMatch(m -> m.message().toE164().equals(phone) && m.message().template().equals("unavora_visit_rescheduled")
                && m.message().bodyParams().get(1).endsWith("IST")));
        assertTrue(jdbc.sql("SELECT count(*) FROM notification_jobs WHERE user_id = :u AND template_code = 'internal.visit_scheduled'")
                .param("u", UUID.fromString(EMPLOYEE_1)).query(Integer.class).single() >= 2);
    }

    @Test
    void noServiceConsentMeansNoCustomerMessageButStaffAreStillAlerted() throws Exception {
        String email = "noconsent." + unique() + "@example.test";
        String ref = publicEnquiry(email, "general", false);
        UUID customer = jdbc.sql("SELECT customer_id FROM leads WHERE public_ref = :r").param("r", ref).query(UUID.class).single();
        // consent withdrawn before the worker ran (append-only: newest row wins)
        jdbc.sql("INSERT INTO customer_consents (customer_id, purpose, granted, notice_version, source) VALUES (:c, 'service_contact', false, 'test', 'test')")
                .param("c", customer).update();
        drain();
        var jobs = jobsForLead(ref);
        assertTrue(jobs.stream().noneMatch(j -> "customer".equals(j.get("audience"))));
        assertTrue(jobs.stream().anyMatch(j -> "internal".equals(j.get("audience"))));
    }

    @Test
    void replayedOrDuplicateEventsNeverCreateASecondMessage() throws Exception {
        String email = "dup." + unique() + "@example.test";
        String ref = publicEnquiry(email, "callback", false);
        drain();
        int before = jobsForLead(ref).size();
        assertTrue(before > 0);
        // a crashed relay / manual replay re-opens the same event
        jdbc.sql("UPDATE outbox_events SET status = 'pending', next_attempt_at = now() WHERE aggregate_id = (SELECT id::text FROM leads WHERE public_ref = :r)")
                .param("r", ref).update();
        drain();
        assertEquals(before, jobsForLead(ref).size());
        assertEquals("published", jdbc.sql("SELECT status FROM outbox_events WHERE aggregate_id = (SELECT id::text FROM leads WHERE public_ref = :r)")
                .param("r", ref).query(String.class).single());
    }

    @Test
    void eventsOlderThanTheMaximumAgeAreClosedWithoutMessages() throws Exception {
        String ref = publicEnquiry("old." + unique() + "@example.test", "general", false);
        jdbc.sql("UPDATE outbox_events SET created_at = now() - interval '3 days' WHERE aggregate_id = (SELECT id::text FROM leads WHERE public_ref = :r)")
                .param("r", ref).update();
        drain();
        assertEquals(0, jobsForLead(ref).size());
        var ev = jdbc.sql("SELECT status, last_error FROM outbox_events WHERE aggregate_id = (SELECT id::text FROM leads WHERE public_ref = :r)")
                .param("r", ref).query().singleRow();
        assertEquals("published", ev.get("status"));
        assertTrue(((String) ev.get("last_error")).startsWith("skipped"));
    }

    @Test
    void businessRecordsAreSavedEvenWhenEveryProviderIsDown() throws Exception {
        mock.failNext(m -> new ProviderException("network_error", true, "simulated outage"));
        String email = "down." + unique() + "@example.test";
        String ref = publicEnquiry(email, "callback", false);                  // 201 regardless of providers
        assertEquals(1, jdbc.sql("SELECT count(*) FROM leads WHERE public_ref = :r").param("r", ref).query(Integer.class).single());
        for (int i = 0; i < 50 && worker.relayOnce() > 0; i++) { }
        for (int k = 0; k < 50 && worker.dispatchOnce() > 0; k++) { }
        // the lead is untouched; WhatsApp jobs wait for a retry
        assertTrue(jobsForLead(ref).stream().filter(j -> "whatsapp".equals(j.get("channel"))).allMatch(j -> "queued".equals(j.get("status"))));
        mock.failNext(null);
    }

    @Test
    void retryableFailuresBackOffThenDeadLetterAndPermanentFailuresStop() throws Exception {
        String email = "retry." + unique() + "@example.test";
        String ref = publicEnquiry(email, "general", false);
        for (int i = 0; i < 50 && worker.relayOnce() > 0; i++) { }
        UUID wa = (UUID) jobsForLead(ref).stream().filter(j -> "+919000000002".equals(j.get("recipient"))).findFirst().orElseThrow().get("id");
        mock.failNext(m -> new ProviderException("timeout", true, "simulated provider timeout"));
        // other test classes may have queued jobs too: dispatch until this job has been attempted
        for (int k = 0; k < 100 && jdbc.sql("SELECT attempts FROM notification_jobs WHERE id = :id").param("id", wa).query(Integer.class).single() == 0; k++) {
            worker.dispatchOnce();
        }
        var row = jdbc.sql("SELECT status, attempts, error_code, next_attempt_at > now() + interval '50 seconds' AS later FROM notification_jobs WHERE id = :id")
                .param("id", wa).query().singleRow();
        assertEquals("queued", row.get("status"));
        assertEquals(1, row.get("attempts"));
        assertEquals("timeout", row.get("error_code"));
        assertEquals(true, row.get("later"));                                  // backed off ~1 minute
        // retries exhausted -> dead letter
        for (int i = 0; i < 10 && "queued".equals(jobStatus(wa)); i++) {
            jdbc.sql("UPDATE notification_jobs SET next_attempt_at = now() WHERE id = :id").param("id", wa).update();
            for (int k = 0; k < 50 && worker.dispatchOnce() > 0; k++) { }
        }
        assertEquals("dead", jobStatus(wa));
        assertEquals(6, jdbc.sql("SELECT attempts FROM notification_jobs WHERE id = :id").param("id", wa).query(Integer.class).single());

        // permanent: invalid recipient -> failed after one attempt
        String ref2 = publicEnquiry("perm." + unique() + "@example.test", "general", false);
        for (int i = 0; i < 50 && worker.relayOnce() > 0; i++) { }
        mock.failNext(m -> new ProviderException("invalid_recipient", false, "not a WhatsApp user"));
        for (int k = 0; k < 50 && worker.dispatchOnce() > 0; k++) { }
        var perm = jobsForLead(ref2).stream().filter(j -> "whatsapp".equals(j.get("channel"))).findFirst().orElseThrow();
        assertEquals("failed", perm.get("status"));
        assertEquals(1, perm.get("attempts"));
        mock.failNext(null);
    }

    @Test
    void aJobLeftSendingByACrashedWorkerIsReclaimedAndConcurrentWorkersNeverDoubleSend() throws Exception {
        UUID stuck = insertJob(null, null, "sending");
        jdbc.sql("UPDATE notification_jobs SET locked_until = now() - interval '1 minute', attempts = 1 WHERE id = :id").param("id", stuck).update();
        for (int k = 0; k < 50 && worker.dispatchOnce() > 0; k++) { }
        assertEquals("accepted", jobStatus(stuck));
        assertEquals(2, jdbc.sql("SELECT attempts FROM notification_jobs WHERE id = :id").param("id", stuck).query(Integer.class).single());

        // 12 fresh WhatsApp jobs, 4 workers at once: each job is sent exactly once
        List<UUID> ids = new java.util.ArrayList<>();
        for (int i = 0; i < 12; i++) {
            UUID e = jdbc.sql("INSERT INTO outbox_events (aggregate_type, aggregate_id, event_type, payload_json, status) VALUES ('test', :a, 't', '{}', 'published') RETURNING id")
                    .param("a", unique()).query(UUID.class).single();
            ids.add(jdbc.sql("""
                    INSERT INTO notification_jobs (event_id, channel, recipient, template_code, status, payload_json)
                    VALUES (:e, 'whatsapp', :r, 'customer.enquiry_received', 'queued', '{"name":"C","reference":"LEAD-C"}') RETURNING id""")
                    .param("e", e).param("r", phone()).query(UUID.class).single());
        }
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Callable<Integer>> tasks = java.util.Collections.nCopies(4, () -> worker.dispatchOnce());
        pool.invokeAll(tasks);
        pool.shutdown();
        for (int k = 0; k < 50 && worker.dispatchOnce() > 0; k++) { }
        for (UUID id : ids) {
            var r = jdbc.sql("SELECT status, attempts, provider_message_id FROM notification_jobs WHERE id = :id").param("id", id).query().singleRow();
            assertEquals("accepted", r.get("status"));
            assertEquals(1, r.get("attempts"));
        }
        List<String> recipients = jdbc.sql("SELECT recipient FROM notification_jobs WHERE id IN (:ids)").param("ids", ids).query(String.class).list();
        for (String to : recipients) assertEquals(1, mock.sent().stream().filter(m -> m.message().toE164().equals(to)).count(), to);
    }

    @Test
    void suppressedAddressesAreNotContacted() throws Exception {
        String email = "supp." + unique() + "@example.test";
        jdbc.sql("INSERT INTO suppression_list (channel, address_hash, reason, source) VALUES ('email', :h, 'bounce', 'test')")
                .param("h", NotificationWorker.addressHash(email)).update();
        String ref = publicEnquiry(email, "general", false);
        drain();
        var job = jobsForLead(ref).stream().filter(j -> email.equals(j.get("recipient"))).findFirst().orElseThrow();
        assertEquals("suppressed", job.get("status"));
        assertEquals(null, mailpitMessageTo(email));
    }

    @Test
    void whatsAppWebhookVerifiesHandshakeAndSignatureAndAppliesStatusesOnce() throws Exception {
        mvc.perform(get("/webhooks/whatsapp").param("hub.mode", "subscribe").param("hub.verify_token", "test-verify-token").param("hub.challenge", "12345"))
                .andExpect(status().isOk()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().string("12345"));
        mvc.perform(get("/webhooks/whatsapp").param("hub.mode", "subscribe").param("hub.verify_token", "wrong").param("hub.challenge", "12345"))
                .andExpect(status().isForbidden());

        String wamid = "wamid.TEST-" + unique();
        UUID job = insertJob("meta", wamid, "accepted");
        String delivered = whatsAppStatus(wamid, "delivered", null);
        mvc.perform(post("/webhooks/whatsapp").contentType(MediaType.APPLICATION_JSON).content(delivered))
                .andExpect(status().isUnauthorized());                                            // no signature
        mvc.perform(post("/webhooks/whatsapp").contentType(MediaType.APPLICATION_JSON).header("X-Hub-Signature-256", hubSignature(delivered + " "))
                .content(delivered)).andExpect(status().isUnauthorized());                         // signature of other bytes
        assertEquals("accepted", jobStatus(job));

        mvc.perform(post("/webhooks/whatsapp").contentType(MediaType.APPLICATION_JSON).header("X-Hub-Signature-256", hubSignature(delivered)).content(delivered))
                .andExpect(status().isOk());
        assertEquals("delivered", jobStatus(job));
        // Meta retries the same delivery: acknowledged, stored once
        mvc.perform(post("/webhooks/whatsapp").contentType(MediaType.APPLICATION_JSON).header("X-Hub-Signature-256", hubSignature(delivered)).content(delivered))
                .andExpect(status().isOk());
        assertEquals(1, jdbc.sql("SELECT count(*) FROM webhook_events WHERE provider = 'whatsapp' AND event_key = :k").param("k", wamid + ":delivered").query(Integer.class).single());
        String read = whatsAppStatus(wamid, "read", null), lateSent = whatsAppStatus(wamid, "sent", null);
        mvc.perform(post("/webhooks/whatsapp").contentType(MediaType.APPLICATION_JSON).header("X-Hub-Signature-256", hubSignature(read)).content(read)).andExpect(status().isOk());
        mvc.perform(post("/webhooks/whatsapp").contentType(MediaType.APPLICATION_JSON).header("X-Hub-Signature-256", hubSignature(lateSent)).content(lateSent)).andExpect(status().isOk());
        assertEquals("read", jobStatus(job));                                                       // never moves backwards

        String failedId = "wamid.TEST-" + unique();
        UUID failing = insertJob("meta", failedId, "accepted");
        String failed = whatsAppStatus(failedId, "failed", "131026");
        mvc.perform(post("/webhooks/whatsapp").contentType(MediaType.APPLICATION_JSON).header("X-Hub-Signature-256", hubSignature(failed)).content(failed)).andExpect(status().isOk());
        assertEquals("failed", jobStatus(failing));
        assertEquals("wa_131026", jdbc.sql("SELECT error_code FROM notification_jobs WHERE id = :id").param("id", failing).query(String.class).single());
    }

    @Test
    void sesEventsNeedAValidSnsSignatureAndTheConfiguredTopic() throws Exception {
        String sesId = "ses-" + unique();
        UUID job = insertJob("ses", sesId, "accepted");
        String delivery = snsNotification(UUID.randomUUID().toString(), "{\"eventType\":\"Delivery\",\"mail\":{\"messageId\":\"" + sesId + "\"}}");
        // tampered body
        String tampered = delivery.replace(sesId, sesId + "x");
        mvc.perform(post("/webhooks/ses").contentType(MediaType.TEXT_PLAIN).content(tampered)).andExpect(status().isUnauthorized());
        // wrong topic
        mvc.perform(post("/webhooks/ses").contentType(MediaType.TEXT_PLAIN).content(delivery.replace(TOPIC, TOPIC + "-other"))).andExpect(status().isUnauthorized());
        assertEquals("accepted", jobStatus(job));
        mvc.perform(post("/webhooks/ses").contentType(MediaType.TEXT_PLAIN).content(delivery)).andExpect(status().isOk());
        assertEquals("delivered", jobStatus(job));
        mvc.perform(post("/webhooks/ses").contentType(MediaType.TEXT_PLAIN).content(delivery)).andExpect(status().isOk());   // SNS redelivery
        assertEquals(1, jdbc.sql("SELECT count(*) FROM notification_logs WHERE job_id = :j AND source = 'webhook'").param("j", job).query(Integer.class).single());

        // permanent bounce -> failed + suppression; the next message to that address is not sent
        String bounceId = "ses-" + unique();
        UUID bouncing = insertJob("ses", bounceId, "accepted");
        String address = jdbc.sql("SELECT recipient FROM notification_jobs WHERE id = :id").param("id", bouncing).query(String.class).single();
        String bounce = snsNotification(UUID.randomUUID().toString(), """
                {"eventType":"Bounce","bounce":{"bounceType":"Permanent","bouncedRecipients":[{"emailAddress":"%s"}]},"mail":{"messageId":"%s"}}"""
                .formatted(address, bounceId));
        mvc.perform(post("/webhooks/ses").contentType(MediaType.TEXT_PLAIN).content(bounce)).andExpect(status().isOk());
        assertEquals("failed", jobStatus(bouncing));
        assertTrue(worker.suppressed("email", address));
    }

    @Test
    void customersCanWithdrawMarketingConsentWhileServiceConsentStaysSeparate() throws Exception {
        String phone = phone();
        String s = verifiedCustomer("mkt." + unique() + "@example.test", phone);
        mvc.perform(internal(post("/internal/v1/customer/requests")).header("X-Customer-Session", s)
                .content("{\"type\":\"enquiry\",\"enquiryConsent\":true,\"marketingConsent\":true}")).andExpect(status().isCreated());
        mvc.perform(internal(get("/internal/v1/customer/preferences")).header("X-Customer-Session", s))
                .andExpect(status().isOk()).andExpect(jsonPath("$.serviceContact").value(true)).andExpect(jsonPath("$.marketing").value(true));
        mvc.perform(internal(post("/internal/v1/customer/preferences/marketing/withdraw")).header("X-Customer-Session", s))
                .andExpect(status().isOk()).andExpect(jsonPath("$.marketing").value(false)).andExpect(jsonPath("$.serviceContact").value(true));
        // idempotent
        mvc.perform(internal(post("/internal/v1/customer/preferences/marketing/withdraw")).header("X-Customer-Session", s))
                .andExpect(status().isOk()).andExpect(jsonPath("$.marketing").value(false));
        mvc.perform(internal(get("/internal/v1/customer/preferences"))).andExpect(status().isUnauthorized());
    }

    @Test
    void marketingTemplatesAreRefusedByTheDispatcher() {
        assertTrue(Templates.ALL.values().stream().noneMatch(d -> d.category() == WhatsAppProvider.Category.MARKETING));
        assertFalse(Templates.find("customer.new_property_alert").isPresent());
    }
}
