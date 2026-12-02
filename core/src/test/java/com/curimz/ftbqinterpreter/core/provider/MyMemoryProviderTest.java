package com.curimz.ftbqinterpreter.core.provider;

import static com.curimz.ftbqinterpreter.core.provider.FakeTransport.await;
import static com.curimz.ftbqinterpreter.core.provider.FakeTransport.failure;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.curimz.ftbqinterpreter.core.provider.TranslationException.Kind;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MyMemoryProviderTest {

    private static String ok(String translated) {
        return "{\"responseData\":{\"translatedText\":\"" + translated + "\",\"match\":0.85},"
                + "\"quotaFinished\":false,\"responseDetails\":\"\",\"responseStatus\":200,\"matches\":[]}";
    }

    @Test
    void translatesBatchAndMapsAutoSource() throws Exception {
        FakeTransport t = new FakeTransport().respond(200, ok("Recoge 16\\u00a0lavandas\\nHola, mundo"));
        MyMemoryProvider p = new MyMemoryProvider(t);

        assertEquals(List.of("Recoge 16 lavandas", "Hola, mundo"),
                await(p.translate(List.of("Collect 16 lavender", "Hello world"), "auto", "es")));

        Map<String, String> q = FakeTransport.query(t.last().uri().getRawQuery());
        assertEquals("Collect 16 lavender\nHello world", q.get("q"));
        assertEquals("en|es", q.get("langpair"));
        assertFalse(q.containsKey("de"), "no e-mail unless configured");
    }

    @Test
    void sendsConfiguredEmailAndSource() throws Exception {
        FakeTransport t = new FakeTransport().respond(200, ok("Hallo"));
        MyMemoryProvider p = new MyMemoryProvider(t, "someone@example.com", "fr");
        await(p.translate(List.of("Bonjour"), "auto", "de"));
        Map<String, String> q = FakeTransport.query(t.last().uri().getRawQuery());
        assertEquals("fr|de", q.get("langpair"));
        assertEquals("someone@example.com", q.get("de"));
    }

    @Test
    void quotaExceededIsRateLimited() {
        FakeTransport t = new FakeTransport()
                .respond(200, "{\"responseData\":{\"translatedText\":\"MYMEMORY WARNING: YOU USED ALL AVAILABLE FREE "
                        + "TRANSLATIONS FOR TODAY. NEXT AVAILABLE IN 10 HOURS\"},\"quotaFinished\":true,"
                        + "\"responseStatus\":429}")
                .respond(200, "{\"responseData\":{\"translatedText\":\"x\"},\"responseStatus\":\"403\","
                        + "\"responseDetails\":\"\"}")
                .respond(429, "");
        MyMemoryProvider p = new MyMemoryProvider(t);
        assertEquals(Kind.RATE_LIMITED, failure(p.translate(List.of("Hi"), "en", "es")).kind());
        assertEquals(Kind.RATE_LIMITED, failure(p.translate(List.of("Hi"), "en", "es")).kind());
        assertEquals(Kind.RATE_LIMITED, failure(p.translate(List.of("Hi"), "en", "es")).kind());
    }

    @Test
    void invalidLanguageIsUnsupported() {
        FakeTransport t = new FakeTransport().respond(200, "{\"responseData\":{\"translatedText\":"
                + "\"'XX' IS AN INVALID TARGET LANGUAGE . EXAMPLE: LANGPAIR=EN|IT\"},"
                + "\"responseDetails\":\"'XX' IS AN INVALID TARGET LANGUAGE\",\"responseStatus\":\"403\"}");
        assertEquals(Kind.UNSUPPORTED_LANGUAGE,
                failure(new MyMemoryProvider(t).translate(List.of("Hi"), "en", "xx")).kind());
    }

    @Test
    void serverErrorIsUnavailableAndLineMismatchIsBad() {
        FakeTransport t = new FakeTransport().respond(502, "").respond(200, ok("Uno dos"));
        MyMemoryProvider p = new MyMemoryProvider(t);
        assertEquals(Kind.UNAVAILABLE, failure(p.translate(List.of("Hi"), "en", "es")).kind());
        assertEquals(Kind.BAD_RESPONSE, failure(p.translate(List.of("One", "Two"), "en", "es")).kind());
    }
}
