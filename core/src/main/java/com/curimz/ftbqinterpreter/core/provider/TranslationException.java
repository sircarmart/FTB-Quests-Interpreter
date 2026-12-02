package com.curimz.ftbqinterpreter.core.provider;

/** Failure reported by a {@link TranslationProvider}. */
public class TranslationException extends Exception {

    public enum Kind {
        /** HTTP 429 or equivalent; caller should back off and/or fall through to the next provider. */
        RATE_LIMITED,
        /** Network error, timeout or HTTP 5xx; retry later. */
        UNAVAILABLE,
        /** Response could not be parsed or had the wrong number of entries. */
        BAD_RESPONSE,
        /** Target language not supported by this provider. */
        UNSUPPORTED_LANGUAGE
    }

    private final Kind kind;

    public TranslationException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public TranslationException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
