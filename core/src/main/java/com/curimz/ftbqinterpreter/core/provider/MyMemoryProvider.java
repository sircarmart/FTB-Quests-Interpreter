package com.curimz.ftbqinterpreter.core.provider;

import com.curimz.ftbqinterpreter.core.provider.TranslationException.Kind;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * MyMemory ({@code api.mymemory.translated.net}). Small anonymous daily quota; an optional contact e-mail
 * ({@code de=}) raises it. Does not support {@code auto} as source language, so {@code auto} is replaced with a
 * configured fallback (default {@code en}). Texts are batched one per line; the {@code q} limit is 500 bytes.
 */
public final class MyMemoryProvider implements TranslationProvider {

    public static final String ID = "mymemory";
    public static final String DEFAULT_ENDPOINT = "https://api.mymemory.translated.net/get";
    /** MyMemory rejects {@code q} over 500 bytes; leave headroom for multi-byte characters. */
    public static final int MAX_CHARS = 450;

    private final HttpTransport transport;
    private final String endpoint;
    private final String email;
    private final String autoSourceFallback;

    public MyMemoryProvider(HttpTransport transport) {
        this(transport, null, "en");
    }

    /**
     * @param email              optional contact e-mail sent as {@code de=} to raise the quota (only if the user
     *                           configured one); null or blank to omit
     * @param autoSourceFallback source language used when the caller asks for {@code auto}
     */
    public MyMemoryProvider(HttpTransport transport, String email, String autoSourceFallback) {
        this(transport, DEFAULT_ENDPOINT, email, autoSourceFallback);
    }

    public MyMemoryProvider(HttpTransport transport, String endpoint, String email, String autoSourceFallback) {
        this.transport = transport;
        this.endpoint = endpoint;
        this.email = email == null || email.isBlank() ? null : email.trim();
        this.autoSourceFallback = autoSourceFallback == null || autoSourceFallback.isBlank()
                || "auto".equals(autoSourceFallback) ? "en" : autoSourceFallback;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public boolean supports(String targetLang) {
        return targetLang != null && !targetLang.isBlank() && !"auto".equals(targetLang);
    }

    @Override
    public int maxCharsPerRequest() {
        return MAX_CHARS;
    }

    @Override
    public CompletableFuture<List<String>> translate(List<String> texts, String sourceLang, String targetLang) {
        LineBatch batch = LineBatch.of(texts);
        if (batch.isEmpty()) {
            return CompletableFuture.completedFuture(List.copyOf(texts));
        }
        String src = sourceLang == null || sourceLang.isBlank() || "auto".equals(sourceLang)
                ? autoSourceFallback : sourceLang;
        StringBuilder url = new StringBuilder(endpoint)
                .append("?q=").append(ProviderSupport.urlEncode(batch.joined()))
                .append("&langpair=").append(ProviderSupport.urlEncode(src + "|" + targetLang));
        if (email != null) {
            url.append("&de=").append(ProviderSupport.urlEncode(email));
        }
        return ProviderSupport.execute(transport, HttpTransport.Request.get(URI.create(url.toString())),
                response -> batch.split(parse(response)));
    }

    static String parse(HttpTransport.Response response) throws TranslationException {
        if (response.status() == 429) {
            throw new TranslationException(Kind.RATE_LIMITED, "MyMemory HTTP 429");
        }
        ProviderSupport.checkStatus(response);
        JsonElement root = JsonParser.parseString(response.body());
        if (!root.isJsonObject()) {
            throw new TranslationException(Kind.BAD_RESPONSE, "Unexpected MyMemory response");
        }
        JsonObject obj = root.getAsJsonObject();
        int status = readStatus(obj.get("responseStatus"));
        String details = stringOrEmpty(obj.get("responseDetails"));
        String translated = null;
        JsonElement data = obj.get("responseData");
        if (data != null && data.isJsonObject()) {
            JsonElement t = data.getAsJsonObject().get("translatedText");
            if (t != null && t.isJsonPrimitive()) {
                translated = t.getAsString();
            }
        }
        boolean quotaFinished = obj.has("quotaFinished") && obj.get("quotaFinished").isJsonPrimitive()
                && obj.get("quotaFinished").getAsBoolean();
        String upperText = (details + " " + (translated == null ? "" : translated)).toUpperCase(Locale.ROOT);
        if (quotaFinished || status == 429 || upperText.contains("MYMEMORY WARNING")
                || upperText.contains("USED ALL AVAILABLE FREE TRANSLATIONS")) {
            throw new TranslationException(Kind.RATE_LIMITED, "MyMemory quota exceeded" + ProviderSupport.snippet(
                    details));
        }
        if (status != 200) {
            if (upperText.contains("INVALID") && upperText.contains("LANGUAGE")) {
                throw new TranslationException(Kind.UNSUPPORTED_LANGUAGE, "MyMemory: " + details);
            }
            if (upperText.contains("QUERY LENGTH LIMIT")) {
                throw new TranslationException(Kind.BAD_RESPONSE, "MyMemory: " + details);
            }
            if (status == 403) {
                throw new TranslationException(Kind.RATE_LIMITED, "MyMemory 403" + ProviderSupport.snippet(details));
            }
            if (status >= 500 || status <= 0) {
                throw new TranslationException(Kind.UNAVAILABLE, "MyMemory status " + status
                        + ProviderSupport.snippet(details));
            }
            throw new TranslationException(Kind.BAD_RESPONSE, "MyMemory status " + status
                    + ProviderSupport.snippet(details));
        }
        if (translated == null) {
            throw new TranslationException(Kind.BAD_RESPONSE, "MyMemory response has no translatedText");
        }
        return translated;
    }

    private static int readStatus(JsonElement e) {
        if (e == null || !e.isJsonPrimitive()) {
            return -1;
        }
        try {
            return Integer.parseInt(e.getAsString().trim());
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private static String stringOrEmpty(JsonElement e) {
        return e != null && e.isJsonPrimitive() ? e.getAsString() : "";
    }
}
