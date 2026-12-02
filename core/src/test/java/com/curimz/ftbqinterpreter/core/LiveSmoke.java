package com.curimz.ftbqinterpreter.core;

import com.curimz.ftbqinterpreter.core.cache.TranslationCache;
import com.curimz.ftbqinterpreter.core.provider.GoogleFreeProvider;
import com.curimz.ftbqinterpreter.core.provider.HttpTransport;
import com.curimz.ftbqinterpreter.core.provider.JdkHttpTransport;
import com.curimz.ftbqinterpreter.core.provider.LibreTranslateProvider;
import com.curimz.ftbqinterpreter.core.provider.LingvaProvider;
import com.curimz.ftbqinterpreter.core.provider.MyMemoryProvider;
import com.curimz.ftbqinterpreter.core.provider.Providers;
import com.curimz.ftbqinterpreter.core.provider.TranslationException;
import com.curimz.ftbqinterpreter.core.provider.TranslationProvider;
import com.curimz.ftbqinterpreter.core.service.TranslationService;
import com.curimz.ftbqinterpreter.core.service.TranslatorSettings;
import com.curimz.ftbqinterpreter.core.text.ProtectedText;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Manual live smoke test against the real free services. NOT part of {@code ./gradlew test}; run with
 * {@code ./gradlew :core:liveSmoke} (a UTF-8 copy of the output goes to {@code core/build/live-smoke.txt}). Set {@code FTBQI_LIBRE_URL} (and optionally {@code FTBQI_LIBRE_KEY}) to also
 * try a LibreTranslate instance.
 */
public final class LiveSmoke {

    private static final List<String> SAMPLES = List.of(
            "Craft a cauldron to begin your journey.",
            "Collect 16 lavender",
            "Hello world. These are two sentences.");
    private static final List<String> LANGS = List.of("es", "pt", "de", "ja");

    private LiveSmoke() {
    }

    public static void main(String[] args) throws Exception {
        OutputStream sink = new FileOutputStream(FileDescriptor.out);
        String file = System.getProperty("ftbqi.smokeOut");
        if (file != null && !file.isBlank()) {
            // Also write a UTF-8 copy: Windows consoles / Gradle may mangle non-Latin output.
            OutputStream console = sink;
            OutputStream copy = Files.newOutputStream(Path.of(file));
            sink = new OutputStream() {
                @Override
                public void write(int b) throws IOException {
                    console.write(b);
                    copy.write(b);
                }

                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    console.write(b, off, len);
                    copy.write(b, off, len);
                }

                @Override
                public void flush() throws IOException {
                    console.flush();
                    copy.flush();
                }
            };
        }
        PrintStream out = new PrintStream(sink, true, StandardCharsets.UTF_8);
        HttpTransport http = new JdkHttpTransport(System.getProperty("ftbqi.version", "dev"));

        List<TranslationProvider> providers = new ArrayList<>();
        providers.add(new GoogleFreeProvider(http));
        for (String instance : LingvaProvider.DEFAULT_INSTANCES) {
            providers.add(new LingvaProvider(http, List.of(instance)));
        }
        providers.add(new MyMemoryProvider(http));
        String libre = System.getenv("FTBQI_LIBRE_URL");
        if (libre != null && !libre.isBlank()) {
            providers.add(new LibreTranslateProvider(http, libre, System.getenv("FTBQI_LIBRE_KEY")));
        }

        for (TranslationProvider p : providers) {
            String label = p instanceof LingvaProvider l ? "lingva " + l.instances().get(0) : p.id();
            out.println("=== " + label);
            for (String lang : LANGS) {
                long start = System.nanoTime();
                try {
                    List<String> result = p.translate(SAMPLES, "auto", lang).get(60, TimeUnit.SECONDS);
                    out.printf("  [%s] OK %d ms%n", lang, (System.nanoTime() - start) / 1_000_000);
                    for (String r : result) {
                        out.println("      " + r);
                    }
                } catch (ExecutionException e) {
                    String kind = e.getCause() instanceof TranslationException te ? te.kind().name() : "ERROR";
                    out.printf("  [%s] %s %d ms: %s%n", lang, kind, (System.nanoTime() - start) / 1_000_000,
                            e.getCause().getMessage());
                    if (p instanceof LingvaProvider) {
                        break; // instance is down; don't hammer it
                    }
                }
            }
        }

        out.println("=== TranslationService end-to-end (default chain: google_free, lingva, mymemory; es_mx)");
        serviceSmoke(out, http);
        out.flush();
        System.exit(0);
    }

    private static void serviceSmoke(PrintStream out, HttpTransport http) throws InterruptedException {
        Map<String, String> store = new ConcurrentHashMap<>();
        TranslationCache cache = new TranslationCache() {
            @Override
            public String locale() {
                return "es_mx";
            }

            @Override
            public Optional<String> get(String original) {
                return Optional.ofNullable(store.get(original));
            }

            @Override
            public void put(String original, String translated, String providerId) {
                store.put(original, translated + "   <- " + providerId);
            }

            @Override
            public void flush() {
            }

            @Override
            public void clear() {
                store.clear();
            }
        };
        TranslationService service = new TranslationService(
                raw -> wholeString(raw),
                (locale, providerId) -> Optional.of(locale.substring(0, 2)),
                locale -> cache,
                Providers.buildChain(null, null, http),
                TranslatorSettings.defaults());
        CountDownLatch done = new CountDownLatch(1);
        service.setOnTranslationsReady(() -> {
            if (store.size() == SAMPLES.size()) {
                done.countDown();
            }
        });
        service.setLocale("es_mx");
        long start = System.nanoTime();
        for (String s : SAMPLES) {
            out.println("  first call returns: " + service.translateOrQueue(s));
        }
        boolean ok = done.await(60, TimeUnit.SECONDS);
        out.printf("  %s after %d ms%n", ok ? "translated" : "TIMED OUT", (System.nanoTime() - start) / 1_000_000);
        for (String s : SAMPLES) {
            out.println("  second call returns: " + service.translateOrQueue(s));
        }
        service.shutdown();
    }

    private static ProtectedText wholeString(String raw) {
        return new ProtectedText() {
            @Override
            public String original() {
                return raw;
            }

            @Override
            public boolean isTranslatable() {
                return !raw.isBlank();
            }

            @Override
            public List<String> segments() {
                return List.of(raw);
            }

            @Override
            public Optional<String> restore(List<String> translatedSegments) {
                return Optional.of(translatedSegments.get(0));
            }
        };
    }
}
