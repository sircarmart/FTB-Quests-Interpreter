package com.curimz.ftbqinterpreter.core.service;

import com.curimz.ftbqinterpreter.core.cache.TranslationCache;
import com.curimz.ftbqinterpreter.core.locale.LocaleMapper;
import com.curimz.ftbqinterpreter.core.provider.TranslationException;
import com.curimz.ftbqinterpreter.core.provider.TranslationException.Kind;
import com.curimz.ftbqinterpreter.core.provider.TranslationProvider;
import com.curimz.ftbqinterpreter.core.text.ProtectedText;
import com.curimz.ftbqinterpreter.core.text.TextProtector;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

/**
 * The {@link Translator} used in game: cache lookup on the caller's thread, translation on one background worker.
 *
 * <ul>
 *   <li>{@link #translateOrQueue} never blocks on I/O and never throws. Misses are protected
 *       ({@link TextProtector}) and queued (deduplicated); the raw string is returned unchanged.</li>
 *   <li>The worker drains the queue newest-first (what the player is looking at now), packs strings into batches
 *       up to the provider's {@link TranslationProvider#maxCharsPerRequest()}, and sends them through a global
 *       token-bucket rate limiter.</li>
 *   <li>Providers are tried in order. RATE_LIMITED / UNAVAILABLE put that provider into exponential back-off and
 *       fall through to the next; UNSUPPORTED_LANGUAGE disables the provider for the current locale; BAD_RESPONSE
 *       batches are retried one string (then one segment) at a time. Strings no provider could translate are
 *       re-queued up to {@code maxAttempts} rounds, then left in English for {@code failureCooldown}.</li>
 *   <li>Successful translations are restored through {@link ProtectedText#restore}. When a restore fails and the
 *       text has a {@link ProtectedText#fallback()} (sentence-level segments with markers → per-run segments), the
 *       fallback form is translated right away by the same provider and then handled like any other entry;
 *       otherwise the original is kept (negative cache with cool-down). After each batch with at least one new
 *       translation the
 *       {@link #setOnTranslationsReady} listener runs on the worker thread.</li>
 * </ul>
 */
public final class TranslationService implements Translator {

    private static final System.Logger LOG = System.getLogger("ftbquests_interpreter");

    private final TextProtector protector;
    private final LocaleMapper localeMapper;
    private final Function<String, TranslationCache> cacheFactory;
    private final List<TranslationProvider> providers;
    private final TranslatorSettings settings;
    private final TimeSource time;
    private final TokenBucket rateLimiter;

    /** Raw strings with nothing to translate; locale-independent. */
    private final Set<String> identity = ConcurrentHashMap.newKeySet();
    private final Map<String, Backoff> backoffs = new ConcurrentHashMap<>();

    private final Object localeMonitor = new Object();
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition wake = lock.newCondition();
    // Guarded by lock. Sequence numbers order the queue: highest = newest.
    private final TreeMap<Long, Entry> queue = new TreeMap<>();
    private final Map<String, Long> queuedSeq = new HashMap<>();
    private final Set<String> inFlight = new HashSet<>();
    private long nextSeq = 1;
    private long oldestSeq = 0;

    private volatile LocaleState state;
    private volatile Runnable listener;
    private volatile boolean running = true;
    private final Thread worker;

    /** Production constructor: system clock, starts the background worker thread. */
    public TranslationService(TextProtector protector, LocaleMapper localeMapper,
            Function<String, TranslationCache> cacheFactory, List<TranslationProvider> providers,
            TranslatorSettings settings) {
        this(protector, localeMapper, cacheFactory, providers, settings, TimeSource.SYSTEM, true);
    }

    /**
     * @param startWorker false for tests that drive the worker synchronously via {@link #drain()} /
     *                    {@link #processNextBatch()}
     */
    TranslationService(TextProtector protector, LocaleMapper localeMapper,
            Function<String, TranslationCache> cacheFactory, List<TranslationProvider> providers,
            TranslatorSettings settings, TimeSource time, boolean startWorker) {
        this.protector = Objects.requireNonNull(protector, "protector");
        this.localeMapper = Objects.requireNonNull(localeMapper, "localeMapper");
        this.cacheFactory = Objects.requireNonNull(cacheFactory, "cacheFactory");
        this.providers = List.copyOf(providers);
        this.settings = settings == null ? TranslatorSettings.defaults() : settings;
        this.time = Objects.requireNonNull(time, "time");
        this.rateLimiter = new TokenBucket(this.settings.requestsPerSecond(), time);
        if (startWorker) {
            worker = new Thread(this::runWorker, "FTBQI-Translator");
            worker.setDaemon(true);
            worker.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
            worker.start();
        } else {
            worker = null;
        }
    }

    // ------------------------------------------------------------------------------------------------ Translator

    @Override
    public String translateOrQueue(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        try {
            LocaleState st = state;
            if (st == null || !st.isActive()) {
                return raw;
            }
            Optional<String> hit = st.cache.get(raw);
            if (hit != null && hit.isPresent()) {
                return hit.get();
            }
            if (identity.contains(raw)) {
                return raw;
            }
            Long until = st.failedUntil.get(raw);
            if (until != null) {
                if (time.millis() < until) {
                    return raw;
                }
                st.failedUntil.remove(raw, until);
            }
            if (!running || !st.hasUsableProvider()) {
                return raw;
            }
            if (touchIfPending(raw)) {
                return raw;
            }
            ProtectedText protectedText = protector.protect(raw);
            if (protectedText == null || !protectedText.isTranslatable() || protectedText.segments().isEmpty()) {
                identity.add(raw);
                return raw;
            }
            enqueue(st, new Entry(raw, protectedText));
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.DEBUG, "translateOrQueue failed; keeping original", e);
        }
        return raw;
    }

    @Override
    public void setLocale(String minecraftLocale) {
        synchronized (localeMonitor) {
            String loc = minecraftLocale == null || minecraftLocale.isBlank()
                    ? null : minecraftLocale.trim().toLowerCase(Locale.ROOT);
            LocaleState old = state;
            if (old == null ? loc == null : old.locale.equals(loc)) {
                return;
            }
            LocaleState next = loc == null ? null : createState(loc);
            lock.lock();
            try {
                state = next;
                queue.clear();
                queuedSeq.clear();
                wake.signalAll();
            } finally {
                lock.unlock();
            }
            if (old != null) {
                flushQuietly(old.cache);
            }
        }
    }

    @Override
    public void setOnTranslationsReady(Runnable listener) {
        this.listener = listener;
    }

    @Override
    public void shutdown() {
        running = false;
        lock.lock();
        try {
            queue.clear();
            queuedSeq.clear();
            wake.signalAll();
        } finally {
            lock.unlock();
        }
        if (worker != null && worker != Thread.currentThread()) {
            worker.interrupt();
            try {
                worker.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        LocaleState st = state;
        if (st != null) {
            flushQuietly(st.cache);
        }
    }

    // ------------------------------------------------------------------------------------------ extra accessors

    /** The active Minecraft locale, or null. */
    public String activeLocale() {
        LocaleState st = state;
        return st == null ? null : st.locale;
    }

    /** Whether the active locale will be translated (has a cache and at least one usable provider). */
    public boolean isTranslatingActiveLocale() {
        LocaleState st = state;
        return st != null && st.isActive() && st.hasUsableProvider();
    }

    /** Strings queued or being translated right now (for a "translating..." indicator). */
    public int pendingCount() {
        lock.lock();
        try {
            return queue.size() + inFlight.size();
        } finally {
            lock.unlock();
        }
    }

    /** Clears the active locale's cache (memory and disk) and its failure cool-downs. */
    public void clearActiveCache() {
        LocaleState st = state;
        if (st != null && st.cache != null) {
            st.failedUntil.clear();
            try {
                st.cache.clear();
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "Failed to clear translation cache", e);
            }
        }
    }

    /** Provider ids currently backing off, with the remaining milliseconds. */
    public Map<String, Long> providerBackoffs() {
        long now = time.millis();
        Map<String, Long> out = new LinkedHashMap<>();
        for (TranslationProvider p : providers) {
            Backoff b = backoffs.get(p.id());
            if (b != null && b.until() > now) {
                out.put(p.id(), b.until() - now);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------ queueing

    private boolean touchIfPending(String raw) {
        lock.lock();
        try {
            if (inFlight.contains(raw)) {
                return true;
            }
            Long seq = queuedSeq.get(raw);
            if (seq == null) {
                return false;
            }
            // Move to the newest position: the player is looking at it right now.
            Entry e = queue.remove(seq);
            long newSeq = nextSeq++;
            queue.put(newSeq, e);
            queuedSeq.put(raw, newSeq);
            return true;
        } finally {
            lock.unlock();
        }
    }

    private void enqueue(LocaleState st, Entry entry) {
        lock.lock();
        try {
            if (state != st || !running || inFlight.contains(entry.raw) || queuedSeq.containsKey(entry.raw)) {
                return;
            }
            long seq = nextSeq++;
            queue.put(seq, entry);
            queuedSeq.put(entry.raw, seq);
            while (queue.size() > settings.maxQueueSize()) {
                Map.Entry<Long, Entry> oldest = queue.pollFirstEntry();
                queuedSeq.remove(oldest.getValue().raw);
            }
            wake.signalAll();
        } finally {
            lock.unlock();
        }
    }

    /** Takes the newest entries, up to {@code maxChars} (at least one) and {@code maxStringsPerBatch}. */
    private List<Entry> takeBatch(int maxChars) {
        List<Entry> batch = new ArrayList<>();
        int chars = 0;
        while (!queue.isEmpty() && batch.size() < settings.maxStringsPerBatch()) {
            Entry newest = queue.lastEntry().getValue();
            if (!batch.isEmpty() && chars + newest.chars > maxChars) {
                break;
            }
            queue.pollLastEntry();
            queuedSeq.remove(newest.raw);
            inFlight.add(newest.raw);
            batch.add(newest);
            chars += newest.chars;
        }
        return batch;
    }

    // -------------------------------------------------------------------------------------------------- worker

    private void runWorker() {
        while (running) {
            try {
                if (!awaitWork()) {
                    break;
                }
                processNextBatch();
            } catch (InterruptedException e) {
                if (!running) {
                    break;
                }
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "Translation worker error", e);
            }
        }
    }

    /** Blocks until there is queued work and a provider out of back-off. False when shutting down. */
    private boolean awaitWork() throws InterruptedException {
        lock.lock();
        try {
            while (running) {
                LocaleState st = state;
                if (st == null || queue.isEmpty()) {
                    wake.await();
                    continue;
                }
                long wait = millisUntilProviderReady(st);
                if (wait == 0) {
                    return true;
                }
                if (wait < 0) {
                    // No provider can serve this locale any more: drop the work.
                    queue.clear();
                    queuedSeq.clear();
                    continue;
                }
                wake.await(wait, TimeUnit.MILLISECONDS);
            }
            return false;
        } finally {
            lock.unlock();
        }
    }

    /** Synchronously runs batches until nothing can be done right now. Test hook. */
    int drain() {
        int batches = 0;
        try {
            while (processNextBatch()) {
                batches++;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return batches;
    }

    /**
     * Translates one batch if there is queued work and a ready provider.
     *
     * @return true if a batch was processed
     */
    boolean processNextBatch() throws InterruptedException {
        LocaleState st;
        List<Entry> batch;
        lock.lock();
        try {
            st = state;
            if (st == null || queue.isEmpty() || !running) {
                return false;
            }
            TranslationProvider first = firstReadyProvider(st);
            if (first == null) {
                return false;
            }
            batch = takeBatch(first.maxCharsPerRequest());
        } finally {
            lock.unlock();
        }
        List<Entry> requeue = Collections.emptyList();
        int added = 0;
        try {
            BatchResult result = translateBatch(st, batch);
            requeue = result.requeue;
            added = result.added;
        } catch (RuntimeException e) {
            // A bug in a provider/cache/protector: leave these strings in English for the cool-down, never loop.
            LOG.log(System.Logger.Level.WARNING, "Translation batch failed unexpectedly", e);
            for (Entry entry : batch) {
                markFailed(st, entry.raw);
            }
        } finally {
            lock.lock();
            try {
                for (Entry e : batch) {
                    inFlight.remove(e.raw);
                }
                if (state == st && running) {
                    for (Entry e : requeue) {
                        if (!queuedSeq.containsKey(e.raw)) {
                            long seq = oldestSeq--;
                            queue.put(seq, e);
                            queuedSeq.put(e.raw, seq);
                        }
                    }
                }
            } finally {
                lock.unlock();
            }
        }
        if (added > 0) {
            if (state == st) {
                notifyListener();
            } else {
                // Locale switched mid-batch: the translations are valid for the old locale; persist them.
                flushQuietly(st.cache);
            }
        }
        return true;
    }

    private static final class BatchResult {
        int added;
        final List<Entry> requeue = new ArrayList<>();
    }

    private BatchResult translateBatch(LocaleState st, List<Entry> batch) throws InterruptedException {
        BatchResult result = new BatchResult();
        for (Entry e : batch) {
            e.tried = false;
            e.transientFailure = false;
        }
        List<Entry> pending = batch;
        for (TranslationProvider p : providers) {
            if (pending.isEmpty()) {
                break;
            }
            String lang = st.targetLangs.get(p.id());
            if (lang == null || st.unsupported.contains(p.id()) || !isReady(p)) {
                continue;
            }
            pending = runProvider(st, p, lang, pending, result);
        }
        for (Entry e : pending) {
            if (!e.tried) {
                result.requeue.add(e); // no provider was available; not an attempt
            } else if (e.transientFailure && ++e.attempts < settings.maxAttempts()) {
                result.requeue.add(e);
            } else {
                markFailed(st, e.raw);
            }
        }
        return result;
    }

    /** Sends {@code entries} through one provider; returns the entries it could not translate. */
    private List<Entry> runProvider(LocaleState st, TranslationProvider p, String lang, List<Entry> entries,
            BatchResult result) throws InterruptedException {
        List<Entry> unresolved = new ArrayList<>();
        for (List<Entry> chunk : pack(entries, p.maxCharsPerRequest())) {
            if (!isReady(p) || st.unsupported.contains(p.id())) {
                unresolved.addAll(chunk);
                continue;
            }
            unresolved.addAll(translateChunk(st, p, lang, chunk, result));
        }
        return unresolved;
    }

    private List<Entry> translateChunk(LocaleState st, TranslationProvider p, String lang, List<Entry> chunk,
            BatchResult result) throws InterruptedException {
        List<String> segments = new ArrayList<>();
        for (Entry e : chunk) {
            e.tried = true;
            segments.addAll(e.text.segments());
        }
        try {
            List<String> translated = call(p, segments, lang);
            List<Entry> fallbacks = new ArrayList<>();
            int i = 0;
            for (Entry e : chunk) {
                int n = e.text.segments().size();
                Entry fallback = apply(st, e, translated.subList(i, i + n), p.id(), result);
                if (fallback != null) {
                    fallbacks.add(fallback);
                }
                i += n;
            }
            // Restores that failed but have a safer form: translate those right away with the same provider (one
            // request for the whole chunk). What still fails continues down the chain like any other entry.
            return fallbacks.isEmpty() ? List.of() : runProvider(st, p, lang, fallbacks, result);
        } catch (TranslationException ex) {
            switch (ex.kind()) {
                case RATE_LIMITED, UNAVAILABLE -> {
                    onTransientFailure(p, ex);
                    chunk.forEach(e -> e.transientFailure = true);
                    return chunk;
                }
                case UNSUPPORTED_LANGUAGE -> {
                    LOG.log(System.Logger.Level.INFO, "{0} does not support {1} ({2}); skipping it for locale {3}",
                            p.id(), lang, ex.getMessage(), st.locale);
                    st.unsupported.add(p.id());
                    return chunk;
                }
                default -> {
                    LOG.log(System.Logger.Level.DEBUG, "{0}: bad response for {1} string(s): {2}",
                            p.id(), chunk.size(), ex.getMessage());
                    return retrySmaller(st, p, lang, chunk, result);
                }
            }
        }
    }

    /**
     * After BAD_RESPONSE: retry each string alone; a lone multi-segment string is retried per segment, a lone
     * single-segment string with a {@link ProtectedText#fallback() fallback} (e.g. a whole sentence too long for
     * this provider) is retried in its fallback form.
     */
    private List<Entry> retrySmaller(LocaleState st, TranslationProvider p, String lang, List<Entry> chunk,
            BatchResult result) throws InterruptedException {
        if (chunk.size() > 1) {
            List<Entry> unresolved = new ArrayList<>();
            for (Entry e : chunk) {
                if (!isReady(p) || st.unsupported.contains(p.id())) {
                    unresolved.add(e);
                    continue;
                }
                unresolved.addAll(translateChunk(st, p, lang, List.of(e), result));
            }
            return unresolved;
        }
        Entry e = chunk.get(0);
        List<String> segments = e.text.segments();
        if (segments.size() <= 1) {
            Entry fallback = fallbackEntry(e);
            return fallback == null || !isReady(p) ? chunk : translateChunk(st, p, lang, List.of(fallback), result);
        }
        List<String> translated = new ArrayList<>(segments.size());
        for (String segment : segments) {
            if (!isReady(p)) {
                return chunk;
            }
            try {
                translated.add(call(p, List.of(segment), lang).get(0));
            } catch (TranslationException ex) {
                if (ex.kind() == Kind.RATE_LIMITED || ex.kind() == Kind.UNAVAILABLE) {
                    onTransientFailure(p, ex);
                    e.transientFailure = true;
                } else if (ex.kind() == Kind.UNSUPPORTED_LANGUAGE) {
                    st.unsupported.add(p.id());
                }
                return chunk;
            }
        }
        Entry fallback = apply(st, e, translated, p.id(), result);
        return fallback == null ? List.of() : runProvider(st, p, lang, List.of(fallback), result);
    }

    /** Greedy in-order packing by summed segment length and string count. */
    private List<List<Entry>> pack(List<Entry> entries, int maxChars) {
        List<List<Entry>> chunks = new ArrayList<>();
        List<Entry> current = new ArrayList<>();
        int chars = 0;
        for (Entry e : entries) {
            if (!current.isEmpty()
                    && (chars + e.chars > maxChars || current.size() >= settings.maxStringsPerBatch())) {
                chunks.add(current);
                current = new ArrayList<>();
                chars = 0;
            }
            current.add(e);
            chars += e.chars;
        }
        if (!current.isEmpty()) {
            chunks.add(current);
        }
        return chunks;
    }

    /** One rate-limited provider call; returns exactly {@code segments.size()} non-null translations. */
    private List<String> call(TranslationProvider p, List<String> segments, String lang)
            throws TranslationException, InterruptedException {
        rateLimiter.acquire();
        CompletableFuture<List<String>> future;
        try {
            future = p.translate(List.copyOf(segments), settings.sourceLanguage(), lang);
        } catch (RuntimeException e) {
            throw new TranslationException(Kind.UNAVAILABLE, p.id() + " threw " + e, e);
        }
        if (future == null) {
            throw new TranslationException(Kind.UNAVAILABLE, p.id() + " returned no future");
        }
        List<String> out;
        try {
            out = future.get(settings.providerTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new TranslationException(Kind.UNAVAILABLE, p.id() + " timed out", e);
        } catch (ExecutionException | CancellationException | CompletionException e) {
            Throwable cause = e;
            while ((cause instanceof ExecutionException || cause instanceof CompletionException)
                    && cause.getCause() != null) {
                cause = cause.getCause();
            }
            if (cause instanceof TranslationException te) {
                throw te;
            }
            throw new TranslationException(Kind.UNAVAILABLE, p.id() + " failed: " + cause, cause);
        }
        if (out == null || out.size() != segments.size() || out.stream().anyMatch(Objects::isNull)) {
            throw new TranslationException(Kind.BAD_RESPONSE, p.id() + " returned "
                    + (out == null ? "null" : out.size() + " results") + " for " + segments.size() + " texts");
        }
        onSuccess(p);
        return out;
    }

    /**
     * Restores and caches one translation. A failed restore is negative-cached, unless the text has a
     * {@link ProtectedText#fallback()}: then nothing is recorded and the fallback entry is returned for the caller
     * to translate instead.
     *
     * @return the fallback entry to translate, or null
     */
    private Entry apply(LocaleState st, Entry e, List<String> translatedSegments, String providerId,
            BatchResult result) {
        Optional<String> restored;
        try {
            restored = e.text.restore(List.copyOf(translatedSegments));
        } catch (RuntimeException ex) {
            LOG.log(System.Logger.Level.DEBUG, "restore threw; keeping original", ex);
            restored = Optional.empty();
        }
        if (restored != null && restored.isPresent() && !restored.get().isEmpty()) {
            try {
                st.cache.put(e.raw, restored.get(), providerId);
                result.added++;
            } catch (RuntimeException ex) {
                LOG.log(System.Logger.Level.WARNING, "Failed to store translation", ex);
                markFailed(st, e.raw);
            }
        } else {
            Entry fallback = fallbackEntry(e);
            if (fallback != null) {
                LOG.log(System.Logger.Level.DEBUG, "Translation from {0} failed validation; retrying with {1} "
                        + "segment(s) instead of {2}", providerId, fallback.text.segments().size(),
                        e.text.segments().size());
                return fallback;
            }
            LOG.log(System.Logger.Level.DEBUG, "Translation from {0} failed validation; keeping original",
                    providerId);
            markFailed(st, e.raw);
        }
        return null;
    }

    /** The entry for {@code e}'s {@link ProtectedText#fallback()} form, or null if it has none. */
    private static Entry fallbackEntry(Entry e) {
        if (e.perRunFallback) {
            return null;
        }
        Optional<ProtectedText> fallback;
        try {
            fallback = e.text.fallback();
        } catch (RuntimeException ex) {
            LOG.log(System.Logger.Level.DEBUG, "fallback() threw", ex);
            return null;
        }
        if (fallback == null || fallback.isEmpty() || fallback.get() == e.text || !fallback.get().isTranslatable()
                || fallback.get().segments().isEmpty()) {
            return null;
        }
        Entry f = new Entry(e.raw, fallback.get());
        f.perRunFallback = true;
        f.attempts = e.attempts;
        f.tried = true;
        f.transientFailure = e.transientFailure;
        return f;
    }

    private void markFailed(LocaleState st, String raw) {
        st.failedUntil.put(raw, time.millis() + settings.failureCooldown().toMillis());
    }

    private void notifyListener() {
        Runnable l = listener;
        if (l != null) {
            try {
                l.run();
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "onTranslationsReady listener failed", e);
            }
        }
    }

    // -------------------------------------------------------------------------------------- provider health

    private boolean isReady(TranslationProvider p) {
        Backoff b = backoffs.get(p.id());
        return b == null || b.until() <= time.millis();
    }

    private TranslationProvider firstReadyProvider(LocaleState st) {
        for (TranslationProvider p : providers) {
            if (st.targetLangs.containsKey(p.id()) && !st.unsupported.contains(p.id()) && isReady(p)) {
                return p;
            }
        }
        return null;
    }

    /** 0 if some usable provider is ready, the wait in ms until one is, or -1 if none is usable. */
    private long millisUntilProviderReady(LocaleState st) {
        long now = time.millis();
        long best = -1;
        for (TranslationProvider p : providers) {
            if (!st.targetLangs.containsKey(p.id()) || st.unsupported.contains(p.id())) {
                continue;
            }
            Backoff b = backoffs.get(p.id());
            long wait = b == null ? 0 : Math.max(0, b.until() - now);
            if (wait == 0) {
                return 0;
            }
            best = best < 0 ? wait : Math.min(best, wait);
        }
        return best;
    }

    private void onTransientFailure(TranslationProvider p, TranslationException ex) {
        long now = time.millis();
        Backoff next = backoffs.compute(p.id(), (id, prev) -> {
            long delay = prev == null || prev.delay() <= 0
                    ? settings.backoffInitial().toMillis()
                    : Math.min(prev.delay() * 2, settings.backoffMax().toMillis());
            return new Backoff(now + delay, delay);
        });
        System.Logger.Level level = next.delay() == settings.backoffInitial().toMillis()
                ? System.Logger.Level.INFO : System.Logger.Level.DEBUG;
        LOG.log(level, "{0} {1} ({2}); backing off {3} ms", p.id(), ex.kind(), ex.getMessage(), next.delay());
    }

    private void onSuccess(TranslationProvider p) {
        backoffs.remove(p.id());
    }

    // ------------------------------------------------------------------------------------------------- state

    private LocaleState createState(String locale) {
        Map<String, String> langs = new LinkedHashMap<>();
        for (TranslationProvider p : providers) {
            try {
                String lang = settings.targetLanguageOverride();
                if (lang == null) {
                    Optional<String> mapped = localeMapper.toProviderLanguage(locale, p.id());
                    lang = mapped == null ? null : mapped.orElse(null);
                }
                if (lang != null && !lang.isBlank() && p.supports(lang)) {
                    langs.put(p.id(), lang);
                }
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "Locale mapping failed for " + p.id(), e);
            }
        }
        TranslationCache cache = null;
        if (!langs.isEmpty()) {
            try {
                cache = cacheFactory.apply(locale);
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "Could not open translation cache for " + locale, e);
            }
        }
        return new LocaleState(locale, cache, langs);
    }

    private static void flushQuietly(TranslationCache cache) {
        if (cache == null) {
            return;
        }
        try {
            cache.flush();
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Failed to flush translation cache", e);
        }
    }

    private record Backoff(long until, long delay) {
    }

    private static final class LocaleState {
        final String locale;
        final TranslationCache cache;
        /** provider id → target language, for providers that can serve this locale. */
        final Map<String, String> targetLangs;
        final Set<String> unsupported = ConcurrentHashMap.newKeySet();
        /** raw → time (TimeSource millis) until which it is not retried. */
        final Map<String, Long> failedUntil = new ConcurrentHashMap<>();

        LocaleState(String locale, TranslationCache cache, Map<String, String> targetLangs) {
            this.locale = locale;
            this.cache = cache;
            this.targetLangs = Collections.unmodifiableMap(targetLangs);
        }

        boolean isActive() {
            return cache != null && !targetLangs.isEmpty();
        }

        boolean hasUsableProvider() {
            for (String id : targetLangs.keySet()) {
                if (!unsupported.contains(id)) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final class Entry {
        final String raw;
        final ProtectedText text;
        final int chars;
        boolean perRunFallback;
        int attempts;
        // Per-round flags, only touched by the worker thread.
        boolean tried;
        boolean transientFailure;

        Entry(String raw, ProtectedText text) {
            this.raw = raw;
            this.text = text;
            int c = 0;
            for (String s : text.segments()) {
                c += s.length() + 1;
            }
            this.chars = c;
        }
    }
}
