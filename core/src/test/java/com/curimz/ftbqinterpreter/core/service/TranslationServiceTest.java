package com.curimz.ftbqinterpreter.core.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.curimz.ftbqinterpreter.core.provider.TranslationException.Kind;
import com.curimz.ftbqinterpreter.core.provider.TranslationProvider;
import com.curimz.ftbqinterpreter.core.service.ServiceFakes.Caches;
import com.curimz.ftbqinterpreter.core.service.ServiceFakes.FakeProtector;
import com.curimz.ftbqinterpreter.core.service.ServiceFakes.ManualTime;
import com.curimz.ftbqinterpreter.core.service.ServiceFakes.ScriptedProvider;
import com.curimz.ftbqinterpreter.core.service.ServiceFakes.SentenceProtector;
import com.curimz.ftbqinterpreter.core.service.ServiceFakes.SimpleMapper;
import com.curimz.ftbqinterpreter.core.text.TextProtector;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class TranslationServiceTest {

    private final ManualTime time = new ManualTime();
    private final FakeProtector protector = new FakeProtector();
    private final Caches caches = new Caches();
    private TranslationService service;

    private static TranslatorSettings fast() {
        return TranslatorSettings.defaults().withRequestsPerSecond(1000);
    }

    private TranslationService manual(TranslatorSettings settings, TranslationProvider... providers) {
        return manual(protector, settings, providers);
    }

    private TranslationService manual(TextProtector p, TranslatorSettings settings, TranslationProvider... providers) {
        service = new TranslationService(p, new SimpleMapper(), caches, List.of(providers), settings, time, false);
        return service;
    }

    @AfterEach
    void tearDown() {
        if (service != null) {
            service.shutdown();
        }
    }

    @Test
    void missReturnsRawImmediatelyThenTranslation() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100);
        TranslationService s = manual(fast(), google);
        s.setLocale("es_mx");

        assertEquals("Hello", s.translateOrQueue("Hello"));
        assertEquals(1, s.pendingCount());
        assertTrue(google.calls.isEmpty(), "nothing is translated on the caller thread");

        assertEquals(1, s.drain());
        assertEquals("[es]Hello", s.translateOrQueue("Hello"));
        assertEquals("google_free", caches.get("es_mx").providers.get("Hello"));
        assertEquals("auto", google.calls.get(0).source());
        assertEquals(0, s.pendingCount());
    }

    @Test
    void noLocaleOrUntranslatedLocaleReturnsRawWithoutOpeningCache() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100);
        TranslationService s = manual(fast(), google);
        assertEquals("Hello", s.translateOrQueue("Hello"));
        s.setLocale("en_us");
        assertEquals("Hello", s.translateOrQueue("Hello"));
        assertFalse(s.isTranslatingActiveLocale());
        assertEquals(0, s.pendingCount());
        assertNull(caches.get("en_us"));
        assertEquals(0, s.drain());
        assertTrue(google.calls.isEmpty());
    }

    @Test
    void targetLanguageOverrideAppliesEvenToEnglishLocale() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100);
        TranslationService s = manual(fast().withTargetLanguageOverride("fr").withSourceLanguage("en"), google);
        s.setLocale("en_us");
        s.translateOrQueue("Hello");
        s.drain();
        assertEquals("[fr]Hello", s.translateOrQueue("Hello"));
        assertEquals("en", google.calls.get(0).source());
    }

    @Test
    void nonTranslatableStringsAreRememberedAsIdentity() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100);
        TranslationService s = manual(fast(), google);
        s.setLocale("es_mx");
        for (int i = 0; i < 3; i++) {
            assertEquals("{@pagebreak}", s.translateOrQueue("{@pagebreak}"));
        }
        assertEquals(1, protector.calls.get());
        assertEquals(0, s.pendingCount());
    }

    @Test
    void duplicatesAreQueuedOnce() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100);
        TranslationService s = manual(fast(), google);
        s.setLocale("es_mx");
        s.translateOrQueue("Hello");
        s.translateOrQueue("Hello");
        s.translateOrQueue("Hello");
        assertEquals(1, s.pendingCount());
        s.drain();
        assertEquals(List.of(List.of("Hello")), google.callTexts());
    }

    @Test
    void drainsNewestFirstAndRequestMovesToFront() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100);
        TranslationService s = manual(fast().withMaxStringsPerBatch(1), google);
        s.setLocale("es_mx");
        s.translateOrQueue("A");
        s.translateOrQueue("B");
        s.translateOrQueue("C");
        s.translateOrQueue("A"); // displayed again: now the newest
        assertEquals(3, s.drain());
        assertEquals(List.of(List.of("A"), List.of("C"), List.of("B")), google.callTexts());
    }

    @Test
    void packsBatchesUpToProviderCharLimit() {
        ScriptedProvider google = new ScriptedProvider("google_free", 10); // each 4-char string counts 5
        TranslationService s = manual(fast(), google);
        s.setLocale("es_mx");
        s.translateOrQueue("aaaa");
        s.translateOrQueue("bbbb");
        s.translateOrQueue("cccc");
        assertEquals(2, s.drain());
        assertEquals(List.of(List.of("cccc", "bbbb"), List.of("aaaa")), google.callTexts());
    }

    @Test
    void queueOverflowDropsOldest() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100);
        TranslationService s = manual(fast().withMaxQueueSize(2), google);
        s.setLocale("es_mx");
        s.translateOrQueue("A");
        s.translateOrQueue("B");
        s.translateOrQueue("C");
        assertEquals(2, s.pendingCount());
        s.drain();
        assertEquals(List.of(List.of("C", "B")), google.callTexts());
    }

    @Test
    void fallsBackToNextProviderAndBacksOffTheFailingOne() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100).failNext(Kind.RATE_LIMITED);
        ScriptedProvider mymemory = new ScriptedProvider("mymemory", 100);
        TranslationService s = manual(fast(), google, mymemory);
        s.setLocale("es_mx");

        s.translateOrQueue("A");
        s.drain();
        assertEquals("[es]A", s.translateOrQueue("A"));
        assertEquals("mymemory", caches.get("es_mx").providers.get("A"));
        assertEquals(Map.of("google_free", 2000L), s.providerBackoffs());

        s.translateOrQueue("B");
        s.drain();
        assertEquals(1, google.calls.size(), "google is skipped while backing off");
        assertEquals(2, mymemory.calls.size());

        time.advance(2000);
        s.translateOrQueue("C");
        s.drain();
        assertEquals(2, google.calls.size());
        assertEquals("google_free", caches.get("es_mx").providers.get("C"));
        assertTrue(s.providerBackoffs().isEmpty(), "success resets back-off");
    }

    @Test
    void fallbackRepacksForSmallerProviderLimit() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100).failNext(Kind.UNAVAILABLE);
        ScriptedProvider mymemory = new ScriptedProvider("mymemory", 10);
        TranslationService s = manual(fast(), google, mymemory);
        s.setLocale("es_mx");
        s.translateOrQueue("aaaa");
        s.translateOrQueue("bbbb");
        s.translateOrQueue("cccc");
        s.drain();
        assertEquals(List.of(List.of("cccc", "bbbb", "aaaa")), google.callTexts());
        assertEquals(List.of(List.of("cccc", "bbbb"), List.of("aaaa")), mymemory.callTexts());
        assertEquals("[es]aaaa", s.translateOrQueue("aaaa"));
    }

    @Test
    void exponentialBackoffThenFailureCooldown() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100).failAlways(Kind.UNAVAILABLE);
        TranslationService s = manual(fast().withBackoff(Duration.ofSeconds(2), Duration.ofSeconds(5))
                .withMaxAttempts(3).withFailureCooldown(Duration.ofMinutes(10)), google);
        s.setLocale("es_mx");
        s.translateOrQueue("Hello");

        assertEquals(1, s.drain());
        assertEquals(Map.of("google_free", 2000L), s.providerBackoffs());
        assertEquals(1, s.pendingCount(), "transient failure is re-queued");
        assertEquals(0, s.drain(), "nothing to do while the only provider backs off");

        time.advance(2000);
        assertEquals(1, s.drain());
        assertEquals(Map.of("google_free", 4000L), s.providerBackoffs());

        time.advance(4000);
        assertEquals(1, s.drain());
        assertEquals(Map.of("google_free", 5000L), s.providerBackoffs(), "capped at backoffMax");
        assertEquals(0, s.pendingCount(), "gave up after maxAttempts");
        assertEquals(3, google.calls.size());

        assertEquals("Hello", s.translateOrQueue("Hello"));
        assertEquals(0, s.pendingCount(), "in failure cool-down");

        time.advance(Duration.ofMinutes(10).toMillis());
        assertEquals("Hello", s.translateOrQueue("Hello"));
        assertEquals(1, s.pendingCount(), "retried after the cool-down");
    }

    @Test
    void badResponseBatchIsRetriedOneStringAtATime() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100)
                .then(texts -> CompletableFuture.completedFuture(List.of("merged")));
        TranslationService s = manual(fast(), google);
        s.setLocale("es_mx");
        s.translateOrQueue("A");
        s.translateOrQueue("B");
        s.translateOrQueue("C");
        s.drain();
        assertEquals(List.of(List.of("C", "B", "A"), List.of("C"), List.of("B"), List.of("A")),
                google.callTexts());
        assertEquals("[es]A", s.translateOrQueue("A"));
        assertEquals("[es]B", s.translateOrQueue("B"));
        assertEquals("[es]C", s.translateOrQueue("C"));
    }

    @Test
    void badResponseOnMultiSegmentStringIsRetriedPerSegment() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100)
                .failNext(Kind.BAD_RESPONSE);
        TranslationService s = manual(fast(), google);
        s.setLocale("es_mx");
        s.translateOrQueue("One|Two");
        s.drain();
        assertEquals(List.of(List.of("One", "Two"), List.of("One"), List.of("Two")), google.callTexts());
        assertEquals("[es]One|[es]Two", s.translateOrQueue("One|Two"));
    }

    @Test
    void badResponseEverywhereGoesToNegativeCache() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100).failAlways(Kind.BAD_RESPONSE);
        ScriptedProvider mymemory = new ScriptedProvider("mymemory", 100).failAlways(Kind.BAD_RESPONSE);
        TranslationService s = manual(fast(), google, mymemory);
        s.setLocale("es_mx");
        s.translateOrQueue("Hello");
        s.drain();
        assertEquals(1, google.calls.size());
        assertEquals(1, mymemory.calls.size());
        assertEquals(0, s.pendingCount());
        assertEquals("Hello", s.translateOrQueue("Hello"));
        assertEquals(0, s.pendingCount());
        assertTrue(s.providerBackoffs().isEmpty(), "bad responses do not back off");
    }

    @Test
    void failedRestoreKeepsOriginalAndIsNegativeCached() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100)
                .then(texts -> CompletableFuture.completedFuture(List.of("BROKEN")));
        TranslationService s = manual(fast().withFailureCooldown(Duration.ofMinutes(1)), google);
        s.setLocale("es_mx");
        AtomicInteger notified = new AtomicInteger();
        s.setOnTranslationsReady(notified::incrementAndGet);

        s.translateOrQueue("Hello");
        s.drain();
        assertTrue(caches.get("es_mx").values.isEmpty());
        assertEquals(0, notified.get());
        assertEquals("Hello", s.translateOrQueue("Hello"));
        assertEquals(0, s.pendingCount());

        time.advance(Duration.ofMinutes(1).toMillis());
        s.translateOrQueue("Hello");
        s.drain();
        assertEquals("[es]Hello", s.translateOrQueue("Hello"));
        assertEquals(1, notified.get());
    }

    @Test
    void unsupportedLanguageSkipsProviderForThatLocale() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100).failNext(Kind.UNSUPPORTED_LANGUAGE);
        ScriptedProvider mymemory = new ScriptedProvider("mymemory", 100);
        TranslationService s = manual(fast(), google, mymemory);
        s.setLocale("xx_yy");
        s.translateOrQueue("A");
        s.drain();
        s.translateOrQueue("B");
        s.drain();
        assertEquals(1, google.calls.size());
        assertEquals(2, mymemory.calls.size());
        assertEquals("[xx]B", s.translateOrQueue("B"));

        s.setLocale("de_de");
        s.translateOrQueue("C");
        s.drain();
        assertEquals(2, google.calls.size(), "unsupported is per locale");
    }

    @Test
    void providerTimeoutFallsThrough() {
        ScriptedProvider slow = new ScriptedProvider("google_free", 100)
                .then(texts -> new CompletableFuture<>());
        ScriptedProvider mymemory = new ScriptedProvider("mymemory", 100);
        TranslationService s = manual(fast().withProviderTimeout(Duration.ofMillis(50)), slow, mymemory);
        s.setLocale("es_mx");
        s.translateOrQueue("A");
        s.drain();
        assertEquals("[es]A", s.translateOrQueue("A"));
        assertTrue(s.providerBackoffs().containsKey("google_free"));
    }

    @Test
    void providerThrowingOrReturningWrongCountIsHandled() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100).then(texts -> {
            throw new IllegalStateException("boom");
        });
        ScriptedProvider mymemory = new ScriptedProvider("mymemory", 100);
        TranslationService s = manual(fast(), google, mymemory);
        s.setLocale("es_mx");
        s.translateOrQueue("A");
        s.drain();
        assertEquals("[es]A", s.translateOrQueue("A"));
    }

    @Test
    void listenerInvokedOncePerBatchWithNewTranslations() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100);
        TranslationService s = manual(fast(), google);
        AtomicInteger notified = new AtomicInteger();
        s.setOnTranslationsReady(notified::incrementAndGet);
        s.setLocale("es_mx");
        s.translateOrQueue("A");
        s.translateOrQueue("B");
        s.drain();
        assertEquals(1, notified.get());

        google.failAlways(Kind.BAD_RESPONSE);
        s.translateOrQueue("C");
        s.drain();
        assertEquals(1, notified.get(), "no new translations, no notification");
    }

    @Test
    void listenerExceptionDoesNotKillWorker() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100);
        TranslationService s = manual(fast(), google);
        s.setOnTranslationsReady(() -> {
            throw new IllegalStateException("listener bug");
        });
        s.setLocale("es_mx");
        s.translateOrQueue("A");
        s.drain();
        assertEquals("[es]A", s.translateOrQueue("A"));
    }

    @Test
    void setLocaleSwitchesCacheAndDropsOldQueue() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100);
        TranslationService s = manual(fast(), google);
        s.setLocale("es_mx");
        s.translateOrQueue("A");
        s.translateOrQueue("B");
        assertEquals(2, s.pendingCount());

        s.setLocale("DE_de");
        assertEquals("de_de", s.activeLocale());
        assertEquals(0, s.pendingCount());
        assertEquals(1, caches.get("es_mx").flushes.get());
        assertEquals(0, s.drain());

        s.translateOrQueue("C");
        s.drain();
        assertEquals("[de]C", s.translateOrQueue("C"));
        assertTrue(caches.get("es_mx").values.isEmpty());
        assertEquals(List.of(List.of("C")), google.callTexts());

        s.setLocale("de_de"); // same locale: no-op
        assertEquals(0, caches.get("de_de").flushes.get());
    }

    @Test
    void shutdownFlushesAndStopsQueueing() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100);
        TranslationService s = manual(fast(), google);
        s.setLocale("es_mx");
        s.translateOrQueue("A");
        s.drain();
        s.shutdown();
        assertTrue(caches.get("es_mx").flushes.get() >= 1);
        assertEquals("[es]A", s.translateOrQueue("A"), "cache hits still served");
        assertEquals("B", s.translateOrQueue("B"));
        assertEquals(0, s.pendingCount());
    }

    @Test
    void clearActiveCache() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100);
        TranslationService s = manual(fast(), google);
        s.setLocale("es_mx");
        s.translateOrQueue("A");
        s.drain();
        s.clearActiveCache();
        assertEquals(1, caches.get("es_mx").clears.get());
        assertEquals("A", s.translateOrQueue("A"));
        assertEquals(1, s.pendingCount());
    }

    @Test
    void protectorExceptionNeverEscapes() {
        TextProtector throwing = raw -> {
            throw new IllegalArgumentException("parser bug");
        };
        TranslationService s = manual(throwing, fast(), new ScriptedProvider("google_free", 100));
        s.setLocale("es_mx");
        assertEquals("Hello", s.translateOrQueue("Hello"));
        assertNull(s.translateOrQueue(null));
        assertEquals("", s.translateOrQueue(""));
    }

    @Test
    void respectsGlobalRateLimit() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100);
        TranslationService s = manual(TranslatorSettings.defaults().withRequestsPerSecond(2)
                .withMaxStringsPerBatch(1), google);
        s.setLocale("es_mx");
        for (String t : List.of("A", "B", "C", "D")) {
            s.translateOrQueue(t);
        }
        assertEquals(4, s.drain());
        // Burst of 2, then one request every 500 ms.
        assertEquals(1000, time.slept);
    }

    @Test
    void backgroundWorkerTranslatesAndNotifies() throws Exception {
        ScriptedProvider google = new ScriptedProvider("google_free", 100);
        CountDownLatch ready = new CountDownLatch(1);
        TranslationService s = new TranslationService(protector, new SimpleMapper(), caches, List.of(google), fast());
        service = s;
        s.setOnTranslationsReady(ready::countDown);
        s.setLocale("es_mx");

        assertEquals("Hello", s.translateOrQueue("Hello"));
        assertTrue(ready.await(5, TimeUnit.SECONDS), "listener called from the worker");
        assertEquals("[es]Hello", s.translateOrQueue("Hello"));

        s.shutdown();
        assertTrue(caches.get("es_mx").flushes.get() >= 1);
    }

    @Test
    void backgroundWorkerWaitsOutBackoff() throws Exception {
        ScriptedProvider google = new ScriptedProvider("google_free", 100).failNext(Kind.RATE_LIMITED);
        CountDownLatch ready = new CountDownLatch(1);
        TranslationService s = new TranslationService(protector, new SimpleMapper(), caches, List.of(google),
                fast().withBackoff(Duration.ofMillis(100), Duration.ofSeconds(1)));
        service = s;
        s.setOnTranslationsReady(ready::countDown);
        s.setLocale("es_mx");
        s.translateOrQueue("Hello");
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        assertEquals("[es]Hello", s.translateOrQueue("Hello"));
        assertEquals(2, google.calls.size());
    }

    // --------------------------------------------------------------------- ProtectedText.fallback() (WP1b)

    private static CompletableFuture<List<String>> damageSentences(List<String> texts) {
        return CompletableFuture.completedFuture(texts.stream()
                .map(t -> t.contains(" ") ? "DAMAGED " + t : "[es]" + t).toList());
    }

    @Test
    void sentenceFormIsTranslatedWhole() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100);
        TranslationService s = manual(new SentenceProtector(), fast(), google);
        s.setLocale("es_mx");
        s.translateOrQueue("One|Two");
        assertEquals(1, s.drain());
        assertEquals(List.of(List.of("One Two")), google.callTexts());
        assertEquals("[es]One Two", s.translateOrQueue("One|Two"));
    }

    @Test
    void failedSentenceRestoreIsRetriedPerSegmentWithTheSameProvider() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100)
                .then(texts -> CompletableFuture.completedFuture(List.of("DAMAGED")));
        ScriptedProvider mymemory = new ScriptedProvider("mymemory", 100);
        TranslationService s = manual(new SentenceProtector(), fast(), google, mymemory);
        s.setLocale("es_mx");
        AtomicInteger notified = new AtomicInteger();
        s.setOnTranslationsReady(notified::incrementAndGet);

        s.translateOrQueue("One|Two");
        assertEquals(1, s.drain(), "fallback is translated in the same round");
        assertEquals(List.of(List.of("One Two"), List.of("One", "Two")), google.callTexts());
        assertTrue(mymemory.calls.isEmpty());
        assertEquals("[es]One|[es]Two", s.translateOrQueue("One|Two"));
        assertEquals("google_free", caches.get("es_mx").providers.get("One|Two"));
        assertEquals(1, notified.get());
        assertEquals(0, s.pendingCount());
    }

    @Test
    void fallbacksOfOneBatchShareOneRequest() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100)
                .then(TranslationServiceTest::damageSentences);
        TranslationService s = manual(new SentenceProtector(), fast(), google);
        s.setLocale("es_mx");
        s.translateOrQueue("A|B");
        s.translateOrQueue("C|D");
        s.translateOrQueue("E");
        s.drain();
        assertEquals(List.of(List.of("E", "C D", "A B"), List.of("C", "D", "A", "B")), google.callTexts());
        assertEquals("[es]A|[es]B", s.translateOrQueue("A|B"));
        assertEquals("[es]C|[es]D", s.translateOrQueue("C|D"));
        assertEquals("[es]E", s.translateOrQueue("E"));
    }

    @Test
    void failingFallbackIsNegativeCachedWithoutFurtherCalls() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100)
                .then(texts -> CompletableFuture.completedFuture(List.of("DAMAGED")))
                .then(texts -> CompletableFuture.completedFuture(List.of("BROKEN", "x")));
        ScriptedProvider mymemory = new ScriptedProvider("mymemory", 100);
        TranslationService s = manual(new SentenceProtector(), fast().withFailureCooldown(Duration.ofMinutes(1)),
                google, mymemory);
        s.setLocale("es_mx");
        s.translateOrQueue("One|Two");
        s.drain();
        assertEquals(2, google.calls.size());
        assertTrue(mymemory.calls.isEmpty(), "a validation failure is not passed down the chain");
        assertTrue(caches.get("es_mx").values.isEmpty());
        assertEquals("One|Two", s.translateOrQueue("One|Two"));
        assertEquals(0, s.pendingCount(), "in failure cool-down");

        time.advance(Duration.ofMinutes(1).toMillis());
        s.translateOrQueue("One|Two");
        s.drain();
        assertEquals(List.of("One Two"), google.callTexts().get(2), "the sentence form is tried again first");
        assertEquals("[es]One Two", s.translateOrQueue("One|Two"));
    }

    @Test
    void rateLimitedFallbackContinuesDownTheChainInPerSegmentForm() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100)
                .then(texts -> CompletableFuture.completedFuture(List.of("DAMAGED")))
                .failNext(Kind.RATE_LIMITED);
        ScriptedProvider mymemory = new ScriptedProvider("mymemory", 100);
        TranslationService s = manual(new SentenceProtector(), fast(), google, mymemory);
        s.setLocale("es_mx");
        s.translateOrQueue("One|Two");
        s.drain();
        assertEquals(List.of(List.of("One Two"), List.of("One", "Two")), google.callTexts());
        assertEquals(List.of(List.of("One", "Two")), mymemory.callTexts());
        assertEquals("[es]One|[es]Two", s.translateOrQueue("One|Two"));
        assertEquals("mymemory", caches.get("es_mx").providers.get("One|Two"));
    }

    @Test
    void rateLimitedFallbackIsRequeuedInPerSegmentForm() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100)
                .then(texts -> CompletableFuture.completedFuture(List.of("DAMAGED")))
                .failNext(Kind.RATE_LIMITED);
        TranslationService s = manual(new SentenceProtector(), fast(), google);
        s.setLocale("es_mx");
        s.translateOrQueue("One|Two");
        s.drain();
        assertEquals(1, s.pendingCount(), "re-queued after the transient failure");
        time.advance(Duration.ofMinutes(1).toMillis());
        s.drain();
        assertEquals(List.of(List.of("One Two"), List.of("One", "Two"), List.of("One", "Two")),
                google.callTexts());
        assertEquals("[es]One|[es]Two", s.translateOrQueue("One|Two"));
    }

    @Test
    void badResponseForALoneSentenceRetriesItsFallback() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100).failNext(Kind.BAD_RESPONSE);
        TranslationService s = manual(new SentenceProtector(), fast(), google);
        s.setLocale("es_mx");
        s.translateOrQueue("One|Two");
        s.drain();
        assertEquals(List.of(List.of("One Two"), List.of("One", "Two")), google.callTexts());
        assertEquals("[es]One|[es]Two", s.translateOrQueue("One|Two"));
    }

    @Test
    void throwingFallbackCountsAsNone() {
        ScriptedProvider google = new ScriptedProvider("google_free", 100)
                .then(texts -> CompletableFuture.completedFuture(List.of("DAMAGED")));
        TranslationService s = manual(new SentenceProtector(), fast(), google);
        s.setLocale("es_mx");
        s.translateOrQueue("THROW|x");
        s.drain();
        assertEquals(1, google.calls.size());
        assertEquals("THROW|x", s.translateOrQueue("THROW|x"));
        assertEquals(0, s.pendingCount(), "negative-cached like any failed restore");
    }
}
