package com.livingdocs.document.client;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class InternalJsonHttp {
    private static final int MAX_RESPONSE_BYTES = 262144;
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    private InternalJsonHttp() {}

    static HttpResponse<byte[]> post(URI uri, String authorization, String assertion, String json,
            String correlationId, Duration timeout) throws InterruptedException, ExecutionException, TimeoutException {
        var request = HttpRequest.newBuilder(uri).timeout(timeout)
                .header("Authorization", authorization).header("Accept", "application/json, application/problem+json")
                .header("Content-Type", "application/json").header("Cache-Control", "no-store")
                .POST(HttpRequest.BodyPublishers.ofString(json));
        if (correlationId != null) request.header("X-Correlation-ID", correlationId);
        if (assertion != null) request.header("X-LD-Service-Assertion", "Bearer " + assertion);

        var pending = HTTP.sendAsync(request.build(), ignored -> new LimitedBodySubscriber());
        try {
            return pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException | TimeoutException ex) {
            pending.cancel(true);
            throw ex;
        }
    }

    static boolean hasMediaType(HttpResponse<?> response, String type) {
        return response.headers().firstValue("Content-Type").orElse("")
                .split(";", 2)[0].trim().equalsIgnoreCase(type);
    }

    private static final class LimitedBodySubscriber implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> body = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private Flow.Subscription subscription;

        @Override public CompletionStage<byte[]> getBody() { return body; }

        @Override public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(1);
        }

        @Override public void onNext(List<ByteBuffer> buffers) {
            for (var buffer : buffers) {
                if (buffer.remaining() > MAX_RESPONSE_BYTES - bytes.size()) {
                    subscription.cancel();
                    body.completeExceptionally(new IOException("Internal response exceeds the size limit."));
                    return;
                }
                byte[] chunk = new byte[buffer.remaining()];
                buffer.get(chunk);
                bytes.writeBytes(chunk);
            }
            subscription.request(1);
        }

        @Override public void onError(Throwable error) { body.completeExceptionally(error); }
        @Override public void onComplete() { body.complete(bytes.toByteArray()); }
    }
}
