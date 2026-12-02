package com.curimz.ftbqinterpreter.core.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JsonFileTranslationCacheTest {

    @TempDir
    Path dir;

    @Test
    void putGetAndLocale() {
        JsonFileTranslationCache cache = new JsonFileTranslationCache(dir, "es_MX");
        assertEquals("es_mx", cache.locale());
        assertEquals(dir.resolve("es_mx.json"), cache.file());
        assertEquals(Optional.empty(), cache.get("&6Hello"));
        cache.put("&6Hello", "&6Hola", "google_free");
        assertEquals(Optional.of("&6Hola"), cache.get("&6Hello"));
        assertEquals(Optional.empty(), cache.get("&6hello"), "keys are exact");
        assertEquals(Optional.empty(), cache.get(null));
        assertFalse(Files.exists(cache.file()), "no scheduler: nothing written before flush()");
    }

    @Test
    void flushWritesDocumentedFormatAndReloads() throws IOException {
        JsonFileTranslationCache cache = new JsonFileTranslationCache(dir, "fr_fr");
        cache.put("Hello é <b> & \"q\"", "Bonjour", "lingva");
        cache.flush();
        JsonObject json = JsonParser.parseString(Files.readString(cache.file(), StandardCharsets.UTF_8))
                .getAsJsonObject();
        String key = JsonFileTranslationCache.key("Hello é <b> & \"q\"");
        assertEquals(32, key.length());
        assertTrue(key.matches("[0-9a-f]{32}"));
        JsonObject entry = json.getAsJsonObject(key);
        assertEquals("Bonjour", entry.get("t").getAsString());
        assertEquals("lingva", entry.get("p").getAsString());
        assertEquals(JsonFileTranslationCache.SCHEMA_VERSION, entry.get("v").getAsInt());

        JsonFileTranslationCache reloaded = new JsonFileTranslationCache(dir, "fr_fr");
        assertEquals(Optional.of("Bonjour"), reloaded.get("Hello é <b> & \"q\""));
        assertEquals(1, reloaded.size());
    }

    @Test
    void keyIsTruncatedSha256() {
        // SHA-256("abc") = ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad
        assertEquals("ba7816bf8f01cfea414140de5dae2223", JsonFileTranslationCache.key("abc"));
    }

    @Test
    void entriesWithOtherSchemaVersionsAreIgnored() throws IOException {
        String good = JsonFileTranslationCache.key("good");
        String old = JsonFileTranslationCache.key("old");
        Files.writeString(dir.resolve("de_de.json"), "{\"" + good + "\":{\"t\":\"gut\",\"p\":\"x\",\"v\":1},"
                + "\"" + old + "\":{\"t\":\"alt\",\"p\":\"x\",\"v\":0},\"junk\":5}");
        JsonFileTranslationCache cache = new JsonFileTranslationCache(dir, "de_de");
        assertEquals(Optional.of("gut"), cache.get("good"));
        assertEquals(Optional.empty(), cache.get("old"));
        assertEquals(1, cache.size());
    }

    @Test
    void corruptFileIsBackedUpAndCacheStartsEmpty() throws IOException {
        Path file = dir.resolve("ja_jp.json");
        Files.writeString(file, "{ this is not json");
        JsonFileTranslationCache cache = new JsonFileTranslationCache(dir, "ja_jp");
        assertEquals(0, cache.size());
        assertFalse(Files.exists(file));
        assertEquals("{ this is not json", Files.readString(dir.resolve("ja_jp.json.corrupt")));

        cache.put("Hi", "やあ", "google_free");
        cache.flush();
        assertEquals(Optional.of("やあ"), new JsonFileTranslationCache(dir, "ja_jp").get("Hi"));
    }

    @Test
    void wrongTopLevelTypeIsTreatedAsCorrupt() throws IOException {
        Files.writeString(dir.resolve("it_it.json"), "[1,2,3]");
        assertEquals(0, new JsonFileTranslationCache(dir, "it_it").size());
        assertTrue(Files.exists(dir.resolve("it_it.json.corrupt")));
    }

    @Test
    void atomicWriteLeavesNoTempFilesAndReplacesExisting() throws IOException {
        JsonFileTranslationCache cache = new JsonFileTranslationCache(dir.resolve("nested/cache"), "pt_br");
        cache.put("a", "1", "p");
        cache.flush();
        cache.put("b", "2", "p");
        cache.flush();
        try (Stream<Path> files = Files.list(dir.resolve("nested/cache"))) {
            assertEquals(List.of("pt_br.json"), files.map(p -> p.getFileName().toString()).toList());
        }
        JsonFileTranslationCache reloaded = new JsonFileTranslationCache(dir.resolve("nested/cache"), "pt_br");
        assertEquals(Optional.of("1"), reloaded.get("a"));
        assertEquals(Optional.of("2"), reloaded.get("b"));
    }

    @Test
    void flushWithoutChangesDoesNotRewrite() throws IOException {
        JsonFileTranslationCache cache = new JsonFileTranslationCache(dir, "ko_kr");
        cache.flush();
        assertFalse(Files.exists(cache.file()));
        cache.put("a", "1", "p");
        cache.flush();
        Files.writeString(cache.file(), "{}"); // external change; a no-op flush must not overwrite it
        cache.put("a", "1", "p"); // same value: not dirty
        cache.flush();
        assertEquals("{}", Files.readString(cache.file()));
    }

    @Test
    void clearDeletesFileAndEntries() throws IOException {
        JsonFileTranslationCache cache = new JsonFileTranslationCache(dir, "ru_ru");
        cache.put("a", "1", "p");
        cache.flush();
        assertTrue(Files.exists(cache.file()));
        cache.clear();
        assertFalse(Files.exists(cache.file()));
        assertEquals(Optional.empty(), cache.get("a"));
        cache.flush();
        assertFalse(Files.exists(cache.file()), "flush after clear has nothing to write");
        assertEquals(0, new JsonFileTranslationCache(dir, "ru_ru").size());
    }

    @Test
    void debouncedFlushWritesOnceAfterDelay() throws Exception {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        try {
            JsonFileTranslationCache cache =
                    new JsonFileTranslationCache(dir, "nl_nl", scheduler, 200, TimeUnit.MILLISECONDS);
            cache.put("a", "1", "p");
            cache.put("b", "2", "p");
            assertFalse(Files.exists(cache.file()), "not written immediately");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!Files.exists(cache.file()) && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertTrue(Files.exists(cache.file()), "scheduled flush ran");
            // Wait for the in-flight write to finish, then check its content.
            scheduler.submit(() -> { }).get(5, TimeUnit.SECONDS);
            JsonFileTranslationCache reloaded = new JsonFileTranslationCache(dir, "nl_nl");
            assertEquals(2, reloaded.size());
        } finally {
            scheduler.shutdownNow();
        }
    }

    @Test
    void shutDownSchedulerDoesNotBreakPut() {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        scheduler.shutdown();
        JsonFileTranslationCache cache = new JsonFileTranslationCache(dir, "sv_se", scheduler, 1, TimeUnit.SECONDS);
        cache.put("a", "1", "p");
        cache.flush();
        assertEquals(Optional.of("1"), new JsonFileTranslationCache(dir, "sv_se").get("a"));
    }

    @Test
    void concurrentPutsGetsAndFlushesLoseNothing() throws Exception {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            JsonFileTranslationCache cache =
                    new JsonFileTranslationCache(dir, "pl_pl", scheduler, 5, TimeUnit.MILLISECONDS);
            int threads = 8;
            int perThread = 500;
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int id = t;
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < perThread; i++) {
                        String key = "t" + id + "-" + i;
                        cache.put(key, key.toUpperCase(), "p");
                        assertEquals(Optional.of(key.toUpperCase()), cache.get(key));
                        if (i % 100 == 0) {
                            cache.flush();
                        }
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(60, TimeUnit.SECONDS);
            }
            cache.flush();
            assertEquals(threads * perThread, cache.size());
            JsonFileTranslationCache reloaded = new JsonFileTranslationCache(dir, "pl_pl");
            assertEquals(threads * perThread, reloaded.size());
            assertEquals(Optional.of("T7-499"), reloaded.get("t7-499"));
        } finally {
            pool.shutdownNow();
            scheduler.shutdownNow();
        }
    }

    @Test
    void rejectsUnsafeLocaleNames() {
        assertThrows(IllegalArgumentException.class, () -> new JsonFileTranslationCache(dir, "../evil"));
        assertThrows(IllegalArgumentException.class, () -> new JsonFileTranslationCache(dir, ""));
    }
}
