package com.curimz.ftbqinterpreter.core.provider;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** Builds the ordered provider chain from config values. */
public final class Providers {

    /** Default fallback order. {@code libretranslate} is skipped unless a URL is configured. */
    public static final List<String> DEFAULT_ORDER = List.of(
            GoogleFreeProvider.ID, LingvaProvider.ID, MyMemoryProvider.ID, LibreTranslateProvider.ID);

    /**
     * Provider-specific config.
     *
     * @param lingvaInstances    Lingva base URLs; null or empty for {@link LingvaProvider#DEFAULT_INSTANCES}
     * @param libreTranslateUrl  LibreTranslate base URL; blank disables that provider
     * @param libreTranslateKey  optional LibreTranslate API key
     * @param myMemoryEmail      optional e-mail for MyMemory's higher quota (only sent if the user sets it)
     * @param sourceLanguage     configured source language; used by MyMemory instead of {@code auto}
     */
    public record Settings(List<String> lingvaInstances, String libreTranslateUrl, String libreTranslateKey,
            String myMemoryEmail, String sourceLanguage) {

        public static Settings defaults() {
            return new Settings(List.of(), "", "", "", "auto");
        }
    }

    private Providers() {
    }

    /**
     * @param order provider ids in fallback order; unknown ids and duplicates are ignored
     * @return the providers to use, in order (unconfigured LibreTranslate omitted)
     */
    public static List<TranslationProvider> buildChain(List<String> order, Settings settings, HttpTransport transport) {
        Settings s = settings == null ? Settings.defaults() : settings;
        List<TranslationProvider> chain = new ArrayList<>();
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (String id : order == null || order.isEmpty() ? DEFAULT_ORDER : order) {
            if (id != null) {
                ids.add(id.trim().toLowerCase(Locale.ROOT));
            }
        }
        for (String id : ids) {
            switch (id) {
                case GoogleFreeProvider.ID -> chain.add(new GoogleFreeProvider(transport));
                case LingvaProvider.ID -> chain.add(new LingvaProvider(transport,
                        s.lingvaInstances() == null || s.lingvaInstances().isEmpty()
                                ? LingvaProvider.DEFAULT_INSTANCES : s.lingvaInstances()));
                case MyMemoryProvider.ID -> {
                    String src = s.sourceLanguage() == null || "auto".equals(s.sourceLanguage())
                            ? "en" : s.sourceLanguage();
                    chain.add(new MyMemoryProvider(transport, s.myMemoryEmail(), src));
                }
                case LibreTranslateProvider.ID -> {
                    LibreTranslateProvider p = new LibreTranslateProvider(transport, s.libreTranslateUrl(),
                            s.libreTranslateKey());
                    if (p.isConfigured()) {
                        chain.add(p);
                    }
                }
                default -> {
                    // unknown id: ignore (logged by the caller if desired)
                }
            }
        }
        return chain;
    }
}
