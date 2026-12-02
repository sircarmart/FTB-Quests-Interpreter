package com.curimz.ftbqinterpreter.core.provider;

import static com.curimz.ftbqinterpreter.core.provider.FakeTransport.await;
import static com.curimz.ftbqinterpreter.core.provider.FakeTransport.failure;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.curimz.ftbqinterpreter.core.provider.TranslationException.Kind;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import org.junit.jupiter.api.Test;

class LibreTranslateProviderTest {

    @Test
    void postsArrayAndReadsArray() throws Exception {
        FakeTransport t = new FakeTransport().respond(200, "{\"translatedText\":[\"Hola\",\"Mundo\"]}");
        LibreTranslateProvider p = new LibreTranslateProvider(t, "https://lt.example/", "secret");

        assertEquals(List.of("Hola", " Mundo"), await(p.translate(List.of("Hello", " World"), "auto", "es")));

        HttpTransport.Request r = t.last();
        assertEquals("POST", r.method());
        assertEquals("https://lt.example/translate", r.uri().toString());
        JsonObject body = JsonParser.parseString(r.body()).getAsJsonObject();
        assertEquals(2, body.getAsJsonArray("q").size());
        assertEquals("auto", body.get("source").getAsString());
        assertEquals("es", body.get("target").getAsString());
        assertEquals("text", body.get("format").getAsString());
        assertEquals("secret", body.get("api_key").getAsString());
    }

    @Test
    void omitsBlankApiKey() throws Exception {
        FakeTransport t = new FakeTransport().respond(200, "{\"translatedText\":[\"Hola\"]}");
        await(new LibreTranslateProvider(t, "http://localhost:5000", " ").translate(List.of("Hi"), "en", "es"));
        assertFalse(JsonParser.parseString(t.last().body()).getAsJsonObject().has("api_key"));
    }

    @Test
    void errorsAreClassified() {
        FakeTransport t = new FakeTransport()
                .respond(400, "{\"error\":\"xx is not supported\"}")
                .respond(429, "{\"error\":\"Slowdown\"}")
                .respond(403, "{\"error\":\"Invalid API key\"}")
                .respond(200, "{\"translatedText\":[\"Hola\"]}");
        LibreTranslateProvider p = new LibreTranslateProvider(t, "https://lt.example", null);
        assertEquals(Kind.UNSUPPORTED_LANGUAGE, failure(p.translate(List.of("Hi"), "en", "xx")).kind());
        assertEquals(Kind.RATE_LIMITED, failure(p.translate(List.of("Hi"), "en", "es")).kind());
        assertEquals(Kind.UNAVAILABLE, failure(p.translate(List.of("Hi"), "en", "es")).kind());
        assertEquals(Kind.BAD_RESPONSE, failure(p.translate(List.of("Hi", "There"), "en", "es")).kind());
    }

    @Test
    void disabledWithoutUrl() {
        LibreTranslateProvider p = new LibreTranslateProvider(new FakeTransport(), "", null);
        assertFalse(p.isConfigured());
        assertFalse(p.supports("es"));
        assertEquals(Kind.UNAVAILABLE, failure(p.translate(List.of("Hi"), "en", "es")).kind());
        assertTrue(new LibreTranslateProvider(new FakeTransport(), "http://x", null).supports("es"));
    }
}
