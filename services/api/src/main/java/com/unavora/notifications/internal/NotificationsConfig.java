package com.unavora.notifications.internal;

import com.unavora.notifications.api.EmailProvider;
import com.unavora.notifications.api.ProviderException;
import com.unavora.notifications.api.WhatsAppProvider;
import com.unavora.notifications.internal.email.SesEmailProvider;
import com.unavora.notifications.internal.email.SmtpEmailProvider;
import com.unavora.notifications.internal.whatsapp.MetaCloudWhatsAppProvider;
import com.unavora.notifications.internal.whatsapp.MockWhatsAppProvider;
import com.unavora.platform.PhoneNumbers;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.EnableScheduling;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;

/**
 * Chooses and validates the e-mail and WhatsApp providers. The application refuses to START with an unsafe
 * combination, so a misconfiguration can never silently send (or silently drop) messages:
 *  - {@code EMAIL_PROVIDER=ses} requires {@code SES_ENABLED=true}; SES_ENABLED is false everywhere until live tests are approved.
 *  - {@code WHATSAPP_PROVIDER=meta} requires {@code WHATSAPP_ENABLED=true} plus phone-number id, access token and app secret.
 *  - mock providers are refused in the staging and production profiles.
 *  - internal WhatsApp alert recipients must differ from the business sender number.
 * Defaults: both providers "disabled" and the worker off (application.yml); local uses Mailpit + mock WhatsApp.
 */
@Configuration
@EnableScheduling
class NotificationsConfig {

    record Settings(boolean enabled, int batchSize, int maxAttempts, Duration lease, Duration maxEventAge, String siteUrl,
                    List<String> internalEmails, List<String> internalWhatsApp, String senderNumber,
                    String otpTemplate, String appSecret, String verifyToken, String snsTopicArn, String region) {}

    @Bean
    Settings notificationSettings(
            @Value("${unavora.notifications.enabled:false}") boolean enabled,
            @Value("${unavora.notifications.batch-size:20}") int batch,
            @Value("${unavora.notifications.max-attempts:6}") int maxAttempts,
            @Value("${unavora.notifications.lease-seconds:120}") int lease,
            @Value("${unavora.notifications.max-event-age-hours:48}") int maxAgeHours,
            @Value("${unavora.notifications.site-url:http://localhost:3000}") String siteUrl,
            @Value("${unavora.notifications.email.internal-recipients:}") String internalEmails,
            @Value("${unavora.notifications.whatsapp.internal-alert-recipients:}") String internalWa,
            @Value("${unavora.notifications.whatsapp.sender-number:}") String sender,
            @Value("${unavora.notifications.whatsapp.otp-template:" + Templates.OTP_TEMPLATE_DEFAULT + "}") String otpTemplate,
            @Value("${unavora.notifications.whatsapp.app-secret:}") String appSecret,
            @Value("${unavora.notifications.whatsapp.verify-token:}") String verifyToken,
            @Value("${unavora.notifications.ses.sns-topic-arn:}") String topic,
            @Value("${unavora.notifications.ses.region:ap-south-1}") String region) {
        List<String> emails = csv(internalEmails);
        for (String e : emails) address(e, "EMAIL_INTERNAL_RECIPIENTS");
        List<String> wa = csv(internalWa).stream().map(PhoneNumbers::toE164).toList();
        String senderE164 = sender.isBlank() ? "" : PhoneNumbers.toE164(sender);
        if (!senderE164.isEmpty() && wa.contains(senderE164)) {
            throw new IllegalStateException("WHATSAPP_INTERNAL_ALERT_RECIPIENTS must not contain the WhatsApp sender number");
        }
        if (maxAttempts < 1 || maxAttempts > 20) throw new IllegalStateException("unavora.notifications.max-attempts must be 1..20");
        return new Settings(enabled, Math.max(1, batch), maxAttempts, Duration.ofSeconds(Math.max(30, lease)), Duration.ofHours(Math.max(1, maxAgeHours)), siteUrl,
                emails, wa, senderE164, otpTemplate, appSecret, verifyToken, topic, region);
    }

    @Bean
    EmailProvider emailProvider(Environment env, ObjectProvider<JavaMailSender> mail,
                                @Value("${unavora.notifications.email.provider:disabled}") String provider,
                                @Value("${unavora.notifications.email.from:}") String from,
                                @Value("${unavora.notifications.email.reply-to:}") String replyTo,
                                @Value("${unavora.notifications.ses.enabled:false}") boolean sesEnabled,
                                @Value("${unavora.notifications.ses.region:ap-south-1}") String region,
                                @Value("${unavora.notifications.ses.configuration-set:}") String configSet,
                                @Value("${unavora.notifications.ses.endpoint:}") String endpoint,
                                @Value("${unavora.notifications.timeout-ms:10000}") int timeoutMs) {
        return switch (provider) {
            case "disabled" -> disabledEmail();
            case "smtp" -> {
                JavaMailSender sender = mail.getIfAvailable();
                if (sender == null) throw new IllegalStateException("EMAIL_PROVIDER=smtp needs spring.mail.host (Mailpit locally)");
                yield new SmtpEmailProvider(sender, address(from, "EMAIL_FROM"), replyTo.isBlank() ? null : address(replyTo, "EMAIL_REPLY_TO"));
            }
            case "ses" -> {
                if (!sesEnabled) throw new IllegalStateException("EMAIL_PROVIDER=ses but SES_ENABLED is not true: refusing to start (no external e-mail until live testing is approved)");
                address(from, "EMAIL_FROM");
                if (!replyTo.isBlank()) address(replyTo, "EMAIL_REPLY_TO");
                if (endpoint.isBlank() && env.acceptsProfiles(Profiles.of("test"))) throw new IllegalStateException("SES in tests needs a local endpoint override");
                yield new SesEmailProvider(region, endpoint, DefaultCredentialsProvider.builder().build(), Duration.ofMillis(timeoutMs), from, replyTo, configSet);
            }
            default -> throw new IllegalStateException("Unknown EMAIL_PROVIDER " + provider + " (disabled | smtp | ses)");
        };
    }

    @Bean
    WhatsAppProvider whatsAppProvider(Environment env,
                                      @Value("${unavora.notifications.whatsapp.provider:disabled}") String provider,
                                      @Value("${unavora.notifications.whatsapp.enabled:false}") boolean enabled,
                                      @Value("${unavora.notifications.whatsapp.api-base:https://graph.facebook.com/v21.0}") String apiBase,
                                      @Value("${unavora.notifications.whatsapp.phone-number-id:}") String phoneNumberId,
                                      @Value("${unavora.notifications.whatsapp.access-token:}") String token,
                                      @Value("${unavora.notifications.whatsapp.app-secret:}") String appSecret,
                                      @Value("${unavora.notifications.timeout-ms:10000}") int timeoutMs) {
        boolean shared = env.acceptsProfiles(Profiles.of("staging", "production"));
        return switch (provider) {
            case "disabled" -> disabledWhatsApp();
            case "mock" -> {
                if (shared) throw new IllegalStateException("WHATSAPP_PROVIDER=mock is for local/test only");
                yield new MockWhatsAppProvider();
            }
            case "meta" -> {
                if (!enabled) throw new IllegalStateException("WHATSAPP_PROVIDER=meta but WHATSAPP_ENABLED is not true: refusing to start (no real WhatsApp until live testing is approved)");
                if (phoneNumberId.isBlank() || token.isBlank() || appSecret.isBlank()) {
                    throw new IllegalStateException("WHATSAPP_PROVIDER=meta needs WHATSAPP_PHONE_NUMBER_ID, WHATSAPP_ACCESS_TOKEN and WHATSAPP_APP_SECRET");
                }
                yield new MetaCloudWhatsAppProvider(apiBase, phoneNumberId, token, Duration.ofMillis(timeoutMs));
            }
            default -> throw new IllegalStateException("Unknown WHATSAPP_PROVIDER " + provider + " (disabled | mock | meta)");
        };
    }

    @Bean
    EmailRenderer emailRenderer(Settings s) { return new EmailRenderer(s.siteUrl()); }

    private static EmailProvider disabledEmail() {
        return new EmailProvider() {
            public Accepted send(Email e) { throw new ProviderException("channel_disabled", false, "E-mail delivery is disabled"); }
            public String name() { return "disabled"; }
        };
    }

    private static WhatsAppProvider disabledWhatsApp() {
        return new WhatsAppProvider() {
            public Accepted send(TemplateMessage m) { throw new ProviderException("channel_disabled", false, "WhatsApp delivery is disabled"); }
            public String name() { return "disabled"; }
        };
    }

    static InternetAddress address(String value, String setting) {
        try {
            InternetAddress a = new InternetAddress(value, true);
            a.validate();
            return a;
        } catch (AddressException e) {
            throw new IllegalStateException(setting + " is not a valid e-mail address");
        }
    }

    static List<String> csv(String s) {
        return s == null || s.isBlank() ? List.of() : Arrays.stream(s.split(",")).map(String::trim).filter(x -> !x.isEmpty()).toList();
    }
}
