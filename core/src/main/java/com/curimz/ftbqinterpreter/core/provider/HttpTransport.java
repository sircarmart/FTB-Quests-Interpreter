package com.curimz.ftbqinterpreter.core.provider;

import java.net.URI;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * Minimal asynchronous HTTP abstraction used by the providers, so tests can substitute a fake with no network.
 * The production implementation is {@link JdkHttpTransport}.
 */
public interface HttpTransport {

    /**
     * Sends {@code request}. The future completes with any HTTP status (non-2xx is not an error at this level)
     * or exceptionally with an {@link java.io.IOException} / {@link java.net.http.HttpTimeoutException}.
     */
    CompletableFuture<Response> send(Request request);

    /** An HTTP request. {@code body} is null for GET. */
    record Request(String method, URI uri, Map<String, String> headers, String body) {

        public Request {
            Objects.requireNonNull(method, "method");
            Objects.requireNonNull(uri, "uri");
            headers = headers == null ? Map.of() : Map.copyOf(headers);
        }

        public static Request get(URI uri) {
            return new Request("GET", uri, Map.of("Accept", "application/json"), null);
        }

        public static Request postForm(URI uri, String formBody) {
            return new Request("POST", uri,
                    Map.of("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8",
                            "Accept", "application/json"),
                    formBody);
        }

        public static Request postJson(URI uri, String jsonBody) {
            return new Request("POST", uri,
                    Map.of("Content-Type", "application/json", "Accept", "application/json"), jsonBody);
        }
    }

    /** An HTTP response with its body decoded as UTF-8. */
    record Response(int status, String body) {

        public Response {
            body = body == null ? "" : body;
        }

        public boolean isSuccess() {
            return status >= 200 && status < 300;
        }
    }
}
