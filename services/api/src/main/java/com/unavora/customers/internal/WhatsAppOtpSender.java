package com.unavora.customers.internal;

/**
 * Sends a one-time code to a WhatsApp number. Implementations: {@link MockWhatsAppOtpSender} (local/test) and
 * {@link ProviderWhatsAppOtpSender} (Meta WhatsApp Cloud API authentication template, used only when
 * {@code unavora.otp.whatsapp.mode=meta} and WhatsApp is enabled). Failures are {@code ProviderException}s.
 */
interface WhatsAppOtpSender {

    record Sent(String provider, String providerMessageId) {}

    Sent send(String phoneE164, String code, String language);

    /** Provider name stored on the verification row before the send (mock | meta | disabled). */
    String name();
}
