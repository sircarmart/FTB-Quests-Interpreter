package com.curimz.ftbqinterpreter.core.provider;

import com.curimz.ftbqinterpreter.core.provider.TranslationException.Kind;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lingva Translate (a Google Translate front-end) via a configurable list of public instances:
 * {@code GET {base}/api/v1/{src}/{tgt}/{text}} → {@code {"translation": "..."}}. Texts are batched one per line.
 * On RATE_LIMITED / UNAVAILABLE the next instance is tried; the last instance that worked is tried first next time.
 */
public final class LingvaProvider implements TranslationProvider {

    public static final String ID = "lingva";
    /** Public instances; these come and go, so the list is user-configurable. */
    public static final List<String> DEFAULT_INSTANCES = List.of(
            "https://lingva.ml",
            "https://lingva.lunar.icu",
            "https://translate.plausibility.cloud",
            "https://lingva.garudalinux.org");
    /** Text goes in the URL path, so keep requests short (percent-encoding can triple the length). */
    public static final int MAX_CHARS = 1000;
    /** Upper bound on instances tried for one call, so a single call cannot take minutes. */
    public static final int MAX_INSTANCES_PER_CALL = 3;

    private final HttpTransport transport;
    private final List<String> instances;
    private final AtomicInteger preferred = new AtomicInteger();

    public LingvaProvider(HttpTransport transport) {
        this(transport, DEFAULT_INSTANCES);
    }

    public LingvaProvider(HttpTransport transport, List<String> instances) {
        this.transport = transport;
        List<String> clean = new ArrayList<>();
        if (instances != null) {
            for (String s : instances) {
                if (s != null && !s.isBlank()) {
                    clean.add(ProviderSupport.stripTrailingSlash(s));
                }
            }
        }
        this.instances = List.copyOf(clean);
    }

    public List<String> instances() {
        return instances;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public boolean supports(String targetLang) {
        return !instances.isEmpty() && targetLang != null && !targetLang.isBlank() && !"auto".equals(targetLang);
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
        if (instances.isEmpty()) {
            return CompletableFuture.failedFuture(
                    new TranslationException(Kind.UNAVAILABLE, "No Lingva instances configured"));
        }
        String src = sourceLang == null || sourceLang.isBlank() ? "auto" : sourceLang;
        String path = "/api/v1/" + ProviderSupport.encodePathSegment(src) + "/"
                + ProviderSupport.encodePathSegment(targetLang) + "/"
                + ProviderSupport.encodePathSegment(batch.joined());
        int start = Math.floorMod(preferred.get(), instances.size());
        int attempts = Math.min(instances.size(), MAX_INSTANCES_PER_CALL);
        CompletableFuture<List<String>> out = new CompletableFuture<>();
        attempt(batch, path, start, 0, attempts, out);
        return out;
    }

    private void attempt(LineBatch batch, String path, int start, int tried, int attempts,
            CompletableFuture<List<String>> out) {
        int index = (start + tried) % instances.size();
        URI uri = URI.create(instances.get(index) + path);
        ProviderSupport.execute(transport, HttpTransport.Request.get(uri), response -> batch.split(parse(response)))
                .whenComplete((result, error) -> {
                    if (error == null) {
                        preferred.set(index);
                        out.complete(result);
                        return;
                    }
                    TranslationException te = ProviderSupport.fromThrowable(error);
                    boolean instanceProblem = te.kind() == Kind.UNAVAILABLE || te.kind() == Kind.RATE_LIMITED;
                    if (instanceProblem && tried + 1 < attempts) {
                        preferred.set(index + 1);
                        attempt(batch, path, start, tried + 1, attempts, out);
                    } else {
                        out.completeExceptionally(te);
                    }
                });
    }

    static String parse(HttpTransport.Response response) throws TranslationException {
        String error = null;
        JsonElement root = null;
        try {
            root = JsonParser.parseString(response.body());
        } catch (RuntimeException e) {
            if (response.isSuccess()) {
                throw new TranslationException(Kind.BAD_RESPONSE, "Lingva response is not JSON", e);
            }
        }
        if (root != null && root.isJsonObject() && root.getAsJsonObject().has("error")) {
            error = root.getAsJsonObject().get("error").getAsString();
        }
        if (!response.isSuccess()) {
            // Lingva reports most upstream problems as 4xx/5xx; treat them as "try another instance".
            if (response.status() == 429) {
                throw new TranslationException(Kind.RATE_LIMITED, "Lingva HTTP 429");
            }
            throw new TranslationException(Kind.UNAVAILABLE, "Lingva HTTP " + response.status()
                    + (error != null ? ": " + error : ProviderSupport.snippet(response.body())));
        }
        if (root == null || !root.isJsonObject()) {
            throw new TranslationException(Kind.BAD_RESPONSE, "Unexpected Lingva response");
        }
        JsonObject obj = root.getAsJsonObject();
        if (error != null) {
            throw new TranslationException(Kind.UNAVAILABLE, "Lingva error: " + error);
        }
        JsonElement translation = obj.get("translation");
        if (translation == null || !translation.isJsonPrimitive()) {
            throw new TranslationException(Kind.BAD_RESPONSE, "Lingva response has no translation");
        }
        return translation.getAsString();
    }
}
