package com.unavora.notifications.api;

import java.util.List;

/**
 * Sends approved WhatsApp template messages (Meta WhatsApp Cloud API in production, an in-memory mock locally).
 * Only template messages are supported: business-initiated free-form messages are not allowed by WhatsApp outside a
 * 24-hour customer service window, and this release sends no marketing.
 */
public interface WhatsAppProvider {

    /** Template category as registered with Meta. MARKETING is refused by the dispatcher in this release. */
    enum Category { AUTHENTICATION, UTILITY, MARKETING }

    /**
     * @param toE164      recipient in E.164 (+91…)
     * @param template    Meta template name (approved in WhatsApp Manager)
     * @param language    Meta language code (en, hi)
     * @param bodyParams  ordered values for {{1}}, {{2}}, … in the template body
     * @param otpCode     authentication templates only: the code for the copy-code button (never logged)
     */
    record TemplateMessage(String toE164, String template, String language, Category category, List<String> bodyParams,
                           String otpCode) {
        @Override public String toString() {   // never print the code or the parameters
            return "TemplateMessage[to=" + mask(toE164) + ", template=" + template + ", language=" + language + "]";
        }
    }

    record Accepted(String provider, String messageId) {}

    /** @throws ProviderException with a retryable flag when the provider does not accept the message */
    Accepted send(TemplateMessage message);

    /** Short provider name stored with jobs and verifications: {@code meta}, {@code mock}, {@code disabled}. */
    String name();

    static String mask(String phone) {
        if (phone == null || phone.length() <= 6) return "****";
        return phone.substring(0, 3) + "*".repeat(phone.length() - 7) + phone.substring(phone.length() - 4);
    }
}
