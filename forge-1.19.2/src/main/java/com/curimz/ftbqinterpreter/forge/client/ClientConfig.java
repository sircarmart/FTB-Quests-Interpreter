package com.curimz.ftbqinterpreter.forge.client;

import java.util.ArrayList;
import java.util.List;
import net.minecraftforge.common.ForgeConfigSpec;

/** Client config, {@code config/ftbquests_interpreter-client.toml}. */
public final class ClientConfig {

    public static final String FILE_NAME = "ftbquests_interpreter-client.toml";

    public static final ForgeConfigSpec SPEC;

    private static final ForgeConfigSpec.BooleanValue ENABLED;
    private static final ForgeConfigSpec.ConfigValue<List<? extends String>> PROVIDER_ORDER;
    private static final ForgeConfigSpec.ConfigValue<List<? extends String>> LINGVA_INSTANCES;
    private static final ForgeConfigSpec.ConfigValue<String> LIBRETRANSLATE_URL;
    private static final ForgeConfigSpec.ConfigValue<String> LIBRETRANSLATE_KEY;
    private static final ForgeConfigSpec.ConfigValue<String> MYMEMORY_EMAIL;
    private static final ForgeConfigSpec.ConfigValue<String> SOURCE_LANGUAGE;
    private static final ForgeConfigSpec.ConfigValue<String> FORCE_TARGET_LANGUAGE;
    private static final ForgeConfigSpec.DoubleValue REQUESTS_PER_SECOND;
    private static final ForgeConfigSpec.BooleanValue SHOW_TRANSLATING_INDICATOR;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();
        b.comment("FTB Quests Interpreter: machine-translates FTB Quests text into the language selected in",
                "Minecraft's settings. Quest text is sent to the online translation services listed below and the",
                "results are cached in config/ftbquests_interpreter/cache/. Changes apply on save (or /ftbqi reload).")
                .push("translation");
        ENABLED = b.comment("Translate quest text. When false nothing is sent anywhere and quests show their original text.")
                .translation("ftbquests_interpreter.config.enabled")
                .define("enabled", true);
        PROVIDER_ORDER = b.comment("Translation services to try, in order; the next one is used when one fails or is",
                        "rate-limited. Known ids: google_free, mymemory, lingva, libretranslate (only used when",
                        "libreTranslateUrl is set).")
                .translation("ftbquests_interpreter.config.providerOrder")
                .defineList("providerOrder", List.of("google_free", "mymemory", "lingva", "libretranslate"),
                        ClientConfig::isString);
        LINGVA_INSTANCES = b.comment("Lingva Translate instances (base URLs). Empty = built-in list of public instances.")
                .translation("ftbquests_interpreter.config.lingvaInstances")
                .defineList("lingvaInstances", List.of(), ClientConfig::isString);
        LIBRETRANSLATE_URL = b.comment("Base URL of a LibreTranslate server, e.g. https://libretranslate.example.org.",
                        "Empty disables LibreTranslate.")
                .translation("ftbquests_interpreter.config.libreTranslateUrl")
                .define("libreTranslateUrl", "");
        LIBRETRANSLATE_KEY = b.comment("Optional LibreTranslate API key.")
                .translation("ftbquests_interpreter.config.libreTranslateKey")
                .define("libreTranslateKey", "");
        MYMEMORY_EMAIL = b.comment("Optional e-mail sent to MyMemory to raise its free daily quota. Empty = anonymous.")
                .translation("ftbquests_interpreter.config.myMemoryEmail")
                .define("myMemoryEmail", "");
        SOURCE_LANGUAGE = b.comment("Language the quests are written in. 'auto' lets the service detect it; quests are",
                        "then assumed to be English, so English game languages (en_*) are not translated.",
                        "Set e.g. 'de' for a German pack: German game languages are then skipped instead.")
                .translation("ftbquests_interpreter.config.sourceLanguage")
                .define("sourceLanguage", "auto");
        FORCE_TARGET_LANGUAGE = b.comment("Translate into this language regardless of the game language, e.g. 'es' or",
                        "'pt_br'. Empty = follow the game language.")
                .translation("ftbquests_interpreter.config.forceTargetLanguage")
                .define("forceTargetLanguage", "");
        REQUESTS_PER_SECOND = b.comment("Maximum requests per second sent to translation services (all services combined).")
                .translation("ftbquests_interpreter.config.requestsPerSecond")
                .defineInRange("requestsPerSecond", 2.0, 0.1, 20.0);
        SHOW_TRANSLATING_INDICATOR = b.comment("Show a small 'Translating...' note in the quest book while text is being translated.")
                .translation("ftbquests_interpreter.config.showTranslatingIndicator")
                .define("showTranslatingIndicator", true);
        b.pop();
        SPEC = b.build();
    }

    private ClientConfig() {
    }

    private static boolean isString(Object o) {
        return o instanceof String;
    }

    /** Immutable snapshot of the config values. */
    public record Values(boolean enabled, List<String> providerOrder, List<String> lingvaInstances,
            String libreTranslateUrl, String libreTranslateKey, String myMemoryEmail, String sourceLanguage,
            String forceTargetLanguage, double requestsPerSecond, boolean showTranslatingIndicator) {

        public static Values defaults() {
            return new Values(true, List.of("google_free", "mymemory", "lingva", "libretranslate"), List.of(),
                    "", "", "", "auto", "", 2.0, true);
        }
    }

    /** Current values, or the defaults if the config file has not been loaded (yet). */
    public static Values snapshot() {
        if (!SPEC.isLoaded()) {
            return Values.defaults();
        }
        try {
            return new Values(
                    ENABLED.get(),
                    strings(PROVIDER_ORDER.get()),
                    strings(LINGVA_INSTANCES.get()),
                    trim(LIBRETRANSLATE_URL.get()),
                    trim(LIBRETRANSLATE_KEY.get()),
                    trim(MYMEMORY_EMAIL.get()),
                    trim(SOURCE_LANGUAGE.get()),
                    trim(FORCE_TARGET_LANGUAGE.get()),
                    REQUESTS_PER_SECOND.get(),
                    SHOW_TRANSLATING_INDICATOR.get());
        } catch (RuntimeException e) {
            return Values.defaults();
        }
    }

    /** Cheap check used every frame by the indicator. */
    public static boolean showTranslatingIndicator() {
        try {
            return !SPEC.isLoaded() || SHOW_TRANSLATING_INDICATOR.get();
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static List<String> strings(List<? extends String> in) {
        List<String> out = new ArrayList<>();
        if (in != null) {
            for (String s : in) {
                if (s != null && !s.isBlank()) {
                    out.add(s.trim());
                }
            }
        }
        return List.copyOf(out);
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }
}
