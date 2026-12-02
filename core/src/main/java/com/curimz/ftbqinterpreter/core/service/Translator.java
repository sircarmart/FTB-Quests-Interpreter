package com.curimz.ftbqinterpreter.core.service;

/**
 * Entry point used by loader adapters. Implemented in WP2 ({@code TranslationService}), wiring together
 * {@link com.curimz.ftbqinterpreter.core.text.TextProtector}, {@link com.curimz.ftbqinterpreter.core.cache.TranslationCache},
 * {@link com.curimz.ftbqinterpreter.core.locale.LocaleMapper} and the provider chain.
 */
public interface Translator {

    /**
     * Never blocks and never throws. Returns the cached translation of {@code raw} for the active locale;
     * on a miss, queues {@code raw} for background translation and returns {@code raw} unchanged.
     */
    String translateOrQueue(String raw);

    /** Switches the active Minecraft locale (loads that locale's cache, drops queued work for the old one). */
    void setLocale(String minecraftLocale);

    /** Called (on a background thread) after a batch of new translations was stored. */
    void setOnTranslationsReady(Runnable listener);

    /** Flushes caches and stops worker threads. */
    void shutdown();
}
