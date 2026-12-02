package com.curimz.ftbqinterpreter.core.service;

import java.time.Duration;

/**
 * Tuning for {@link TranslationService}. Immutable; build with {@link #defaults()} and the {@code with...} methods.
 *
 * @param sourceLanguage         provider source language code, {@code auto} to let the provider detect it
 * @param targetLanguageOverride when non-blank, used as the target language for every provider instead of the
 *                               locale mapping (config {@code forceTargetLanguage})
 * @param requestsPerSecond      global rate limit across all providers
 * @param failureCooldown        how long a string that could not be translated is left alone before retrying
 * @param backoffInitial         first per-provider back-off after RATE_LIMITED / UNAVAILABLE
 * @param backoffMax             back-off cap (doubles on each consecutive failure)
 * @param maxQueueSize           pending strings kept; the oldest are dropped beyond this
 * @param maxStringsPerBatch     max raw strings packed into one provider call
 * @param maxAttempts            transient-failure rounds before a string goes into the failure cool-down
 * @param providerTimeout        max wait for one provider call (provider-internal retries included)
 */
public record TranslatorSettings(
        String sourceLanguage,
        String targetLanguageOverride,
        double requestsPerSecond,
        Duration failureCooldown,
        Duration backoffInitial,
        Duration backoffMax,
        int maxQueueSize,
        int maxStringsPerBatch,
        int maxAttempts,
        Duration providerTimeout) {

    public TranslatorSettings {
        sourceLanguage = sourceLanguage == null || sourceLanguage.isBlank() ? "auto" : sourceLanguage.trim();
        targetLanguageOverride = targetLanguageOverride == null || targetLanguageOverride.isBlank()
                ? null : targetLanguageOverride.trim();
        requestsPerSecond = requestsPerSecond > 0 ? requestsPerSecond : 2.0;
        failureCooldown = positiveOr(failureCooldown, Duration.ofMinutes(10));
        backoffInitial = positiveOr(backoffInitial, Duration.ofSeconds(2));
        backoffMax = positiveOr(backoffMax, Duration.ofMinutes(5));
        maxQueueSize = maxQueueSize > 0 ? maxQueueSize : 2000;
        maxStringsPerBatch = maxStringsPerBatch > 0 ? maxStringsPerBatch : 40;
        maxAttempts = maxAttempts > 0 ? maxAttempts : 3;
        providerTimeout = positiveOr(providerTimeout, Duration.ofSeconds(60));
    }

    public static TranslatorSettings defaults() {
        return new TranslatorSettings("auto", null, 2.0, Duration.ofMinutes(10), Duration.ofSeconds(2),
                Duration.ofMinutes(5), 2000, 40, 3, Duration.ofSeconds(60));
    }

    public TranslatorSettings withSourceLanguage(String v) {
        return new TranslatorSettings(v, targetLanguageOverride, requestsPerSecond, failureCooldown, backoffInitial,
                backoffMax, maxQueueSize, maxStringsPerBatch, maxAttempts, providerTimeout);
    }

    public TranslatorSettings withTargetLanguageOverride(String v) {
        return new TranslatorSettings(sourceLanguage, v, requestsPerSecond, failureCooldown, backoffInitial,
                backoffMax, maxQueueSize, maxStringsPerBatch, maxAttempts, providerTimeout);
    }

    public TranslatorSettings withRequestsPerSecond(double v) {
        return new TranslatorSettings(sourceLanguage, targetLanguageOverride, v, failureCooldown, backoffInitial,
                backoffMax, maxQueueSize, maxStringsPerBatch, maxAttempts, providerTimeout);
    }

    public TranslatorSettings withFailureCooldown(Duration v) {
        return new TranslatorSettings(sourceLanguage, targetLanguageOverride, requestsPerSecond, v, backoffInitial,
                backoffMax, maxQueueSize, maxStringsPerBatch, maxAttempts, providerTimeout);
    }

    public TranslatorSettings withBackoff(Duration initial, Duration max) {
        return new TranslatorSettings(sourceLanguage, targetLanguageOverride, requestsPerSecond, failureCooldown,
                initial, max, maxQueueSize, maxStringsPerBatch, maxAttempts, providerTimeout);
    }

    public TranslatorSettings withMaxQueueSize(int v) {
        return new TranslatorSettings(sourceLanguage, targetLanguageOverride, requestsPerSecond, failureCooldown,
                backoffInitial, backoffMax, v, maxStringsPerBatch, maxAttempts, providerTimeout);
    }

    public TranslatorSettings withMaxStringsPerBatch(int v) {
        return new TranslatorSettings(sourceLanguage, targetLanguageOverride, requestsPerSecond, failureCooldown,
                backoffInitial, backoffMax, maxQueueSize, v, maxAttempts, providerTimeout);
    }

    public TranslatorSettings withMaxAttempts(int v) {
        return new TranslatorSettings(sourceLanguage, targetLanguageOverride, requestsPerSecond, failureCooldown,
                backoffInitial, backoffMax, maxQueueSize, maxStringsPerBatch, v, providerTimeout);
    }

    public TranslatorSettings withProviderTimeout(Duration v) {
        return new TranslatorSettings(sourceLanguage, targetLanguageOverride, requestsPerSecond, failureCooldown,
                backoffInitial, backoffMax, maxQueueSize, maxStringsPerBatch, maxAttempts, v);
    }

    private static Duration positiveOr(Duration d, Duration fallback) {
        return d == null || d.isZero() || d.isNegative() ? fallback : d;
    }
}
