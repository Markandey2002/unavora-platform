package com.unavora.notifications.api;

/**
 * Sends one transactional e-mail (Amazon SES v2 in production, SMTP to Mailpit locally). Implementations never log
 * message bodies or credentials.
 */
public interface EmailProvider {

    /**
     * @param messageRef our job id, sent as a tag/header so provider events can be matched even before the provider
     *                   message id is stored
     */
    record Email(String to, String subject, String html, String text, String messageRef) {}

    record Accepted(String provider, String messageId) {}

    /** @throws ProviderException with a retryable flag when the provider does not accept the message */
    Accepted send(Email email);

    /** {@code ses}, {@code smtp} or {@code disabled}. */
    String name();
}
