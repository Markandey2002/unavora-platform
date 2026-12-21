package com.unavora.notifications.internal.webhooks;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class SnsMessageVerifierTest {
    static final JsonMapper JSON = JsonMapper.builder().build();

    /** Signs an SNS message exactly as AWS does, with a local key pair. */
    static String signed(KeyPair keys, Map<String, String> fields, String version) throws Exception {
        Map<String, String> m = new LinkedHashMap<>(fields);
        m.put("SignatureVersion", version);
        m.putIfAbsent("SigningCertURL", "https://sns.ap-south-1.amazonaws.com/SimpleNotificationService-test.pem");
        Signature s = Signature.getInstance("1".equals(version) ? "SHA1withRSA" : "SHA256withRSA");
        s.initSign(keys.getPrivate());
        s.update(SnsMessageVerifier.canonical(JSON.readTree(JSON.writeValueAsString(m))).getBytes(StandardCharsets.UTF_8));
        m.put("Signature", Base64.getEncoder().encodeToString(s.sign()));
        return JSON.writeValueAsString(m);
    }

    static KeyPair keys() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        return g.generateKeyPair();
    }

    static Map<String, String> notification() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Type", "Notification");
        m.put("MessageId", "11111111-2222-3333-4444-555555555555");
        m.put("TopicArn", "arn:aws:sns:ap-south-1:000000000000:unavora-ses-events-test");
        m.put("Message", "{\"eventType\":\"Delivery\",\"mail\":{\"messageId\":\"abc\"}}");
        m.put("Timestamp", "2026-11-14T10:00:00.000Z");
        return m;
    }

    @Test
    void acceptsValidSignaturesV1AndV2AndRejectsTampering() throws Exception {
        KeyPair k = keys();
        SnsMessageVerifier v = new SnsMessageVerifier(uri -> k.getPublic());
        for (String version : new String[]{"1", "2"}) {
            JsonNode ok = JSON.readTree(signed(k, notification(), version));
            assertTrue(v.verify(ok), "v" + version);
            Map<String, Object> tampered = JSON.readValue(JSON.writeValueAsString(ok), Map.class);
            tampered.put("Message", "{\"eventType\":\"Delivery\",\"mail\":{\"messageId\":\"someone-else\"}}");
            assertFalse(v.verify(JSON.readTree(JSON.writeValueAsString(tampered))), "tampered v" + version);
        }
    }

    @Test
    void rejectsAWrongKeyUntrustedCertificateHostsAndUnknownVersions() throws Exception {
        KeyPair real = keys(), attacker = keys();
        SnsMessageVerifier v = new SnsMessageVerifier(uri -> real.getPublic());
        assertFalse(v.verify(JSON.readTree(signed(attacker, notification(), "2"))), "signed with another key");
        for (String url : new String[]{"https://evil.example.com/cert.pem", "http://sns.ap-south-1.amazonaws.com/c.pem",
                "https://sns.ap-south-1.amazonaws.com.evil.com/c.pem", "https://sns.ap-south-1.amazonaws.com:8443/c.pem",
                "https://sns.ap-south-1.amazonaws.com/c.txt"}) {
            Map<String, String> m = notification();
            m.put("SigningCertURL", url);
            assertFalse(v.verify(JSON.readTree(signed(real, m, "2"))), url);
        }
        assertFalse(v.verify(JSON.readTree(signed(real, notification(), "3"))), "unknown version");
        assertTrue(SnsMessageVerifier.trustedAwsUrl(URI.create("https://sns.ap-south-1.amazonaws.com/?Action=ConfirmSubscription")));
    }
}
