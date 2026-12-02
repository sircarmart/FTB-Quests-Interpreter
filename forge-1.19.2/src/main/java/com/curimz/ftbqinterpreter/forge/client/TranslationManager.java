package com.curimz.ftbqinterpreter.forge.client;

import com.curimz.ftbqinterpreter.core.cache.JsonFileTranslationCache;
import com.curimz.ftbqinterpreter.core.locale.DefaultLocaleMapper;
import com.curimz.ftbqinterpreter.core.provider.JdkHttpTransport;
import com.curimz.ftbqinterpreter.core.provider.Providers;
import com.curimz.ftbqinterpreter.core.provider.TranslationProvider;
import com.curimz.ftbqinterpreter.core.service.TranslationService;
import com.curimz.ftbqinterpreter.core.service.TranslatorSettings;
import com.curimz.ftbqinterpreter.core.text.FtbTextProtector;
import com.curimz.ftbqinterpreter.forge.FtbqInterpreter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLPaths;

/**
 * Owns the {@link TranslationService} and its background executor. All service (re)builds and locale switches run
 * serially on one daemon thread, never on the render thread (they load/flush cache files).
 */
public final class TranslationManager {

    private static final long CACHE_FLUSH_DELAY_SECONDS = 10;
    private static final long REBUILD_DEBOUNCE_MILLIS = 300;

    private final ScheduledExecutorService executor;
    private final Path cacheDir;
    private final Runnable onTranslationsReady;
    private final Runnable onDisplayChanged;
    private final AtomicBoolean shutDown = new AtomicBoolean();

    /** Read on the render thread for every quest string. */
    private volatile TranslationService service;
    private volatile ClientConfig.Values config = ClientConfig.Values.defaults();
    private volatile DefaultLocaleMapper mapper;
    private volatile List<String> providerIds = List.of();
    /** The Minecraft locale the game is using (applied to the service off-thread). */
    private volatile String gameLocale;
    /** Caches created by the current service, by locale, for {@code /ftbqi status}. */
    private final Map<String, JsonFileTranslationCache> caches = new LinkedHashMap<>();
    private ScheduledFuture<?> pendingRebuild;
    private boolean disclosed;

    /**
     * @param onTranslationsReady called on the translator's worker thread after new translations were stored
     * @param onDisplayChanged    called (on the executor thread) after a rebuild or locale switch changed what
     *                            should be displayed
     */
    public TranslationManager(Runnable onTranslationsReady, Runnable onDisplayChanged) {
        this.onTranslationsReady = onTranslationsReady;
        this.onDisplayChanged = onDisplayChanged;
        this.cacheDir = FMLPaths.CONFIGDIR.get().resolve(FtbqInterpreter.MOD_ID).resolve("cache");
        this.executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "FTBQI-Background");
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            return t;
        });
    }

    public TranslationService service() {
        return service;
    }

    public ClientConfig.Values config() {
        return config;
    }

    public String gameLocale() {
        return gameLocale;
    }

    /** Rebuilds the service from the current config (debounced, off-thread). */
    public void requestRebuild() {
        synchronized (this) {
            if (shutDown.get()) {
                return;
            }
            if (pendingRebuild != null) {
                pendingRebuild.cancel(false);
            }
            try {
                pendingRebuild = executor.schedule(this::rebuildNow, REBUILD_DEBOUNCE_MILLIS, TimeUnit.MILLISECONDS);
            } catch (RejectedExecutionException e) {
                // shutting down
            }
        }
    }

    /** Rebuilds now on the executor; the future completes after the new service is live. */
    public CompletableFuture<Void> rebuild() {
        return run(this::rebuildNow);
    }

    /** Tells the service which Minecraft locale is selected (off-thread; no-op if unchanged). */
    public void setGameLocale(String locale) {
        String loc = locale == null || locale.isBlank() ? null : locale.trim().toLowerCase(Locale.ROOT);
        if (loc == null || loc.equals(gameLocale)) {
            return;
        }
        gameLocale = loc;
        run(() -> {
            TranslationService s = service;
            if (s != null && !loc.equals(s.activeLocale())) {
                s.setLocale(loc);
                logLocale(s);
                onDisplayChanged.run();
            }
        });
    }

    /** Clears the active locale's cache (off-thread). */
    public CompletableFuture<Void> clearActiveCache() {
        return run(() -> {
            TranslationService s = service;
            if (s != null) {
                s.clearActiveCache();
                onDisplayChanged.run();
            }
        });
    }

    /** Runs {@code task} on the background executor; failures are logged, never thrown. */
    public CompletableFuture<Void> run(Runnable task) {
        try {
            return CompletableFuture.runAsync(() -> {
                try {
                    task.run();
                } catch (Throwable t) {
                    FtbqInterpreter.LOGGER.warn("FTB Quests Interpreter background task failed", t);
                }
            }, executor);
        } catch (RejectedExecutionException e) {
            return CompletableFuture.completedFuture(null);
        }
    }

    /** Provider id → target language code for the active locale (empty when the locale is not translated). */
    public Map<String, String> providerLanguages() {
        Map<String, String> out = new LinkedHashMap<>();
        DefaultLocaleMapper m = mapper;
        TranslationService s = service;
        String loc = s == null ? null : s.activeLocale();
        if (m == null || loc == null) {
            return out;
        }
        for (String id : providerIds) {
            try {
                Optional<String> lang = m.toProviderLanguage(loc, id);
                lang.ifPresent(l -> out.put(id, l));
            } catch (RuntimeException e) {
                // ignore
            }
        }
        return out;
    }

    /** Number of entries in the active locale's cache, or -1 if unknown. */
    public int activeCacheSize() {
        TranslationService s = service;
        String loc = s == null ? null : s.activeLocale();
        if (loc == null) {
            return -1;
        }
        JsonFileTranslationCache c;
        synchronized (caches) {
            c = caches.get(loc);
        }
        try {
            return c == null ? -1 : c.size();
        } catch (RuntimeException e) {
            return -1;
        }
    }

    public Path cacheDir() {
        return cacheDir;
    }

    /** Flushes caches and stops all threads. Idempotent; safe from any thread (including a shutdown hook). */
    public void shutdown() {
        if (!shutDown.compareAndSet(false, true)) {
            return;
        }
        synchronized (this) {
            if (pendingRebuild != null) {
                pendingRebuild.cancel(false);
            }
        }
        TranslationService s = service;
        service = null;
        if (s != null) {
            try {
                s.shutdown();
            } catch (Throwable t) {
                FtbqInterpreter.LOGGER.warn("Error while stopping the translation service", t);
            }
        }
        executor.shutdown();
        try {
            executor.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------------------------------------ internals

    private void rebuildNow() {
        if (shutDown.get()) {
            return;
        }
        ClientConfig.Values cfg = ClientConfig.snapshot();
        config = cfg;

        // Stop (and flush) the old service first so the new cache instance reads everything from disk. The old
        // instance keeps answering cache hits on the render thread until the new one is swapped in.
        TranslationService old = service;
        if (old != null) {
            old.shutdown();
        }
        synchronized (caches) {
            caches.clear();
        }

        TranslationService next = null;
        if (cfg.enabled()) {
            String source = cfg.sourceLanguage().isBlank() ? "auto" : cfg.sourceLanguage();
            // With "auto" we assume English quests, so en_* game languages are left alone.
            String skipLanguage = "auto".equalsIgnoreCase(source) ? "en" : source;
            DefaultLocaleMapper m = new DefaultLocaleMapper(skipLanguage, cfg.forceTargetLanguage());
            Providers.Settings ps = new Providers.Settings(cfg.lingvaInstances(), cfg.libreTranslateUrl(),
                    cfg.libreTranslateKey(), cfg.myMemoryEmail(), source);
            List<TranslationProvider> chain = Providers.buildChain(cfg.providerOrder(), ps,
                    new JdkHttpTransport(modVersion()));
            List<String> ids = new ArrayList<>();
            for (TranslationProvider p : chain) {
                ids.add(p.id());
            }
            TranslatorSettings settings = TranslatorSettings.defaults()
                    .withSourceLanguage(source)
                    .withRequestsPerSecond(cfg.requestsPerSecond());
            next = new TranslationService(new FtbTextProtector(), m, this::createCache, chain, settings);
            next.setOnTranslationsReady(onTranslationsReady);
            String loc = gameLocale;
            if (loc != null) {
                next.setLocale(loc);
            }
            mapper = m;
            providerIds = List.copyOf(ids);
            if (chain.isEmpty()) {
                FtbqInterpreter.LOGGER.warn("FTB Quests Interpreter: no usable translation service in providerOrder {}",
                        cfg.providerOrder());
            } else if (!disclosed) {
                disclosed = true;
                FtbqInterpreter.LOGGER.info("FTB Quests Interpreter: quest text is sent to the online translation "
                        + "service(s) {} to translate it into the selected game language; results are cached in {}. "
                        + "Set enabled=false in config/{} to turn this off.", ids, cacheDir, ClientConfig.FILE_NAME);
            }
        } else {
            mapper = null;
            providerIds = List.of();
            FtbqInterpreter.LOGGER.info("FTB Quests Interpreter is disabled in its config; quests show their original text.");
        }
        if (shutDown.get()) {
            if (next != null) {
                next.shutdown(); // the game closed while we were building
            }
            return;
        }
        service = next;
        if (next != null) {
            logLocale(next);
        }
        onDisplayChanged.run();
    }

    private JsonFileTranslationCache createCache(String locale) {
        JsonFileTranslationCache c = new JsonFileTranslationCache(cacheDir, locale, executor,
                CACHE_FLUSH_DELAY_SECONDS, TimeUnit.SECONDS);
        synchronized (caches) {
            caches.put(locale, c);
        }
        return c;
    }

    private void logLocale(TranslationService s) {
        String loc = s.activeLocale();
        if (loc == null) {
            return;
        }
        if (s.isTranslatingActiveLocale()) {
            FtbqInterpreter.LOGGER.info("FTB Quests Interpreter: translating quests for {} ({})", loc,
                    providerLanguages());
        } else {
            FtbqInterpreter.LOGGER.info("FTB Quests Interpreter: game language {} is not translated "
                    + "(same as the quest source language, or not supported)", loc);
        }
    }

    private static String modVersion() {
        try {
            return ModList.get().getModContainerById(FtbqInterpreter.MOD_ID)
                    .map(c -> c.getModInfo().getVersion().toString())
                    .orElse("dev");
        } catch (RuntimeException e) {
            return "dev";
        }
    }
}
