package com.unavora.notifications.internal.whatsapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import com.unavora.notifications.api.ProviderException;
import com.unavora.notifications.api.WhatsAppProvider.Category;
import com.unavora.notifications.api.WhatsAppProvider.TemplateMessage;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The Meta adapter against a local HTTP stub: nothing is sent to Meta. */
class MetaCloudWhatsAppProviderTest {
    HttpServer server;
    final AtomicReference<String> lastBody = new AtomicReference<>();
    final AtomicReference<String> lastAuth = new AtomicReference<>();
    volatile int status = 200;
    volatile String response = "{\"messaging_product\":\"whatsapp\",\"messages\":[{\"id\":\"wamid.TEST123\"}]}";
    volatile long delayMs = 0;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v21.0/PHONE_ID/messages", ex -> {
            lastBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            lastAuth.set(ex.getRequestHeaders().getFirst("Authorization"));
            try { Thread.sleep(delayMs); } catch (InterruptedException ignored) { }
            byte[] b = response.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() { server.stop(0); }

    MetaCloudWhatsAppProvider provider(Duration timeout) {
        return new MetaCloudWhatsAppProvider("http://127.0.0.1:" + server.getAddress().getPort() + "/v21.0", "PHONE_ID", "TEST_TOKEN", timeout);
    }

    TemplateMessage utility() {
        return new TemplateMessage("+919812345678", "unavora_enquiry_received", "en", Category.UTILITY, List.of("Asha", "LEAD-000123"), null);
    }

    @Test
    void sendsATemplateMessageAndReturnsTheMessageId() {
        var a = provider(Duration.ofSeconds(5)).send(utility());
        assertEquals("meta", a.provider());
        assertEquals("wamid.TEST123", a.messageId());
        assertEquals("Bearer TEST_TOKEN", lastAuth.get());
        JsonNode b = MetaCloudWhatsAppProvider.JSON.readTree(lastBody.get());
        assertEquals("whatsapp", b.path("messaging_product").asString());
        assertEquals("919812345678", b.path("to").asString());            // digits only, with country code
        assertEquals("template", b.path("type").asString());
        assertEquals("unavora_enquiry_received", b.path("template").path("name").asString());
        assertEquals("en", b.path("template").path("language").path("code").asString());
        assertEquals("LEAD-000123", b.path("template").path("components").path(0).path("parameters").path(1).path("text").asString());
    }

    @Test
    void authenticationTemplatesCarryTheCodeInTheCopyButtonAndNeverInToString() {
        var otp = new TemplateMessage("+919812345678", "unavora_otp_login", "hi", Category.AUTHENTICATION, List.of("482913"), "482913");
        JsonNode b = MetaCloudWhatsAppProvider.JSON.readTree(MetaCloudWhatsAppProvider.body(otp));
        JsonNode button = b.path("template").path("components").path(1);
        assertEquals("button", button.path("type").asString());
        assertEquals("url", button.path("sub_type").asString());
        assertEquals("482913", button.path("parameters").path(0).path("text").asString());
        assertFalse(otp.toString().contains("482913"));
        assertFalse(otp.toString().contains("9812345678"));
    }

    @Test
    void errorsAreClassifiedAsRetryableOrPermanent() {
        record Case(int status, String body, String code, boolean retryable) {}
        for (Case c : List.of(
                new Case(400, "{\"error\":{\"code\":131026,\"message\":\"Message undeliverable\"}}", "invalid_recipient", false),
                new Case(400, "{\"error\":{\"code\":131030,\"message\":\"Recipient not in allowed list\"}}", "invalid_recipient", false),
                new Case(400, "{\"error\":{\"code\":132001,\"message\":\"Template does not exist\"}}", "template_error", false),
                new Case(401, "{\"error\":{\"code\":190,\"message\":\"Invalid OAuth access token\"}}", "auth_error", false),
                new Case(400, "{\"error\":{\"code\":130429,\"message\":\"Rate limit hit\"}}", "throttled", true),
                new Case(429, "{}", "throttled", true),
                new Case(500, "<html>oops</html>", "provider_error", true),
                new Case(503, "{\"error\":{\"code\":131000}}", "provider_error", true),
                new Case(400, "{\"error\":{\"code\":100,\"message\":\"Invalid parameter\"}}", "bad_request", false))) {
            status = c.status();
            response = c.body();
            ProviderException e = assertThrows(ProviderException.class, () -> provider(Duration.ofSeconds(5)).send(utility()));
            assertEquals(c.code(), e.code(), "status " + c.status() + " " + c.body());
            assertEquals(c.retryable(), e.retryable(), c.code());
        }
    }

    @Test
    void aSlowProviderTimesOutAsRetryable() {
        delayMs = 1500;
        ProviderException e = assertThrows(ProviderException.class, () -> provider(Duration.ofMillis(300)).send(utility()));
        assertEquals("timeout", e.code());
        assertTrue(e.retryable());
    }

    @Test
    void anUnreachableProviderIsRetryable() {
        var p = new MetaCloudWhatsAppProvider("http://127.0.0.1:1/v21.0", "PHONE_ID", "TEST_TOKEN", Duration.ofMillis(500));
        ProviderException e = assertThrows(ProviderException.class, () -> p.send(utility()));
        assertTrue(e.retryable());
    }
}
