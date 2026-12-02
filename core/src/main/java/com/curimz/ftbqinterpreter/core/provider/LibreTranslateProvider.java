package com.curimz.ftbqinterpreter.core.provider;

import com.curimz.ftbqinterpreter.core.provider.TranslationException.Kind;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * A user-configured LibreTranslate instance: {@code POST {base}/translate} with
 * {@code {"q": [...], "source", "target", "format": "text", "api_key"}}. Supports native array batching.
 * Disabled ({@link #supports} is false) unless a base URL is configured.
 */
public final class LibreTranslateProvider implements TranslationProvider {

    public static final String ID = "libretranslate";
    public static final int DEFAULT_MAX_CHARS = 2000;

    private final HttpTransport transport;
    private final String baseUrl;
    private final String apiKey;
    private final int maxChars;

    public LibreTranslateProvider(HttpTransport transport, String baseUrl, String apiKey) {
        this(transport, baseUrl, apiKey, DEFAULT_MAX_CHARS);
    }

    public LibreTranslateProvider(HttpTransport transport, String baseUrl, String apiKey, int maxChars) {
        this.transport = transport;
        this.baseUrl = baseUrl == null || baseUrl.isBlank() ? null : ProviderSupport.stripTrailingSlash(baseUrl);
        this.apiKey = apiKey == null || apiKey.isBlank() ? null : apiKey.trim();
        this.maxChars = maxChars > 0 ? maxChars : DEFAULT_MAX_CHARS;
    }

    public boolean isConfigured() {
        return baseUrl != null;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public boolean supports(String targetLang) {
        return isConfigured() && targetLang != null && !targetLang.isBlank() && !"auto".equals(targetLang);
    }

    @Override
    public int maxCharsPerRequest() {
        return maxChars;
    }

    @Override
    public CompletableFuture<List<String>> translate(List<String> texts, String sourceLang, String targetLang) {
        if (!isConfigured()) {
            return CompletableFuture.failedFuture(
                    new TranslationException(Kind.UNAVAILABLE, "LibreTranslate URL not configured"));
        }
        // Batch natively via the q array, but still let LineBatch strip/re-apply whitespace and pass blanks.
        LineBatch batch = LineBatch.of(texts);
        if (batch.isEmpty()) {
            return CompletableFuture.completedFuture(List.copyOf(texts));
        }
        JsonObject body = new JsonObject();
        JsonArray q = new JsonArray();
        batch.sentLines().forEach(q::add);
        body.add("q", q);
        body.addProperty("source", sourceLang == null || sourceLang.isBlank() ? "auto" : sourceLang);
        body.addProperty("target", targetLang);
        body.addProperty("format", "text");
        if (apiKey != null) {
            body.addProperty("api_key", apiKey);
        }
        URI uri = URI.create(baseUrl + "/translate");
        int expected = batch.lineCount();
        return ProviderSupport.execute(transport, HttpTransport.Request.postJson(uri, body.toString()),
                response -> batch.fromLines(parse(response, expected)));
    }

    static List<String> parse(HttpTransport.Response response, int expected) throws TranslationException {
        JsonElement root = null;
        try {
            root = JsonParser.parseString(response.body());
        } catch (RuntimeException e) {
            if (response.isSuccess()) {
                throw new TranslationException(Kind.BAD_RESPONSE, "LibreTranslate response is not JSON", e);
            }
        }
        String error = root != null && root.isJsonObject() && root.getAsJsonObject().has("error")
                ? root.getAsJsonObject().get("error").getAsString() : null;
        if (!response.isSuccess()) {
            if (response.status() == 429) {
                throw new TranslationException(Kind.RATE_LIMITED, "LibreTranslate HTTP 429");
            }
            if (response.status() == 400 && error != null
                    && error.toLowerCase(Locale.ROOT).contains("not supported")) {
                throw new TranslationException(Kind.UNSUPPORTED_LANGUAGE, "LibreTranslate: " + error);
            }
            if (response.status() == 400) {
                throw new TranslationException(Kind.BAD_RESPONSE, "LibreTranslate HTTP 400"
                        + (error != null ? ": " + error : ""));
            }
            // 403 (bad/missing key), 5xx, 404...
            throw new TranslationException(Kind.UNAVAILABLE, "LibreTranslate HTTP " + response.status()
                    + (error != null ? ": " + error : ProviderSupport.snippet(response.body())));
        }
        if (root == null || !root.isJsonObject()) {
            throw new TranslationException(Kind.BAD_RESPONSE, "Unexpected LibreTranslate response");
        }
        JsonElement t = root.getAsJsonObject().get("translatedText");
        List<String> out = new ArrayList<>();
        if (t != null && t.isJsonArray()) {
            for (JsonElement e : t.getAsJsonArray()) {
                out.add(e.isJsonPrimitive() ? e.getAsString() : null);
            }
        } else if (t != null && t.isJsonPrimitive()) {
            out.add(t.getAsString());
        } else {
            throw new TranslationException(Kind.BAD_RESPONSE, "LibreTranslate response has no translatedText");
        }
        if (out.size() != expected) {
            throw new TranslationException(Kind.BAD_RESPONSE,
                    "LibreTranslate returned " + out.size() + " texts, expected " + expected);
        }
        return out;
    }
}
