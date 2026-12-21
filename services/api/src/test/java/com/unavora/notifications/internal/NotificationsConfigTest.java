package com.unavora.notifications.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.mail.javamail.JavaMailSender;

/** The application must refuse to start with any configuration that could send real messages by accident. */
class NotificationsConfigTest {
    final NotificationsConfig c = new NotificationsConfig();
    final StandardEnvironment local = new StandardEnvironment();
    final StandardEnvironment production = new StandardEnvironment();
    { production.setActiveProfiles("production"); }
    final StaticListableBeanFactory noMail = new StaticListableBeanFactory();

    IllegalStateException refused(Runnable r) { return assertThrows(IllegalStateException.class, r::run); }

    @Test
    void sesNeedsSesEnabled() {
        var e = refused(() -> c.emailProvider(local, noMail.getBeanProvider(JavaMailSender.class), "ses", "a@example.test", "", false, "ap-south-1", "", "", 1000));
        assertTrue(e.getMessage().contains("SES_ENABLED"));
    }

    @Test
    void metaNeedsWhatsAppEnabledAndCredentials() {
        assertTrue(refused(() -> c.whatsAppProvider(local, "meta", false, "https://graph.facebook.com/v21.0", "id", "token", "secret", 1000))
                .getMessage().contains("WHATSAPP_ENABLED"));
        assertTrue(refused(() -> c.whatsAppProvider(local, "meta", true, "https://graph.facebook.com/v21.0", "", "token", "secret", 1000))
                .getMessage().contains("WHATSAPP_PHONE_NUMBER_ID"));
    }

    @Test
    void mocksAreRefusedOutsideLocalAndTest() {
        refused(() -> c.whatsAppProvider(production, "mock", false, "", "", "", "", 1000));
        assertEquals("mock", c.whatsAppProvider(local, "mock", false, "", "", "", "", 1000).name());
    }

    @Test
    void smtpNeedsAMailServerAndValidAddresses() {
        refused(() -> c.emailProvider(local, noMail.getBeanProvider(JavaMailSender.class), "smtp", "a@example.test", "", false, "ap-south-1", "", "", 1000));
        refused(() -> NotificationsConfig.address("not an address", "EMAIL_FROM"));
        refused(() -> c.emailProvider(local, noMail.getBeanProvider(JavaMailSender.class), "postmark", "a@example.test", "", false, "", "", "", 1000));
    }

    @Test
    void internalAlertsMustNotGoToTheSenderNumber() {
        var e = refused(() -> c.notificationSettings(true, 20, 6, 120, 48, "http://localhost:3000", "", "+91 98765 43210", "+919876543210",
                "unavora_otp_login", "", "", "", "ap-south-1"));
        assertTrue(e.getMessage().contains("sender"));
        var ok = c.notificationSettings(true, 20, 6, 120, 48, "http://localhost:3000", "ops@example.test", "+919000000001", "+919876543210",
                "unavora_otp_login", "", "", "", "ap-south-1");
        assertEquals("+919000000001", ok.internalWhatsApp().get(0));
    }

    @Test
    void defaultsAreDisabled() {
        assertEquals("disabled", c.emailProvider(local, noMail.getBeanProvider(JavaMailSender.class), "disabled", "", "", false, "", "", "", 1000).name());
        assertEquals("disabled", c.whatsAppProvider(local, "disabled", false, "", "", "", "", 1000).name());
    }
}
