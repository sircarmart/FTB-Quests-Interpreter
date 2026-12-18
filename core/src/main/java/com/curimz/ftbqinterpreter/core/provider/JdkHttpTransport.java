package com.curimz.ftbqinterpreter.core.provider;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * {@link HttpTransport} backed by {@link java.net.http.HttpClient}. Connect timeout 5 s, request timeout 15 s.
 * Sends only a generic User-Agent; no cookies, no personal data.
 */
public final class JdkHttpTransport implements HttpTransport {

    public static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    public static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);

    private final HttpClient client;
    private final String userAgent;
    private final Duration requestTimeout;

    /** @param modVersion version appended to the User-Agent, e.g. {@code "0.1.0"} */
    public JdkHttpTransport(String modVersion) {
        this(modVersion, CONNECT_TIMEOUT, REQUEST_TIMEOUT);
    }

    public JdkHttpTransport(String modVersion, Duration connectTimeout, Duration requestTimeout) {
        this.userAgent = userAgent(modVersion);
        this.requestTimeout = requestTimeout;
        // HTTP/1.1 on purpose: Google's keyless endpoint intermittently answers a whole HTTP/2 connection with
        // 429 "Sorry..." pages (and the client keeps reusing that connection), while HTTP/1.1 requests go through.
        this.client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    /** The User-Agent sent with every request: {@code FTBQuestsInterpreter/<version>}. */
    public static String userAgent(String modVersion) {
        String v = modVersion == null || modVersion.isBlank() ? "dev" : modVersion.trim();
        return "FTBQuestsInterpreter/" + v;
    }

    @Override
    public CompletableFuture<Response> send(Request request) {
        HttpRequest.Builder b = HttpRequest.newBuilder(request.uri())
                .timeout(requestTimeout)
                .header("User-Agent", userAgent);
        for (Map.Entry<String, String> h : request.headers().entrySet()) {
            b.header(h.getKey(), h.getValue());
        }
        if (request.body() == null) {
            b.method(request.method(), HttpRequest.BodyPublishers.noBody());
        } else {
            b.method(request.method(), HttpRequest.BodyPublishers.ofString(request.body(), StandardCharsets.UTF_8));
        }
        try {
            return client.sendAsync(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                    .thenApply(r -> new Response(r.statusCode(), r.body()));
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }
}
