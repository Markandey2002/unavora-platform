package com.unavora.notifications.internal.email;

import com.unavora.notifications.api.EmailProvider;
import com.unavora.notifications.api.ProviderException;
import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;

/**
 * SMTP delivery. Used LOCALLY with Mailpit (127.0.0.1:1025): every message stays on this machine and can be inspected
 * at http://localhost:8025. It can also serve any SMTP relay later, but production uses {@link SesEmailProvider}.
 */
public class SmtpEmailProvider implements EmailProvider {
    private final JavaMailSender mail;
    private final InternetAddress from;
    private final InternetAddress replyTo;

    public SmtpEmailProvider(JavaMailSender mail, InternetAddress from, InternetAddress replyTo) {
        this.mail = mail;
        this.from = from;
        this.replyTo = replyTo;
    }

    @Override
    public Accepted send(Email email) {
        try {
            MimeMessage msg = mail.createMimeMessage();
            MimeMessageHelper h = new MimeMessageHelper(msg, true, StandardCharsets.UTF_8.name());
            h.setFrom(from);
            if (replyTo != null) h.setReplyTo(replyTo);
            h.setTo(email.to());
            h.setSubject(email.subject());
            h.setText(email.text(), email.html());           // multipart/alternative: plain text + HTML
            msg.setHeader("X-Unavora-Ref", email.messageRef());
            mail.send(msg);
            String id = msg.getMessageID();
            return new Accepted("smtp", id != null ? id : "smtp-" + email.messageRef());
        } catch (MailAuthenticationException e) {
            throw new ProviderException("smtp_auth_failed", false, "SMTP authentication failed", e);
        } catch (MailSendException e) {
            boolean recipient = e.getFailedMessages().values().stream().anyMatch(SendFailedException.class::isInstance);
            throw recipient
                    ? new ProviderException("invalid_recipient", false, "SMTP server refused the recipient", e)
                    : new ProviderException("smtp_unavailable", true, "SMTP server not reachable", e);
        } catch (MailException e) {
            throw new ProviderException("smtp_unavailable", true, "SMTP send failed", e);
        } catch (MessagingException e) {
            throw new ProviderException("invalid_message", false, "E-mail could not be built", e);
        }
    }

    @Override public String name() { return "smtp"; }
}
