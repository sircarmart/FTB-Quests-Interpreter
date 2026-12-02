package com.curimz.ftbqinterpreter.core.locale;

import static com.curimz.ftbqinterpreter.core.locale.DefaultLocaleMapper.GOOGLE_FREE;
import static com.curimz.ftbqinterpreter.core.locale.DefaultLocaleMapper.LIBRETRANSLATE;
import static com.curimz.ftbqinterpreter.core.locale.DefaultLocaleMapper.LINGVA;
import static com.curimz.ftbqinterpreter.core.locale.DefaultLocaleMapper.MYMEMORY;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class DefaultLocaleMapperTest {

    private final LocaleMapper mapper = new DefaultLocaleMapper();

    @ParameterizedTest(name = "{0}")
    @CsvSource({
        // mc locale, google_free, lingva, mymemory, libretranslate
        "es_mx, es,    es,      es-MX, es",
        "es_es, es,    es,      es-ES, es",
        "es_ar, es,    es,      es-AR, es",
        "es_cl, es,    es,      es-CL, es",
        "es_ec, es,    es,      es-EC, es",
        "es_uy, es,    es,      es-UY, es",
        "es_ve, es,    es,      es-VE, es",
        "pt_br, pt,    pt,      pt-BR, pt",
        "pt_pt, pt-PT, pt,      pt-PT, pt",
        "zh_cn, zh-CN, zh,      zh-CN, zh",
        "zh_tw, zh-TW, zh_HANT, zh-TW, zt",
        "zh_hk, zh-TW, zh_HANT, zh-TW, zt",
        "he_il, iw,    iw,      he,    he",
        "fr_fr, fr,    fr,      fr-FR, fr",
        "fr_ca, fr,    fr,      fr-CA, fr",
        "de_de, de,    de,      de-DE, de",
        "de_at, de,    de,      de-AT, de",
        "ru_ru, ru,    ru,      ru-RU, ru",
        "ja_jp, ja,    ja,      ja-JP, ja",
        "ko_kr, ko,    ko,      ko-KR, ko",
        "nn_no, no,    no,      no,    nb",
        "fil_ph, tl,   tl,      tl,    tl",
        "bar,   de,    de,      de,    de",
        "esan,  es,    es,      es,    es",
        "val_es, ca,   ca,      ca,    ca",
        "eo_uy, eo,    eo,      eo,    eo",
        "la_la, la,    la,      la,    la",
        "ES_MX, es,    es,      es-MX, es",
        "pt-BR, pt,    pt,      pt-BR, pt",
    })
    void mapsPerProvider(String mc, String google, String lingva, String myMemory, String libre) {
        assertEquals(Optional.of(google), mapper.toProviderLanguage(mc, GOOGLE_FREE));
        assertEquals(Optional.of(lingva), mapper.toProviderLanguage(mc, LINGVA));
        assertEquals(Optional.of(myMemory), mapper.toProviderLanguage(mc, MYMEMORY));
        assertEquals(Optional.of(libre), mapper.toProviderLanguage(mc, LIBRETRANSLATE));
    }

    @Test
    void unknownCodesUseLanguagePart() {
        assertEquals(Optional.of("xx"), mapper.toProviderLanguage("xx_yy", GOOGLE_FREE));
        assertEquals(Optional.of("tok"), mapper.toProviderLanguage("tok", GOOGLE_FREE));
        assertEquals(Optional.of("fr"), mapper.toProviderLanguage("fr_fr", "some_future_provider"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"en_us", "en_gb", "en_au", "en_ca", "en_nz", "EN_US"})
    void englishIsSkippedByDefault(String mc) {
        for (String provider : List.of(GOOGLE_FREE, LINGVA, MYMEMORY, LIBRETRANSLATE)) {
            assertEquals(Optional.empty(), mapper.toProviderLanguage(mc, provider));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"lol_us", "en_pt", "en_ud", "enp", "enws", "qya_aa", "tlh_aa", "jbo_en"})
    void jokeLocalesAreSkipped(String mc) {
        assertEquals(Optional.empty(), new DefaultLocaleMapper(null, null).toProviderLanguage(mc, GOOGLE_FREE));
    }

    @Test
    void blankLocaleIsSkipped() {
        assertEquals(Optional.empty(), mapper.toProviderLanguage("", GOOGLE_FREE));
        assertEquals(Optional.empty(), mapper.toProviderLanguage(null, GOOGLE_FREE));
    }

    @Test
    void sourceLanguageSkipIsConfigurable() {
        LocaleMapper noSkip = new DefaultLocaleMapper(null, null);
        assertEquals(Optional.of("en"), noSkip.toProviderLanguage("en_gb", GOOGLE_FREE));
        LocaleMapper auto = new DefaultLocaleMapper("auto", null);
        assertEquals(Optional.of("en"), auto.toProviderLanguage("en_us", GOOGLE_FREE));
        LocaleMapper german = new DefaultLocaleMapper("de", null);
        assertEquals(Optional.empty(), german.toProviderLanguage("de_ch", GOOGLE_FREE));
        assertEquals(Optional.of("en"), german.toProviderLanguage("en_us", GOOGLE_FREE));
    }

    @Test
    void forcedTargetOverridesEverything() {
        LocaleMapper forced = new DefaultLocaleMapper("en", "pt-BR");
        assertEquals(Optional.of("pt"), forced.toProviderLanguage("en_us", GOOGLE_FREE));
        assertEquals(Optional.of("pt-BR"), forced.toProviderLanguage("lol_us", MYMEMORY));
        assertEquals(Optional.of("pt"), forced.toProviderLanguage("de_de", LIBRETRANSLATE));

        assertEquals(Optional.of("zh_HANT"), new DefaultLocaleMapper("en", "zh-TW").toProviderLanguage("en_us", LINGVA));
        assertEquals(Optional.of("es"), new DefaultLocaleMapper("en", " es ").toProviderLanguage("fr_fr", GOOGLE_FREE));
        assertEquals(Optional.of("es-MX"), new DefaultLocaleMapper("en", "es_mx").toProviderLanguage("fr_fr", MYMEMORY));
        assertEquals(Optional.of("iw"), new DefaultLocaleMapper("en", "he").toProviderLanguage("fr_fr", GOOGLE_FREE));
        // Blank force = no force.
        assertEquals(Optional.empty(), new DefaultLocaleMapper("en", "  ").toProviderLanguage("en_us", GOOGLE_FREE));
    }
}
