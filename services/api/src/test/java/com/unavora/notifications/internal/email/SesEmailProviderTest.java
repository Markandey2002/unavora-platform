package com.unavora.notifications.internal.email;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import com.unavora.notifications.api.EmailProvider.Email;
import com.unavora.notifications.api.ProviderException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;

/**
 * The SES v2 adapter (real AWS SDK) against a local HTTP stub via endpoint override: the request is signed with FAKE
 * credentials and never leaves 127.0.0.1. No AWS account, no SES identity, no e-mail sent.
 */
class SesEmailProviderTest {
    HttpServer server;
    final AtomicReference<String> lastBody = new AtomicReference<>();
    final AtomicReference<String> lastPath = new AtomicReference<>();
    final AtomicReference<String> lastAuth = new AtomicReference<>();
    volatile int status = 200;
    volatile String errorType;
    volatile String response = "{\"MessageId\":\"0109019a-ses-test-message-id\"}";

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            lastPath.set(ex.getRequestURI().getPath());
            lastAuth.set(ex.getRequestHeaders().getFirst("Authorization"));
            lastBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (errorType != null) ex.getResponseHeaders().add("x-amzn-ErrorType", errorType);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            byte[] b = response.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() { server.stop(0); }

    SesEmailProvider ses() {
        return new SesEmailProvider("ap-south-1", "http://127.0.0.1:" + server.getAddress().getPort(),
                StaticCredentialsProvider.create(AwsBasicCredentials.create("AKIDTESTONLY", "test-secret-not-real")),
                Duration.ofSeconds(3), "UNAVORA ANANT REAL ESTATE <sender@example.test>", "reply@example.test", "unavora-transactional");
    }

    Email email() {
        return new Email("customer@example.test", "We received your enquiry (LEAD-000001)", "<p>Hello</p>", "Hello", "job-123");
    }

    @Test
    void sendsThroughSesV2WithSubjectHtmlTextReplyToConfigurationSetAndTag() {
        var a = ses().send(email());
        assertEquals("ses", a.provider());
        assertEquals("0109019a-ses-test-message-id", a.messageId());
        assertEquals("/v2/email/outbound-emails", lastPath.get());
        assertTrue(lastAuth.get().startsWith("AWS4-HMAC-SHA256"), "SigV4-signed");
        assertTrue(lastAuth.get().contains("/ap-south-1/ses/"), "region ap-south-1");
        String b = lastBody.get();
        for (String expected : new String[]{"customer@example.test", "sender@example.test", "reply@example.test",
                "unavora-transactional", "unavora_ref", "job-123", "We received your enquiry", "<p>Hello</p>"}) {
            assertTrue(b.contains(expected), "request contains " + expected);
        }
    }

    @Test
    void sesErrorsAreClassified() {
        record Case(int status, String type, String code, boolean retryable) {}
        for (Case c : new Case[]{
                new Case(400, "MessageRejected", "rejected", false),
                new Case(400, "MailFromDomainNotVerifiedException", "sender_not_verified", false),
                new Case(429, "TooManyRequestsException", "throttled", true),
                new Case(400, "LimitExceededException", "throttled", true),
                new Case(500, "InternalFailure", "provider_error", true),
                new Case(400, "BadRequestException", "bad_request", false)}) {
            status = c.status();
            errorType = c.type();
            response = "{\"message\":\"stub " + c.type() + "\"}";
            ProviderException e = assertThrows(ProviderException.class, () -> ses().send(email()));
            assertEquals(c.code(), e.code(), c.type());
            assertEquals(c.retryable(), e.retryable(), c.type());
            assertFalse(e.getMessage().contains("Hello"), "no message content in errors");
        }
    }

    @Test
    void unreachableSesIsRetryable() {
        var p = new SesEmailProvider("ap-south-1", "http://127.0.0.1:1",
                StaticCredentialsProvider.create(AwsBasicCredentials.create("AKIDTESTONLY", "x")), Duration.ofMillis(500),
                "sender@example.test", null, null);
        ProviderException e = assertThrows(ProviderException.class, () -> p.send(email()));
        assertTrue(e.retryable());
    }
}
