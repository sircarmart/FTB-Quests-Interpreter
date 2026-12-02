package com.curimz.ftbqinterpreter.core.locale;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Default {@link LocaleMapper} (PLAN §5). Thread-safe and immutable.
 *
 * <p>Mapping happens in two steps:
 * <ol>
 *   <li>Minecraft code → <em>canonical</em> Google-style code: explicit table for regional variants and
 *       dialects ({@code es_mx → es}, {@code pt_pt → pt-PT}, {@code zh_tw → zh-TW}, {@code bar → de}...),
 *       otherwise the language part before {@code _} ({@code fr_ca → fr}).</li>
 *   <li>Canonical code → provider dialect for {@value #GOOGLE_FREE}, {@value #LINGVA}, {@value #MYMEMORY} and
 *       {@value #LIBRETRANSLATE}; unknown provider ids get the canonical code.</li>
 * </ol>
 *
 * <p>Skipped (empty result): locales whose language equals the configured source language (default
 * {@code en}, i.e. every {@code en_*}), and joke/constructed locales with no real translation target
 * ({@code lol_us}, {@code en_pt}, {@code en_ud}, {@code enp}, {@code enws}, {@code qya_aa}, {@code tlh_aa},
 * {@code jbo_en}). A non-blank {@code forceTargetLanguage} bypasses both checks; it may be given as a
 * Minecraft code ({@code pt_br}) or a provider-style code ({@code pt-BR}, {@code es}) and is mapped through
 * the same tables.
 */
public final class DefaultLocaleMapper implements LocaleMapper {

    public static final String GOOGLE_FREE = "google_free";
    public static final String LINGVA = "lingva";
    public static final String MYMEMORY = "mymemory";
    public static final String LIBRETRANSLATE = "libretranslate";

    /** Joke / constructed Minecraft 1.19.2 locales that no translation service can target. */
    static final Set<String> JOKE_LOCALES = Set.of(
            "lol_us", "en_pt", "en_ud", "enp", "enws", "qya_aa", "tlh_aa", "jbo_en");

    /** Minecraft code → canonical (Google-style) code, where "language part before _" is wrong. */
    private static final Map<String, String> CANONICAL = Map.ofEntries(
            // Chinese / Portuguese variants
            Map.entry("zh_cn", "zh-CN"),
            Map.entry("zh_tw", "zh-TW"),
            Map.entry("zh_hk", "zh-TW"),
            Map.entry("lzh", "zh-TW"),
            Map.entry("pt_pt", "pt-PT"),
            Map.entry("pt_br", "pt"),
            // Language-code differences
            Map.entry("he_il", "he"),
            Map.entry("fil_ph", "tl"),
            Map.entry("tl_ph", "tl"),
            Map.entry("no_no", "no"),
            Map.entry("nb_no", "no"),
            Map.entry("nn_no", "no"),
            Map.entry("sr_sp", "sr"),
            Map.entry("sr_cs", "sr"),
            Map.entry("zlm_arab", "ms"),
            // Regional dialects with no machine-translation target → closest standard language
            Map.entry("esan", "es"),
            Map.entry("ast_es", "es"),
            Map.entry("val_es", "ca"),
            Map.entry("bar", "de"),
            Map.entry("fra_de", "de"),
            Map.entry("ksh", "de"),
            Map.entry("nds_de", "de"),
            Map.entry("sxu", "de"),
            Map.entry("swg", "de"),
            Map.entry("brb", "nl"),
            Map.entry("vec_it", "it"),
            Map.entry("fur_it", "it"),
            Map.entry("lmo", "it"),
            Map.entry("lij_it", "it"),
            Map.entry("rpr", "ru"),
            Map.entry("ry_ua", "uk"),
            Map.entry("szl", "pl"),
            Map.entry("ovd", "sv"));

    /** Canonical codes LibreTranslate names differently. */
    private static final Map<String, String> LIBRETRANSLATE_CODES = Map.of(
            "zh-CN", "zh",
            "zh-TW", "zt",
            "pt-PT", "pt",
            "no", "nb");

    /** Canonical codes Lingva names differently (lingva-scraper {@code languages.json}). */
    private static final Map<String, String> LINGVA_CODES = Map.of(
            "zh-CN", "zh",
            "zh-TW", "zh_HANT",
            "pt-PT", "pt",
            "he", "iw");

    /** Locales whose region must not be passed to MyMemory as {@code xx-YY} (fictional region suffix). */
    private static final Set<String> MYMEMORY_NO_REGION = Set.of("eo_uy", "la_la", "io_en");

    private static final Set<String> ISO_COUNTRIES = Set.of(Locale.getISOCountries());

    private final String sourceLanguage;
    private final String forceTargetLanguage;

    /** Skips {@code en_*}; no forced target. */
    public DefaultLocaleMapper() {
        this("en", null);
    }

    /**
     * @param sourceLanguage      language (e.g. {@code "en"}) whose locales are skipped because the quest text
     *                            is assumed to already be in it; {@code null}, blank or {@code "auto"} skips none
     * @param forceTargetLanguage if non-blank, every locale maps to this language instead (Minecraft or
     *                            provider-style code)
     */
    public DefaultLocaleMapper(String sourceLanguage, String forceTargetLanguage) {
        this.sourceLanguage = normalizeOptional(sourceLanguage);
        String forced = normalizeOptional(forceTargetLanguage);
        this.forceTargetLanguage = forced == null ? null : normalizeCode(forced);
    }

    @Override
    public Optional<String> toProviderLanguage(String minecraftLocale, String providerId) {
        if (forceTargetLanguage != null) {
            return Optional.of(toProvider(forceTargetLanguage, providerId));
        }
        if (minecraftLocale == null || minecraftLocale.isBlank()) {
            return Optional.empty();
        }
        String code = normalizeCode(minecraftLocale);
        if (JOKE_LOCALES.contains(code)) {
            return Optional.empty();
        }
        if (sourceLanguage != null && !"auto".equals(sourceLanguage)
                && languagePart(code).equals(languagePart(normalizeCode(sourceLanguage)))) {
            return Optional.empty();
        }
        return Optional.of(toProvider(code, providerId));
    }

    /** The canonical Google-style code for a (normalized) Minecraft code. */
    static String canonical(String code) {
        String mapped = CANONICAL.get(code);
        if (mapped != null) {
            return mapped;
        }
        String language = languagePart(code);
        // Regional variants of languages handled above (e.g. "zh_sg", "pt_ao", "es_xx").
        if (language.equals("zh")) {
            return "zh-CN";
        }
        return language;
    }

    private static String toProvider(String code, String providerId) {
        String canonical = canonical(code);
        String provider = providerId == null ? "" : providerId.toLowerCase(Locale.ROOT);
        switch (provider) {
            case GOOGLE_FREE:
                return canonical.equals("he") ? "iw" : canonical;
            case LINGVA:
                return LINGVA_CODES.getOrDefault(canonical, canonical);
            case LIBRETRANSLATE:
                return LIBRETRANSLATE_CODES.getOrDefault(canonical, canonical);
            case MYMEMORY:
                return myMemory(code, canonical);
            default:
                return canonical;
        }
    }

    /** MyMemory takes RFC 3066 codes: keep the real region ({@code es-MX}, {@code pt-BR}) when there is one. */
    private static String myMemory(String code, String canonical) {
        if (canonical.indexOf('-') >= 0) {
            return canonical; // zh-CN, zh-TW, pt-PT
        }
        int sep = code.indexOf('_');
        if (sep == 2 && CANONICAL.get(code) == null && !MYMEMORY_NO_REGION.contains(code)) {
            String region = code.substring(sep + 1).toUpperCase(Locale.ROOT);
            if (region.length() == 2 && ISO_COUNTRIES.contains(region)) {
                return canonical + "-" + region;
            }
        }
        if (code.equals("pt_br")) {
            return "pt-BR";
        }
        return canonical;
    }

    private static String languagePart(String code) {
        int sep = code.indexOf('_');
        return sep < 0 ? code : code.substring(0, sep);
    }

    /** Lower-cases and turns provider-style separators into Minecraft's: {@code "pt-BR" → "pt_br"}. */
    private static String normalizeCode(String code) {
        String c = code.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        // Accept provider-style canonical codes as forced targets.
        return switch (c) {
            case "zh", "zh_hans" -> "zh_cn";
            case "zt", "zh_hant" -> "zh_tw";
            case "iw" -> "he_il";
            case "fil" -> "fil_ph";
            default -> c;
        };
    }

    private static String normalizeOptional(String s) {
        return s == null || s.isBlank() ? null : s.trim().toLowerCase(Locale.ROOT);
    }
}
