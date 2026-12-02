package com.curimz.ftbqinterpreter.core.locale;

import java.util.Optional;

/** Maps Minecraft locale codes (e.g. {@code es_mx}) to provider language codes. Implemented in WP1. */
public interface LocaleMapper {

    /**
     * @param minecraftLocale lower-case Minecraft code such as {@code "es_mx"}, {@code "zh_cn"}
     * @param providerId      {@link com.curimz.ftbqinterpreter.core.provider.TranslationProvider#id()}
     * @return the provider's language code, or empty when the locale should not be translated
     *         (English source locales, joke locales, unsupported)
     */
    Optional<String> toProviderLanguage(String minecraftLocale, String providerId);
}
