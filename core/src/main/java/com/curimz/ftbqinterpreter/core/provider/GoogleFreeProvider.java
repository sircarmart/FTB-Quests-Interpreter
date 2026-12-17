package com.curimz.ftbqinterpreter.core.provider;

import com.curimz.ftbqinterpreter.core.provider.TranslationException.Kind;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Google Translate's keyless {@code client=gtx} endpoint (unofficial). Several texts are batched into one POST,
 * one per line; Google preserves line breaks, and a line-count mismatch is reported as
 * {@link Kind#BAD_RESPONSE} so the caller can retry the texts individually.
 */
public final class GoogleFreeProvider implements TranslationProvider {

    public static final String ID = "google_free";
    public static final String DEFAULT_ENDPOINT = "https://translate.googleapis.com/translate_a/single";
    /** Conservative bound for the form-encoded POST body (Google rejects ~5000+ characters of {@code q}). */
    public static final int MAX_CHARS = 4500;

    private final HttpTransport transport;
    private final String endpoint;

    public GoogleFreeProvider(HttpTransport transport) {
        this(transport, DEFAULT_ENDPOINT);
    }

    public GoogleFreeProvider(HttpTransport transport, String endpoint) {
        this.transport = transport;
        this.endpoint = endpoint;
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
        String src = sourceLang == null || sourceLang.isBlank() ? "auto" : sourceLang;
        URI uri = URI.create(endpoint + "?client=gtx&dt=t"
                + "&sl=" + ProviderSupport.urlEncode(src)
                + "&tl=" + ProviderSupport.urlEncode(targetLang));
        String body = ProviderSupport.formBody(Map.of("q", batch.joined()));
        return ProviderSupport.execute(transport, HttpTransport.Request.postForm(uri, body),
                response -> batch.split(parse(response)));
    }

    /** Concatenates the {@code [0][i][0]} sentence pieces of a gtx response. */
    static String parse(HttpTransport.Response response) throws TranslationException {
        ProviderSupport.checkStatus(response);
        JsonElement root = JsonParser.parseString(response.body());
        if (!root.isJsonArray() || root.getAsJsonArray().isEmpty()) {
            throw new TranslationException(Kind.BAD_RESPONSE, "Unexpected gtx response" + ProviderSupport.snippet(
                    response.body()));
        }
        JsonElement first = root.getAsJsonArray().get(0);
        if (first.isJsonNull()) {
            return "";
        }
        if (!first.isJsonArray()) {
            throw new TranslationException(Kind.BAD_RESPONSE, "Unexpected gtx response" + ProviderSupport.snippet(
                    response.body()));
        }
        JsonArray sentences = first.getAsJsonArray();
        StringBuilder sb = new StringBuilder();
        for (JsonElement sentence : sentences) {
            if (!sentence.isJsonArray() || sentence.getAsJsonArray().isEmpty()) {
                continue;
            }
            JsonElement piece = sentence.getAsJsonArray().get(0);
            if (piece != null && piece.isJsonPrimitive()) {
                sb.append(piece.getAsString());
            }
        }
        return sb.toString();
    }
}
