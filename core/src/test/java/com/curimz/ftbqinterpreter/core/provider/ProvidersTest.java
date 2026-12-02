package com.curimz.ftbqinterpreter.core.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class ProvidersTest {

    @Test
    void defaultChainSkipsUnconfiguredLibreTranslate() {
        List<TranslationProvider> chain = Providers.buildChain(null, null, new FakeTransport());
        assertEquals(List.of("google_free", "lingva", "mymemory"), chain.stream().map(TranslationProvider::id).toList());
    }

    @Test
    void customOrderDedupesAndIgnoresUnknown() {
        Providers.Settings s = new Providers.Settings(List.of("https://x.example"), "http://localhost:5000", "",
                "", "auto");
        List<TranslationProvider> chain = Providers.buildChain(
                List.of("LibreTranslate", "mymemory", "nope", "mymemory", "lingva"), s, new FakeTransport());
        assertEquals(List.of("libretranslate", "mymemory", "lingva"),
                chain.stream().map(TranslationProvider::id).toList());
        assertEquals(List.of("https://x.example"), ((LingvaProvider) chain.get(2)).instances());
    }

    @Test
    void userAgentIsGeneric() {
        assertEquals("FTBQuestsInterpreter/0.1.0", JdkHttpTransport.userAgent("0.1.0"));
        assertEquals("FTBQuestsInterpreter/dev", JdkHttpTransport.userAgent(null));
    }
}
