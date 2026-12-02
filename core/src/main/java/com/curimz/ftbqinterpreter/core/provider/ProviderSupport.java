package com.curimz.ftbqinterpreter.core.provider;

import com.curimz.ftbqinterpreter.core.provider.TranslationException.Kind;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.StringJoiner;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

/** Shared helpers for the HTTP providers: request execution and error mapping. */
final class ProviderSupport {

    /** Parses a response (of any status) into a result, or throws a classified failure. */
    @FunctionalInterface
    interface ResponseParser<T> {
        T parse(HttpTransport.Response response) throws TranslationException;
    }

    private ProviderSupport() {
    }

    /**
     * Sends {@code request} and parses the response. The returned future completes exceptionally with a
     * {@link TranslationException} (never wrapped) on any failure.
     */
    static <T> CompletableFuture<T> execute(HttpTransport transport, HttpTransport.Request request,
            ResponseParser<T> parser) {
        CompletableFuture<T> out = new CompletableFuture<>();
        CompletableFuture<HttpTransport.Response> sent;
        try {
            sent = transport.send(request);
        } catch (RuntimeException e) {
            out.completeExceptionally(fromThrowable(e));
            return out;
        }
        sent.whenComplete((response, error) -> {
            if (error != null) {
                out.completeExceptionally(fromThrowable(error));
                return;
            }
            try {
                out.complete(parser.parse(response));
            } catch (TranslationException e) {
                out.completeExceptionally(e);
            } catch (RuntimeException e) {
                // JSON shape surprises (ClassCastException, IllegalStateException, JsonParseException...)
                out.completeExceptionally(new TranslationException(Kind.BAD_RESPONSE,
                        "Unexpected response: " + e, e));
            }
        });
        return out;
    }

    /** Throws the classified failure for a non-2xx response; does nothing for 2xx. */
    static void checkStatus(HttpTransport.Response response) throws TranslationException {
        if (!response.isSuccess()) {
            throw fromStatus(response.status(), response.body());
        }
    }

    /** 429 → RATE_LIMITED; 5xx, 403 (blocked / bot challenge), 404 and anything else → UNAVAILABLE; 400 → BAD_RESPONSE. */
    static TranslationException fromStatus(int status, String body) {
        String msg = "HTTP " + status + snippet(body);
        if (status == 429) {
            return new TranslationException(Kind.RATE_LIMITED, msg);
        }
        if (status == 400 || status == 413 || status == 414) {
            return new TranslationException(Kind.BAD_RESPONSE, msg);
        }
        return new TranslationException(Kind.UNAVAILABLE, msg);
    }

    /** Maps a transport/async failure: IO and timeouts → UNAVAILABLE; TranslationException is unwrapped. */
    static TranslationException fromThrowable(Throwable t) {
        Throwable cause = unwrap(t);
        if (cause instanceof TranslationException te) {
            return te;
        }
        if (cause instanceof IOException || cause instanceof TimeoutException) {
            return new TranslationException(Kind.UNAVAILABLE, "Network error: " + cause, cause);
        }
        if (cause instanceof CancellationException) {
            return new TranslationException(Kind.UNAVAILABLE, "Request cancelled", cause);
        }
        return new TranslationException(Kind.UNAVAILABLE, "Request failed: " + cause, cause);
    }

    static Throwable unwrap(Throwable t) {
        Throwable cur = t;
        while ((cur instanceof CompletionException || cur instanceof ExecutionException) && cur.getCause() != null) {
            cur = cur.getCause();
        }
        return cur;
    }

    static String urlEncode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** Encodes one URL path segment (spaces as {@code %20}, slashes escaped). */
    static String encodePathSegment(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    static String formBody(Map<String, String> fields) {
        StringJoiner j = new StringJoiner("&");
        for (Map.Entry<String, String> e : fields.entrySet()) {
            j.add(urlEncode(e.getKey()) + "=" + urlEncode(e.getValue()));
        }
        return j.toString();
    }

    static String stripTrailingSlash(String url) {
        String u = url.trim();
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        return u;
    }

    static String snippet(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        String b = body.strip().replaceAll("\\s+", " ");
        return ": " + (b.length() > 160 ? b.substring(0, 160) + "..." : b);
    }
}
