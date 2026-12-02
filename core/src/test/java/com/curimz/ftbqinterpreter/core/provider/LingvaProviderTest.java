package com.curimz.ftbqinterpreter.core.provider;

import static com.curimz.ftbqinterpreter.core.provider.FakeTransport.await;
import static com.curimz.ftbqinterpreter.core.provider.FakeTransport.failure;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.curimz.ftbqinterpreter.core.provider.TranslationException.Kind;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

class LingvaProviderTest {

    private static final List<String> INSTANCES = List.of("https://a.example/", "https://b.example",
            "https://c.example");

    @Test
    void getsTranslationFromPathEncodedRequest() throws Exception {
        FakeTransport t = new FakeTransport().respond(200, "{\"translation\":\"Recoge 16 lavandas\\nHola mundo\"}");
        LingvaProvider p = new LingvaProvider(t, INSTANCES);

        assertEquals(List.of("Recoge 16 lavandas", "Hola mundo"),
                await(p.translate(List.of("Collect 16 lavender", "Hello world"), "auto", "es")));

        HttpTransport.Request r = t.last();
        assertEquals("GET", r.method());
        assertEquals("https://a.example/api/v1/auto/es/Collect%2016%20lavender%0AHello%20world",
                r.uri().toString());
    }

    @Test
    void rotatesToNextInstanceOnFailureAndRemembersIt() throws Exception {
        FakeTransport t = new FakeTransport()
                .respond(503, "{\"error\":\"Translation provider temporarily unavailable.\"}")
                .fail(new IOException("certificate expired"))
                .respond(200, "{\"translation\":\"Hola\"}")
                .respond(200, "{\"translation\":\"Mundo\"}");
        LingvaProvider p = new LingvaProvider(t, INSTANCES);

        assertEquals(List.of("Hola"), await(p.translate(List.of("Hello"), "en", "es")));
        assertEquals(List.of("a.example", "b.example", "c.example"),
                t.requests.stream().map(r -> r.uri().getHost()).toList());

        assertEquals(List.of("Mundo"), await(p.translate(List.of("World"), "en", "es")));
        assertEquals("c.example", t.last().uri().getHost(), "last working instance is tried first");
    }

    @Test
    void allInstancesDownIsUnavailable() {
        FakeTransport t = new FakeTransport().respond(502, "error code: 502").respond(403, "<html>Just a moment")
                .respond(500, "{\"error\":\"x\"}");
        TranslationException e = failure(new LingvaProvider(t, INSTANCES).translate(List.of("Hi"), "en", "es"));
        assertEquals(Kind.UNAVAILABLE, e.kind());
        assertEquals(3, t.requests.size());
    }

    @Test
    void lastInstanceRateLimitedIsReported() {
        FakeTransport t = new FakeTransport().respond(429, "");
        TranslationException e = failure(new LingvaProvider(t, List.of("https://only.example"))
                .translate(List.of("Hi"), "en", "es"));
        assertEquals(Kind.RATE_LIMITED, e.kind());
    }

    @Test
    void badResponseDoesNotRotate() {
        FakeTransport t = new FakeTransport().respond(200, "{\"translation\":\"Uno dos\"}");
        TranslationException e = failure(new LingvaProvider(t, INSTANCES)
                .translate(List.of("One", "Two"), "en", "es"));
        assertEquals(Kind.BAD_RESPONSE, e.kind());
        assertEquals(1, t.requests.size());
    }

    @Test
    void noInstancesIsUnsupported() {
        LingvaProvider p = new LingvaProvider(new FakeTransport(), List.of());
        assertFalse(p.supports("es"));
        assertTrue(new LingvaProvider(new FakeTransport()).supports("es"));
        assertEquals(LingvaProvider.DEFAULT_INSTANCES, new LingvaProvider(new FakeTransport()).instances());
    }
}
