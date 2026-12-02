package com.curimz.ftbqinterpreter.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.curimz.ftbqinterpreter.core.cache.JsonFileTranslationCache;
import com.curimz.ftbqinterpreter.core.locale.DefaultLocaleMapper;
import com.curimz.ftbqinterpreter.core.provider.TranslationProvider;
import com.curimz.ftbqinterpreter.core.service.TranslationService;
import com.curimz.ftbqinterpreter.core.service.TranslatorSettings;
import com.curimz.ftbqinterpreter.core.text.FtbTextProtector;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Wires the real WP1 components (protector, locale mapper, JSON cache) into the real WP2 service. */
class EndToEndTest {

    /** Upper-cases every segment and records the target language it was asked for. */
    private static final class UpperProvider implements TranslationProvider {
        final List<String> targets = new CopyOnWriteArrayList<>();
        final List<String> received = new CopyOnWriteArrayList<>();

        @Override
        public String id() {
            return "google_free";
        }

        @Override
        public boolean supports(String targetLang) {
            return true;
        }

        @Override
        public CompletableFuture<List<String>> translate(List<String> texts, String sourceLang, String targetLang) {
            targets.add(targetLang);
            received.addAll(texts);
            List<String> out = new ArrayList<>();
            for (String t : texts) {
                out.add(t.toUpperCase(Locale.ROOT));
            }
            return CompletableFuture.completedFuture(out);
        }

        @Override
        public int maxCharsPerRequest() {
            return 4500;
        }
    }

    @Test
    void translatesFormattedQuestTextAndPersistsIt(@TempDir Path dir) throws Exception {
        UpperProvider provider = new UpperProvider();
        TranslationService service = new TranslationService(new FtbTextProtector(), new DefaultLocaleMapper(),
                locale -> new JsonFileTranslationCache(dir, locale), List.of(provider), TranslatorSettings.defaults());
        CountDownLatch ready = new CountDownLatch(1);
        service.setOnTranslationsReady(ready::countDown);
        service.setLocale("es_mx");

        String title = "Craft a &6Witch's Cauldron&r to begin";
        String image = "{image:cottagewitch:textures/palette.png width:100 height:100 align:1}";
        String escaped = "Farming \\& Gardening";

        // First call: miss, returns the original immediately and queues it.
        assertEquals(title, service.translateOrQueue(title));
        assertEquals(image, service.translateOrQueue(image));
        assertEquals(escaped, service.translateOrQueue(escaped));

        assertTrue(ready.await(10, TimeUnit.SECONDS), "translations never arrived");
        long deadline = System.currentTimeMillis() + 10_000;
        while (service.pendingCount() > 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }

        assertEquals("CRAFT A &6WITCH'S CAULDRON&r TO BEGIN", service.translateOrQueue(title));
        assertEquals(image, service.translateOrQueue(image), "image lines must never be sent or changed");
        assertEquals("FARMING \\& GARDENING", service.translateOrQueue(escaped));
        assertTrue(provider.targets.stream().allMatch("es"::equals), "es_mx should map to Google 'es'");
        assertTrue(provider.received.stream().noneMatch(s -> s.contains("&6") || s.contains("{image")),
                "format codes and components must not reach the translator");

        service.shutdown();
        assertTrue(Files.exists(dir.resolve("es_mx.json")), "cache should be flushed to disk on shutdown");

        // A new service instance reads the persisted translation without calling the provider again.
        UpperProvider second = new UpperProvider();
        TranslationService again = new TranslationService(new FtbTextProtector(), new DefaultLocaleMapper(),
                locale -> new JsonFileTranslationCache(dir, locale), List.of(second), TranslatorSettings.defaults());
        again.setLocale("es_mx");
        assertEquals("CRAFT A &6WITCH'S CAULDRON&r TO BEGIN", again.translateOrQueue(title));
        assertTrue(second.received.isEmpty());
        again.shutdown();
    }

    /** Translates with a function; records every text it receives. */
    private static final class FunctionProvider implements TranslationProvider {
        final List<String> received = new CopyOnWriteArrayList<>();
        final UnaryOperator<String> function;

        FunctionProvider(UnaryOperator<String> function) {
            this.function = function;
        }

        @Override
        public String id() {
            return "google_free";
        }

        @Override
        public boolean supports(String targetLang) {
            return true;
        }

        @Override
        public CompletableFuture<List<String>> translate(List<String> texts, String sourceLang, String targetLang) {
            received.addAll(texts);
            return CompletableFuture.completedFuture(texts.stream().map(function).toList());
        }

        @Override
        public int maxCharsPerRequest() {
            return 4500;
        }
    }

    private static String translateAndWait(TranslationService service, String raw) throws InterruptedException {
        CountDownLatch ready = new CountDownLatch(1);
        service.setOnTranslationsReady(ready::countDown);
        service.translateOrQueue(raw);
        assertTrue(ready.await(10, TimeUnit.SECONDS), "translation never arrived");
        return service.translateOrQueue(raw);
    }

    @Test
    void wholeSentenceIsSentAndMarkersMayMove(@TempDir Path dir) throws Exception {
        FunctionProvider provider = new FunctionProvider(s -> s.equals("Craft a <x1>Witch's Cauldron</x1> to begin")
                ? "<x1> Hexenkessel </x1>herstellen, um zu beginnen" : s);
        TranslationService service = new TranslationService(new FtbTextProtector(), new DefaultLocaleMapper(),
                locale -> new JsonFileTranslationCache(dir, locale), List.of(provider), TranslatorSettings.defaults());
        service.setLocale("de_de");
        assertEquals("&6Hexenkessel&r herstellen, um zu beginnen",
                translateAndWait(service, "Craft a &6Witch's Cauldron&r to begin"));
        assertEquals(List.of("Craft a <x1>Witch's Cauldron</x1> to begin"), provider.received);
        service.shutdown();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "Crea un caldero</x1> para comenzar",
        "Crea un <x1><x1>caldero</x1> para comenzar",
        "Crea un <x1>caldero</xq> para comenzar",
        "<x1>Ve</x1>"
    })
    void invalidJoinedTranslationsFallBackToPerRunSegments(String invalid, @TempDir Path dir) throws Exception {
        FunctionProvider provider = new FunctionProvider(
                s -> s.contains("<x1>") ? invalid : s.toUpperCase(Locale.ROOT));
        TranslationService service = new TranslationService(new FtbTextProtector(), new DefaultLocaleMapper(),
                locale -> new JsonFileTranslationCache(dir, locale), List.of(provider), TranslatorSettings.defaults());
        service.setLocale("es_mx");
        assertEquals("CRAFT A &6WITCH'S CAULDRON&r TO BEGIN",
                translateAndWait(service, "Craft a &6Witch's Cauldron&r to begin"));
        assertEquals(List.of("Craft a <x1>Witch's Cauldron</x1> to begin", "Craft a", "Witch's Cauldron", "to begin"),
                provider.received);
        service.shutdown();
    }

    @Test
    void englishLocaleIsNeverTranslated(@TempDir Path dir) {
        UpperProvider provider = new UpperProvider();
        TranslationService service = new TranslationService(new FtbTextProtector(), new DefaultLocaleMapper(),
                locale -> new JsonFileTranslationCache(dir, locale), List.of(provider), TranslatorSettings.defaults());
        service.setLocale("en_us");
        assertEquals("Hello", service.translateOrQueue("Hello"));
        service.shutdown();
        assertTrue(provider.received.isEmpty());
    }
}
