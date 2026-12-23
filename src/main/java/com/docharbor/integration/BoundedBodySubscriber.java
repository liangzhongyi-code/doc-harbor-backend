package com.docharbor.integration;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpResponse.BodySubscriber;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

final class BoundedBodySubscriber implements BodySubscriber<byte[]> {
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final CompletableFuture<byte[]> completion = new CompletableFuture<>();
    private final int limit;
    private Flow.Subscription subscription;
    BoundedBodySubscriber(int limit) { if (limit <= 0) throw new IllegalArgumentException("response-limit"); this.limit = limit; }
    public CompletionStage<byte[]> getBody() { return completion; }
    public void onSubscribe(Flow.Subscription subscription) {
        if (this.subscription != null) { subscription.cancel(); return; }
        this.subscription = subscription; subscription.request(1);
    }
    public void onNext(List<ByteBuffer> chunks) {
        if (completion.isDone()) return;
        for (ByteBuffer chunk : chunks) {
            if (chunk.remaining() > limit - bytes.size()) {
                subscription.cancel(); completion.completeExceptionally(new IOException("response-too-large")); return;
            }
            byte[] block = new byte[chunk.remaining()]; chunk.get(block); bytes.writeBytes(block);
        }
        subscription.request(1);
    }
    public void onError(Throwable failure) { completion.completeExceptionally(failure); }
    public void onComplete() { completion.complete(bytes.toByteArray()); }
}
