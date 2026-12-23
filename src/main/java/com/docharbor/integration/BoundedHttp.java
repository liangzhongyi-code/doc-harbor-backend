package com.docharbor.integration;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * 可信部署目的地的有界 HTTP 呼叫；不跟隨重新導向，回應本文受總時間及 bytes 限制。
 */
public final class BoundedHttp {
    public record Response(int status, byte[] body, String retryAfter) {}
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public Response send(HttpRequest request, int maxResponseBytes, Duration timeout) throws Exception {
        var future = client.sendAsync(request, information -> new BoundedBodySubscriber(maxResponseBytes));
        try {
            HttpResponse<byte[]> response = future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            return new Response(response.statusCode(), response.body(), response.headers().firstValue("Retry-After").orElse(""));
        } catch (Exception exception) {
            future.cancel(true);
            if (exception instanceof InterruptedException) Thread.currentThread().interrupt();
            throw exception;
        }
    }
}
