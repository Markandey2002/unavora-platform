package com.unavora.notifications.api;

/**
 * A provider refused or could not take a message. {@code retryable} decides between a scheduled retry (timeouts,
 * throttling, 5xx) and a permanent failure (invalid recipient, rejected template, bad configuration).
 * Messages never contain message bodies, OTP codes or credentials.
 */
public class ProviderException extends RuntimeException {
    private final String code;
    private final boolean retryable;

    public ProviderException(String code, boolean retryable, String message) {
        super(message);
        this.code = code;
        this.retryable = retryable;
    }

    public ProviderException(String code, boolean retryable, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.retryable = retryable;
    }

    /** Short machine code stored on the job, e.g. {@code timeout}, {@code invalid_recipient}, {@code throttled}. */
    public String code() { return code; }

    public boolean retryable() { return retryable; }
}
