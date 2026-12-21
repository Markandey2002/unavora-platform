package com.unavora.notifications.internal.webhooks;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Meta WhatsApp Cloud API webhook.
 *  - GET: subscription handshake — echoes {@code hub.challenge} only for {@code hub.mode=subscribe} and the configured
 *    verify token (constant-time comparison).
 *  - POST: {@code X-Hub-Signature-256: sha256=<hex HMAC-SHA256(app secret, raw body)>} is verified over the exact bytes
 *    received before anything is parsed; a missing or wrong signature is rejected with 401 and nothing is stored.
 *    Each status item is stored once in {@code webhook_events} (key: message id + status) so Meta's retries and
 *    duplicates are harmless. Message bodies sent by customers are not stored by this release.
 * Disabled (404) until a verify token and an app secret are configured.
 */
@RestController
class WhatsAppWebhookController {
    private static final Logger log = LoggerFactory.getLogger(WhatsAppWebhookController.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final DeliveryStatusService statuses;
    private final String verifyToken;
    private final String appSecret;

    WhatsAppWebhookController(DeliveryStatusService statuses,
                              @Value("${unavora.notifications.whatsapp.verify-token:}") String verifyToken,
                              @Value("${unavora.notifications.whatsapp.app-secret:}") String appSecret) {
        this.statuses = statuses;
        this.verifyToken = verifyToken;
        this.appSecret = appSecret;
    }

    @GetMapping(value = "/webhooks/whatsapp", produces = MediaType.TEXT_PLAIN_VALUE)
    ResponseEntity<String> verify(@RequestParam(name = "hub.mode", required = false) String mode,
                                  @RequestParam(name = "hub.verify_token", required = false) String token,
                                  @RequestParam(name = "hub.challenge", required = false) String challenge) {
        if (verifyToken.isBlank()) return ResponseEntity.notFound().build();
        if ("subscribe".equals(mode) && token != null && challenge != null && constantTimeEquals(token, verifyToken)) {
            return ResponseEntity.ok(challenge);
        }
        return ResponseEntity.status(403).build();
    }

    @PostMapping(value = "/webhooks/whatsapp", consumes = MediaType.ALL_VALUE)
    ResponseEntity<Void> receive(@RequestHeader(value = "X-Hub-Signature-256", required = false) String signature,
                                 @RequestBody(required = false) byte[] body) {
        if (appSecret.isBlank()) return ResponseEntity.notFound().build();
        if (body == null || !validSignature(appSecret, body, signature)) {
            log.warn("WhatsApp webhook rejected: invalid or missing signature");
            return ResponseEntity.status(401).build();
        }
        JsonNode root = JSON.readTree(new String(body, StandardCharsets.UTF_8));
        int applied = 0, duplicates = 0;
        for (JsonNode entry : root.path("entry")) {
            for (JsonNode change : entry.path("changes")) {
                for (JsonNode st : change.path("value").path("statuses")) {
                    String id = st.path("id").asString(""), status = st.path("status").asString("");
                    if (id.isBlank() || !status.matches("sent|delivered|read|failed")) continue;
                    String key = id + ":" + status;
                    if (!statuses.record("whatsapp", key, "status." + status, st.toString())) { duplicates++; continue; }
                    String error = st.path("errors").path(0).path("code").isMissingNode() ? null : "wa_" + st.path("errors").path(0).path("code").asString();
                    applied += statuses.apply("meta", id, status, error, key);
                    if ("failed".equals(status) && "wa_131026".equals(error)) {
                        // not a WhatsApp user / undeliverable: stop trying this number
                        String to = st.path("recipient_id").asString("");
                        if (!to.isBlank()) statuses.suppress("whatsapp", "+" + to.replaceAll("\\D", ""), "invalid", "whatsapp_webhook");
                    }
                }
            }
        }
        log.info("WhatsApp webhook: {} status update(s) applied, {} duplicate(s) ignored", applied, duplicates);
        return ResponseEntity.ok().build();   // 200 quickly so Meta does not retry
    }

    static boolean validSignature(String secret, byte[] body, String header) {
        if (header == null || !header.startsWith("sha256=")) return false;
        byte[] expected;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            expected = mac.doFinal(body);
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            return false;
        }
        byte[] given;
        try {
            given = HexFormat.of().parseHex(header.substring(7).trim().toLowerCase());
        } catch (IllegalArgumentException e) {
            return false;
        }
        return MessageDigest.isEqual(expected, given);
    }

    private static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
