package com.curimz.ftbqinterpreter.core.provider;

import static com.curimz.ftbqinterpreter.core.provider.FakeTransport.await;
import static com.curimz.ftbqinterpreter.core.provider.FakeTransport.failure;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.curimz.ftbqinterpreter.core.provider.TranslationException.Kind;
import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GoogleFreeProviderTest {

    /** Builds a gtx-shaped response: {@code [[[piece, source, null, null, 10], ...], null, "en"]}. */
    static String gtx(String... pieces) {
        JsonArray sentences = new JsonArray();
        for (String p : pieces) {
            JsonArray s = new JsonArray();
            s.add(p);
            s.add("src");
            s.add(JsonNull.INSTANCE);
            s.add(JsonNull.INSTANCE);
            s.add(10);
            sentences.add(s);
        }
        JsonArray root = new JsonArray();
        root.add(sentences);
        root.add(JsonNull.INSTANCE);
        root.add("en");
        return root.toString();
    }

    @Test
    void batchesTextsIntoOnePostAndSplitsResult() throws Exception {
        FakeTransport t = new FakeTransport()
                .respond(200, gtx("Fabrica un caldero para comenzar tu viaje.\n", "Recoge 16 lavandas\n",
                        "Hola mundo. ", "Son dos frases."));
        GoogleFreeProvider p = new GoogleFreeProvider(t);

        List<String> out = await(p.translate(List.of("Craft a cauldron to begin your journey.",
                "Collect 16 lavender", "Hello world. These are two sentences."), "auto", "es"));

        assertEquals(List.of("Fabrica un caldero para comenzar tu viaje.", "Recoge 16 lavandas",
                "Hola mundo. Son dos frases."), out);
        assertEquals(1, t.requests.size());
        HttpTransport.Request r = t.last();
        assertEquals("POST", r.method());
        Map<String, String> q = FakeTransport.query(r.uri().getRawQuery());
        assertEquals("gtx", q.get("client"));
        assertEquals("auto", q.get("sl"));
        assertEquals("es", q.get("tl"));
        assertEquals("t", q.get("dt"));
        assertFalse(q.containsKey("q"), "text must go in the POST body, not the URL");
        assertEquals("Craft a cauldron to begin your journey.\nCollect 16 lavender\nHello world. These are two sentences.",
                FakeTransport.query(r.body()).get("q"));
    }

    @Test
    void preservesSurroundingWhitespaceAndBlankTexts() throws Exception {
        FakeTransport t = new FakeTransport().respond(200, gtx("Hola\n", "Mundo"));
        List<String> out = await(new GoogleFreeProvider(t).translate(List.of(" Hello ", "", "World"), "en", "es"));
        assertEquals(List.of(" Hola ", "", "Mundo"), out);
    }

    @Test
    void allBlankInputDoesNotHitNetwork() throws Exception {
        FakeTransport t = new FakeTransport();
        assertEquals(List.of("  "), await(new GoogleFreeProvider(t).translate(List.of("  "), "auto", "es")));
        assertTrue(t.requests.isEmpty());
    }

    @Test
    void lineCountMismatchIsBadResponse() {
        FakeTransport t = new FakeTransport().respond(200, gtx("Uno y dos"));
        TranslationException e = failure(new GoogleFreeProvider(t).translate(List.of("One", "Two"), "auto", "es"));
        assertEquals(Kind.BAD_RESPONSE, e.kind());
    }

    @Test
    void http429IsRateLimited() {
        FakeTransport t = new FakeTransport().respond(429, "<html>unusual traffic</html>");
        assertEquals(Kind.RATE_LIMITED,
                failure(new GoogleFreeProvider(t).translate(List.of("One"), "auto", "es")).kind());
    }

    @Test
    void http5xxIsUnavailable() {
        FakeTransport t = new FakeTransport().respond(503, "");
        assertEquals(Kind.UNAVAILABLE,
                failure(new GoogleFreeProvider(t).translate(List.of("One"), "auto", "es")).kind());
    }

    @Test
    void timeoutAndIoErrorsAreUnavailable() {
        FakeTransport t = new FakeTransport()
                .fail(new HttpTimeoutException("request timed out"))
                .fail(new IOException("connection reset"));
        GoogleFreeProvider p = new GoogleFreeProvider(t);
        assertEquals(Kind.UNAVAILABLE, failure(p.translate(List.of("One"), "auto", "es")).kind());
        assertEquals(Kind.UNAVAILABLE, failure(p.translate(List.of("One"), "auto", "es")).kind());
    }

    @Test
    void garbageIsBadResponse() {
        FakeTransport t = new FakeTransport().respond(200, "<html>not json").respond(200, "{\"a\":1}")
                .respond(200, "[]").respond(200, "[1,null,\"en\"]");
        GoogleFreeProvider p = new GoogleFreeProvider(t);
        assertEquals(Kind.BAD_RESPONSE, failure(p.translate(List.of("One"), "auto", "es")).kind());
        assertEquals(Kind.BAD_RESPONSE, failure(p.translate(List.of("One"), "auto", "es")).kind());
        assertEquals(Kind.BAD_RESPONSE, failure(p.translate(List.of("One"), "auto", "es")).kind());
        assertEquals(Kind.BAD_RESPONSE, failure(p.translate(List.of("One"), "auto", "es")).kind());
    }

    @Test
    void emptyButValidResponseParsesAsEmptyText() throws Exception {
        FakeTransport t = new FakeTransport()
                .respond(200, "[[],null,\"en\"]")
                .respond(200, "[null,null,\"en\"]");
        GoogleFreeProvider p = new GoogleFreeProvider(t);
        assertEquals(List.of(""), await(p.translate(List.of("The"), "auto", "ru")));
        assertEquals(List.of(""), await(p.translate(List.of("The"), "auto", "ru")));
    }

    @Test
    void transportThrowingSynchronouslyIsUnavailable() {
        HttpTransport throwing = r -> {
            throw new IllegalStateException("boom");
        };
        assertEquals(Kind.UNAVAILABLE,
                failure(new GoogleFreeProvider(throwing).translate(List.of("One"), "auto", "es")).kind());
    }

    @Test
    void metadata() {
        GoogleFreeProvider p = new GoogleFreeProvider(new FakeTransport());
        assertEquals("google_free", p.id());
        assertEquals(4500, p.maxCharsPerRequest());
        assertTrue(p.supports("zh-CN"));
        assertFalse(p.supports(""));
    }
}
