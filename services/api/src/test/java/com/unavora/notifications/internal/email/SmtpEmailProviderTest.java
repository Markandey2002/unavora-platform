package com.unavora.notifications.internal.email;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.unavora.notifications.api.EmailProvider.Email;
import com.unavora.notifications.api.ProviderException;
import jakarta.mail.internet.InternetAddress;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSenderImpl;

/** Mail server down (e.g. Mailpit not started): a retryable failure, so the job is retried later, never lost. */
class SmtpEmailProviderTest {
    @Test
    void anUnreachableMailServerIsRetryable() throws Exception {
        JavaMailSenderImpl mail = new JavaMailSenderImpl();
        mail.setHost("127.0.0.1");
        mail.setPort(1);
        mail.getJavaMailProperties().put("mail.smtp.connectiontimeout", "1000");
        var p = new SmtpEmailProvider(mail, new InternetAddress("sender@example.test"), null);
        ProviderException e = assertThrows(ProviderException.class, () -> p.send(new Email("c@example.test", "s", "<p>h</p>", "h", "job-1")));
        assertEquals("smtp_unavailable", e.code());
        assertTrue(e.retryable());
    }
}
