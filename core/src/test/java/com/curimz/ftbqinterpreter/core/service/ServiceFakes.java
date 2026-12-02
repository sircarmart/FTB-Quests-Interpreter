package com.curimz.ftbqinterpreter.core.service;

import com.curimz.ftbqinterpreter.core.cache.TranslationCache;
import com.curimz.ftbqinterpreter.core.locale.LocaleMapper;
import com.curimz.ftbqinterpreter.core.provider.TranslationException;
import com.curimz.ftbqinterpreter.core.provider.TranslationException.Kind;
import com.curimz.ftbqinterpreter.core.provider.TranslationProvider;
import com.curimz.ftbqinterpreter.core.text.ProtectedText;
import com.curimz.ftbqinterpreter.core.text.TextProtector;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/** Test doubles for {@link TranslationService}; the real WP1 implementations are not used here. */
final class ServiceFakes {

    private ServiceFakes() {
    }

    /**
     * Blank strings and strings starting with "{" are not translatable. Otherwise the string is split on '|' into
     * segments and restored by joining with '|'. Restore fails if any translation contains "BROKEN".
     */
    static final class FakeProtector implements TextProtector {
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public ProtectedText protect(String raw) {
            calls.incrementAndGet();
            boolean translatable = !raw.isBlank() && !raw.startsWith("{");
            List<String> segments = translatable ? List.of(raw.split("\\|", -1)) : List.of();
            return new ProtectedText() {
                @Override
                public String original() {
                    return raw;
                }

                @Override
                public boolean isTranslatable() {
                    return translatable;
                }

                @Override
                public List<String> segments() {
                    return segments;
                }

                @Override
                public Optional<String> restore(List<String> translated) {
                    if (translated.size() != segments.size() || translated.stream().anyMatch(s -> s.contains("BROKEN"))) {
                        return Optional.empty();
                    }
                    return Optional.of(String.join("|", translated));
                }
            };
        }
    }

    /**
     * Like {@link FakeProtector}, but a string with '|' first comes in a "sentence" form: one segment (the string with
     * '|' replaced by ' ') whose restore fails if the translation contains "DAMAGED" or "BROKEN"; its fallback is the
     * {@link FakeProtector} per-segment form. A string containing "THROW" has a fallback() that throws.
     */
    static final class SentenceProtector implements TextProtector {
        final FakeProtector perRun = new FakeProtector();

        @Override
        public ProtectedText protect(String raw) {
            ProtectedText runs = perRun.protect(raw);
            if (!raw.contains("|") || !runs.isTranslatable()) {
                return runs;
            }
            String sentence = raw.replace('|', ' ');
            return new ProtectedText() {
                @Override
                public String original() {
                    return raw;
                }

                @Override
                public boolean isTranslatable() {
                    return true;
                }

                @Override
                public List<String> segments() {
                    return List.of(sentence);
                }

                @Override
                public Optional<String> restore(List<String> translated) {
                    if (translated.size() != 1 || translated.get(0).contains("DAMAGED")
                            || translated.get(0).contains("BROKEN")) {
                        return Optional.empty();
                    }
                    return Optional.of(translated.get(0));
                }

                @Override
                public Optional<ProtectedText> fallback() {
                    if (raw.contains("THROW")) {
                        throw new IllegalStateException("scripted");
                    }
                    return Optional.of(runs);
                }
            };
        }
    }

    static final class MemoryCache implements TranslationCache {
        final String locale;
        final Map<String, String> values = new ConcurrentHashMap<>();
        final Map<String, String> providers = new ConcurrentHashMap<>();
        final AtomicInteger flushes = new AtomicInteger();
        final AtomicInteger clears = new AtomicInteger();

        MemoryCache(String locale) {
            this.locale = locale;
        }

        @Override
        public String locale() {
            return locale;
        }

        @Override
        public Optional<String> get(String original) {
            return Optional.ofNullable(values.get(original));
        }

        @Override
        public void put(String original, String translated, String providerId) {
            values.put(original, translated);
            providers.put(original, providerId);
        }

        @Override
        public void flush() {
            flushes.incrementAndGet();
        }

        @Override
        public void clear() {
            clears.incrementAndGet();
            values.clear();
        }
    }

    /** Opens (and remembers) one {@link MemoryCache} per locale. */
    static final class Caches implements Function<String, TranslationCache> {
        final Map<String, MemoryCache> opened = new ConcurrentHashMap<>();

        @Override
        public TranslationCache apply(String locale) {
            return opened.computeIfAbsent(locale, MemoryCache::new);
        }

        MemoryCache get(String locale) {
            return opened.get(locale);
        }
    }

    /** {@code xx_yy → xx} for every provider, except {@code en_*} which is not translated. */
    static final class SimpleMapper implements LocaleMapper {
        @Override
        public Optional<String> toProviderLanguage(String minecraftLocale, String providerId) {
            if (minecraftLocale.startsWith("en_")) {
                return Optional.empty();
            }
            int us = minecraftLocale.indexOf('_');
            return Optional.of(us < 0 ? minecraftLocale : minecraftLocale.substring(0, us));
        }
    }

    /** One recorded provider call. */
    record Call(List<String> texts, String source, String target) {
    }

    /**
     * Provider whose behaviour is scripted per call. By default translates each text to {@code "[tgt]text"}.
     */
    static final class ScriptedProvider implements TranslationProvider {
        final String id;
        final int maxChars;
        final List<Call> calls = Collections.synchronizedList(new ArrayList<>());
        private final Deque<Function<List<String>, CompletableFuture<List<String>>>> script = new ArrayDeque<>();
        volatile Function<List<String>, CompletableFuture<List<String>>> otherwise;

        ScriptedProvider(String id, int maxChars) {
            this.id = id;
            this.maxChars = maxChars;
        }

        ScriptedProvider failNext(Kind kind) {
            script.add(texts -> CompletableFuture.failedFuture(new TranslationException(kind, "scripted " + kind)));
            return this;
        }

        ScriptedProvider failAlways(Kind kind) {
            otherwise = texts -> CompletableFuture.failedFuture(new TranslationException(kind, "scripted " + kind));
            return this;
        }

        ScriptedProvider then(Function<List<String>, CompletableFuture<List<String>>> f) {
            script.add(f);
            return this;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public boolean supports(String targetLang) {
            return true;
        }

        @Override
        public CompletableFuture<List<String>> translate(List<String> texts, String sourceLang, String targetLang) {
            calls.add(new Call(List.copyOf(texts), sourceLang, targetLang));
            Function<List<String>, CompletableFuture<List<String>>> next;
            synchronized (script) {
                next = script.poll();
            }
            if (next == null) {
                next = otherwise;
            }
            if (next != null) {
                return next.apply(texts);
            }
            return CompletableFuture.completedFuture(texts.stream().map(t -> "[" + targetLang + "]" + t).toList());
        }

        @Override
        public int maxCharsPerRequest() {
            return maxChars;
        }

        List<List<String>> callTexts() {
            synchronized (calls) {
                return calls.stream().map(Call::texts).toList();
            }
        }
    }

    /** Manual clock; {@link #sleep} advances time instead of blocking. */
    static final class ManualTime implements TimeSource {
        private long now = 1_000_000;
        long slept;

        @Override
        public synchronized long millis() {
            return now;
        }

        @Override
        public synchronized void sleep(long millis) {
            now += millis;
            slept += millis;
        }

        synchronized void advance(long millis) {
            now += millis;
        }
    }
}
