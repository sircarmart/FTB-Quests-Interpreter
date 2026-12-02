package com.curimz.ftbqinterpreter.core.provider;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** Scripted {@link HttpTransport}: no network. Records every request. */
final class FakeTransport implements HttpTransport {

    final List<Request> requests = new ArrayList<>();
    private final Deque<Function<Request, CompletableFuture<Response>>> script = new ArrayDeque<>();
    private Function<Request, CompletableFuture<Response>> fallback =
            r -> CompletableFuture.failedFuture(new AssertionError("unexpected request " + r.uri()));

    FakeTransport respond(int status, String body) {
        script.add(r -> CompletableFuture.completedFuture(new Response(status, body)));
        return this;
    }

    FakeTransport fail(Throwable t) {
        script.add(r -> CompletableFuture.failedFuture(t));
        return this;
    }

    FakeTransport otherwise(Function<Request, CompletableFuture<Response>> handler) {
        this.fallback = handler;
        return this;
    }

    @Override
    public synchronized CompletableFuture<Response> send(Request request) {
        requests.add(request);
        Function<Request, CompletableFuture<Response>> next = script.poll();
        return (next != null ? next : fallback).apply(request);
    }

    Request last() {
        return requests.get(requests.size() - 1);
    }

    static Map<String, String> query(String rawQuery) {
        Map<String, String> out = new HashMap<>();
        if (rawQuery == null) {
            return out;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            out.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return out;
    }

    static <T> T await(CompletableFuture<T> f) throws Exception {
        return f.get(5, TimeUnit.SECONDS);
    }

    static TranslationException failure(CompletableFuture<?> f) {
        ExecutionException e = assertThrows(ExecutionException.class, () -> f.get(5, TimeUnit.SECONDS));
        return assertInstanceOf(TranslationException.class, e.getCause());
    }
}
