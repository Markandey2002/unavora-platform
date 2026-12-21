package com.unavora.notifications.internal.webhooks;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Amazon SES events: SES configuration set → event destination SNS topic → HTTPS subscription to this endpoint.
 * Only messages whose SNS signature verifies AND whose TopicArn equals {@code SES_SNS_TOPIC_ARN} are accepted.
 * SubscriptionConfirmation: the SubscribeURL is called only after both checks and only on an sns.*.amazonaws.com host.
 * Handled SES event types: Delivery → delivered; Bounce (Permanent) and Complaint → failed + suppression list;
 * Reject / Rendering Failure → failed; Bounce (Transient), DeliveryDelay, Send, Open, Click → recorded only.
 * Disabled (404) until a topic ARN is configured.
 */
@RestController
class SesWebhookController {
    private static final Logger log = LoggerFactory.getLogger(SesWebhookController.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final SnsMessageVerifier verifier;
    private final DeliveryStatusService statuses;
    private final String topicArn;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    SesWebhookController(SnsMessageVerifier verifier, DeliveryStatusService statuses,
                         @Value("${unavora.notifications.ses.sns-topic-arn:}") String topicArn) {
        this.verifier = verifier;
        this.statuses = statuses;
        this.topicArn = topicArn;
    }

    @PostMapping(value = "/webhooks/ses", consumes = MediaType.ALL_VALUE)
    ResponseEntity<Void> receive(@RequestBody(required = false) byte[] body) {
        if (topicArn.isBlank()) return ResponseEntity.notFound().build();
        JsonNode m;
        try {
            m = JSON.readTree(new String(body == null ? new byte[0] : body, StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().build();
        }
        if (!topicArn.equals(m.path("TopicArn").asString("")) || !verifier.verify(m)) {
            log.warn("SES/SNS webhook rejected: wrong topic or invalid signature");
            return ResponseEntity.status(401).build();
        }
        String type = m.path("Type").asString("");
        switch (type) {
            case "SubscriptionConfirmation" -> confirm(m);
            case "Notification" -> notification(m);
            default -> { /* UnsubscribeConfirmation: nothing to do */ }
        }
        return ResponseEntity.ok().build();
    }

    private void confirm(JsonNode m) {
        URI url = URI.create(m.path("SubscribeURL").asString(""));
        if (!SnsMessageVerifier.trustedAwsUrl(url)) { log.warn("SNS SubscribeURL host not trusted"); return; }
        if (!statuses.record("ses", "subscription:" + m.path("MessageId").asString(), "subscription", m.toString())) return;
        try {
            int code = http.send(HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.discarding()).statusCode();
            log.info("SNS subscription confirmation returned {}", code);
        } catch (Exception e) {
            log.warn("SNS subscription confirmation failed: {}", e.getClass().getSimpleName());
        }
    }

    private void notification(JsonNode sns) {
        JsonNode ev = JSON.readTree(sns.path("Message").asString("{}"));
        String eventType = ev.path("eventType").asString(ev.path("notificationType").asString(""));
        String messageId = ev.path("mail").path("messageId").asString("");
        if (messageId.isBlank()) return;
        String key = sns.path("MessageId").asString(messageId + ":" + eventType);
        if (!statuses.record("ses", key, eventType, sns.path("Message").asString(""))) return;   // duplicate delivery
        switch (eventType) {
            case "Delivery" -> statuses.apply("ses", messageId, "delivered", null, key);
            case "Bounce" -> {
                if ("Permanent".equals(ev.path("bounce").path("bounceType").asString(""))) {
                    statuses.apply("ses", messageId, "failed", "ses_bounce_permanent", key);
                    for (JsonNode r : ev.path("bounce").path("bouncedRecipients")) {
                        statuses.suppress("email", r.path("emailAddress").asString(""), "bounce", "ses_webhook");
                    }
                } else {
                    statuses.apply("ses", messageId, "none", null, key);   // transient: logged as received only
                }
            }
            case "Complaint" -> {
                statuses.apply("ses", messageId, "failed", "ses_complaint", key);
                for (JsonNode r : ev.path("complaint").path("complainedRecipients")) {
                    statuses.suppress("email", r.path("emailAddress").asString(""), "complaint", "ses_webhook");
                }
            }
            case "Reject" -> statuses.apply("ses", messageId, "failed", "ses_reject", key);
            case "Rendering Failure" -> statuses.apply("ses", messageId, "failed", "ses_rendering_failure", key);
            default -> statuses.apply("ses", messageId, "none", null, key);   // Send, DeliveryDelay, Open, Click
        }
    }
}
