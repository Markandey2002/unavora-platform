package com.unavora.customers.internal;

import com.unavora.notifications.api.WhatsAppProvider;
import java.util.List;

/**
 * One-time code via an approved WhatsApp AUTHENTICATION template (copy-code button). The code is passed to the provider
 * only; it is never logged (TemplateMessage.toString masks everything) and never returned by the API.
 */
class ProviderWhatsAppOtpSender implements WhatsAppOtpSender {
    private final WhatsAppProvider provider;
    private final String template;

    ProviderWhatsAppOtpSender(WhatsAppProvider provider, String template) {
        this.provider = provider;
        this.template = template;
    }

    @Override
    public Sent send(String phoneE164, String code, String language) {
        WhatsAppProvider.Accepted a = provider.send(new WhatsAppProvider.TemplateMessage(phoneE164, template, language,
                WhatsAppProvider.Category.AUTHENTICATION, List.of(code), code));
        return new Sent(a.provider(), a.messageId());
    }

    @Override
    public String name() { return provider.name(); }
}
