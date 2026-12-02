package com.curimz.ftbqinterpreter.core.provider;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * A machine-translation backend. Implementations must be thread-safe and must never block the caller:
 * all network I/O happens on the returned future.
 */
public interface TranslationProvider {

    /** Stable identifier used in config and stored with cached entries, e.g. {@code "google_free"}. */
    String id();

    /** Whether this provider can translate into the given provider-specific language code. */
    boolean supports(String targetLang);

    /**
     * Translates every text in order. The returned list must have exactly {@code texts.size()} entries.
     *
     * @param texts      plain text runs (formatting already stripped out by the text layer)
     * @param sourceLang provider language code, or {@code "auto"}
     * @param targetLang provider language code
     * @return future completing with translations, or exceptionally with {@link TranslationException}
     */
    CompletableFuture<List<String>> translate(List<String> texts, String sourceLang, String targetLang);

    /** Upper bound on the summed length of {@code texts} in a single {@link #translate} call. */
    int maxCharsPerRequest();
}
