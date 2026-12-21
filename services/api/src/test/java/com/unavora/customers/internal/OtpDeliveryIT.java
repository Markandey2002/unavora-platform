package com.unavora.customers.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.unavora.IntegrationTestBase;
import com.unavora.notifications.api.ProviderException;
import com.unavora.platform.RateLimiter;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** OTP delivery ordering and failure handling (V22). Uses the mock sender; nothing is sent anywhere. */
class OtpDeliveryIT extends IntegrationTestBase {
    @Autowired MockWhatsAppOtpSender sender;
    @Autowired JdbcClient jdbc;
    @Autowired RateLimiter limiter;

    @BeforeEach
    void reset() { limiter.reset(); }

    static MockHttpServletRequestBuilder internal(MockHttpServletRequestBuilder b) {
        return b.header("X-Internal-Service-Token", "test-internal-token").contentType(MediaType.APPLICATION_JSON);
    }

    String login() throws Exception {
        String b = Base64.getUrlEncoder().withoutPadding().encodeToString(("mock-" + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8));
        String e = Base64.getUrlEncoder().withoutPadding().encodeToString(("otp" + UUID.randomUUID().toString().substring(0, 6) + "@example.test").getBytes(StandardCharsets.UTF_8));
        String res = mvc.perform(internal(post("/internal/v1/customer-auth/google")).content("{\"credential\":\"mock-google:" + b + ":" + e + ":" + b + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(res, "$.sessionToken");
    }

    static String phone() { return "+9194" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000)); }

    @Test
    void theProviderIsCalledOutsideAnyTransactionAndTheCodeIsNeverReturned() throws Exception {
        String s = login(), p = phone();
        String body = mvc.perform(internal(post("/internal/v1/customer/whatsapp/otp")).header("X-Customer-Session", s).content("{\"phone\":\"" + p + "\"}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        var msg = sender.latestFor(p).orElseThrow();
        assertFalse(msg.inTransaction(), "provider call made while a DB transaction (and the customer row lock) was open");
        assertFalse(body.contains(msg.code()), "API response must not contain the code");
        var row = jdbc.sql("SELECT delivery_status, provider, provider_message_id FROM phone_verifications WHERE phone_e164 = :p").param("p", p).query().singleRow();
        assertEquals("accepted", row.get("delivery_status"));
        assertEquals("mock", row.get("provider"));
        assertEquals(msg.providerMessageId(), row.get("provider_message_id"));
    }

    @Test
    void aProviderFailureLeavesNoUsableCodeAndDoesNotUseUpTheHourlyAllowance() throws Exception {
        String s = login(), p = phone();
        sender.failNext(new ProviderException("invalid_recipient", false, "not on WhatsApp"));
        mvc.perform(internal(post("/internal/v1/customer/whatsapp/otp")).header("X-Customer-Session", s).content("{\"phone\":\"" + p + "\"}"))
                .andExpect(status().isBadGateway()).andExpect(jsonPath("$.code").value("otp_delivery_failed"));
        var row = jdbc.sql("SELECT delivery_status, delivery_error, superseded_at IS NOT NULL AS closed FROM phone_verifications WHERE phone_e164 = :p")
                .param("p", p).query().singleRow();
        assertEquals("failed", row.get("delivery_status"));
        assertEquals("invalid_recipient", row.get("delivery_error"));
        assertEquals(true, row.get("closed"));
        // any code guess fails: there is no deliverable code
        mvc.perform(internal(post("/internal/v1/customer/whatsapp/verify")).header("X-Customer-Session", s).content("{\"phone\":\"" + p + "\",\"code\":\"123456\"}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("otp_not_requested"));
        // the cooldown still applies, but failed sends do not count towards the 5-per-hour limit
        jdbc.sql("UPDATE phone_verifications SET created_at = created_at - interval '40 seconds' WHERE phone_e164 = :p").param("p", p).update();
        mvc.perform(internal(post("/internal/v1/customer/whatsapp/otp")).header("X-Customer-Session", s).content("{\"phone\":\"" + p + "\"}"))
                .andExpect(status().isAccepted());
        String code = sender.latestFor(p).orElseThrow().code();
        mvc.perform(internal(post("/internal/v1/customer/whatsapp/verify")).header("X-Customer-Session", s).content("{\"phone\":\"" + p + "\",\"code\":\"" + code + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.whatsappVerified").value(true));
        // verification publishes the security-notice event (after commit)
        assertEquals(1, jdbc.sql("""
                SELECT count(*) FROM outbox_events WHERE event_type = 'customer.phone_verified'
                AND aggregate_id = (SELECT customer_id::text FROM phone_verifications WHERE phone_e164 = :p LIMIT 1)""")
                .param("p", p).query(Integer.class).single());
    }

    @Test
    void aCodeWhoseMessageIsStillPendingCannotBeUsedAndExpiredCodesAreRefused() throws Exception {
        String s = login(), p = phone();
        mvc.perform(internal(post("/internal/v1/customer/whatsapp/otp")).header("X-Customer-Session", s).content("{\"phone\":\"" + p + "\"}"))
                .andExpect(status().isAccepted());
        String code = sender.latestFor(p).orElseThrow().code();
        jdbc.sql("UPDATE phone_verifications SET delivery_status = 'pending' WHERE phone_e164 = :p").param("p", p).update();
        mvc.perform(internal(post("/internal/v1/customer/whatsapp/verify")).header("X-Customer-Session", s).content("{\"phone\":\"" + p + "\",\"code\":\"" + code + "\"}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("otp_not_requested"));
        jdbc.sql("UPDATE phone_verifications SET delivery_status = 'delivered', expires_at = now() - interval '1 second' WHERE phone_e164 = :p").param("p", p).update();
        mvc.perform(internal(post("/internal/v1/customer/whatsapp/verify")).header("X-Customer-Session", s).content("{\"phone\":\"" + p + "\",\"code\":\"" + code + "\"}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("otp_expired"));
        // single use: after a successful verification the same code cannot be replayed
        jdbc.sql("UPDATE phone_verifications SET expires_at = now() + interval '5 minutes' WHERE phone_e164 = :p").param("p", p).update();
        mvc.perform(internal(post("/internal/v1/customer/whatsapp/verify")).header("X-Customer-Session", s).content("{\"phone\":\"" + p + "\",\"code\":\"" + code + "\"}"))
                .andExpect(status().isOk());
        mvc.perform(internal(post("/internal/v1/customer/whatsapp/verify")).header("X-Customer-Session", s).content("{\"phone\":\"" + p + "\",\"code\":\"" + code + "\"}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("otp_not_requested"));
        // the dev inbox endpoint needs the service credential
        mvc.perform(get("/internal/v1/dev/mock-whatsapp/latest").param("phone", p)).andExpect(status().isUnauthorized());
    }
}
