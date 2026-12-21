package com.unavora.notifications.internal.whatsapp;

import com.unavora.notifications.api.ProviderException;
import com.unavora.notifications.api.WhatsAppProvider;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * LOCAL/TEST ONLY (refused in staging/production by NotificationsConfig). Nothing leaves the machine: messages are kept
 * in memory for tests and for {@code GET /internal/v1/dev/mock-whatsapp/messages}. Tests can make it fail on purpose
 * ({@link #failNext}) to exercise retries and dead letters.
 */
public class MockWhatsAppProvider implements WhatsAppProvider {
    private static final Logger log = LoggerFactory.getLogger(MockWhatsAppProvider.class);
    private static final int CAPACITY = 500;

    public record Sent(String messageId, TemplateMessage message, Instant at) {}

    private final ConcurrentLinkedDeque<Sent> outbox = new ConcurrentLinkedDeque<>();
    private volatile Function<TemplateMessage, ProviderException> failure;

    @Override
    public Accepted send(TemplateMessage m) {
        Function<TemplateMessage, ProviderException> f = failure;
        if (f != null) {
            ProviderException e = f.apply(m);
            if (e != null) throw e;
        }
        String id = "wamid.mock-" + UUID.randomUUID();
        outbox.addFirst(new Sent(id, m, Instant.now()));
        while (outbox.size() > CAPACITY) outbox.pollLast();
        log.info("MOCK WhatsApp {} accepted as {}; not sent to any provider", m, id);
        return new Accepted("mock", id);
    }

    public List<Sent> sent() { return List.copyOf(outbox); }

    public void clear() { outbox.clear(); failure = null; }

    /** Tests: return an exception to throw for a message, or null to accept it. Pass null to stop failing. */
    public void failNext(Function<TemplateMessage, ProviderException> f) { this.failure = f; }

    @Override public String name() { return "mock"; }
}
