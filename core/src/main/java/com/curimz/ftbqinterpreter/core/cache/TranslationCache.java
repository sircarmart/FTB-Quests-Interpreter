package com.curimz.ftbqinterpreter.core.cache;

import java.util.Optional;

/**
 * Translations for one Minecraft locale, keyed by the exact original raw string. Must be thread-safe.
 * Persistence (debounced atomic JSON writes) is implemented in WP1.
 */
public interface TranslationCache {

    /** The Minecraft locale this cache holds, e.g. {@code "es_mx"}. */
    String locale();

    /** @return the translated raw string for {@code original}, if cached */
    Optional<String> get(String original);

    void put(String original, String translated, String providerId);

    /** Writes pending changes to disk now. Safe to call from any thread. */
    void flush();

    /** Removes all entries (memory and disk). */
    void clear();
}
