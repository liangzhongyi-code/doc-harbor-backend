package com.docharbor.integration;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.Flow;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BoundedBodySubscriberTest {
    private static final class Subscription implements Flow.Subscription {
        boolean cancelled;
        public void request(long n) { }
        public void cancel() { cancelled = true; }
    }
    @Test
    void actualStreamingBytesCancelBeforeUnboundedBodyAllocation() {
        var body = new BoundedBodySubscriber(4);
        var subscription = new Subscription(); body.onSubscribe(subscription);
        body.onNext(List.of(ByteBuffer.wrap(new byte[3]), ByteBuffer.wrap(new byte[2])));
        body.onComplete();
        assertTrue(subscription.cancelled);
        assertThrows(CompletionException.class, () -> body.getBody().toCompletableFuture().join());
    }
    @Test
    void exactBoundaryIsAccepted() {
        var body = new BoundedBodySubscriber(4); body.onSubscribe(new Subscription());
        body.onNext(List.of(ByteBuffer.wrap(new byte[]{1,2}), ByteBuffer.wrap(new byte[]{3,4}))); body.onComplete();
        assertArrayEquals(new byte[]{1,2,3,4}, body.getBody().toCompletableFuture().join());
    }
}
