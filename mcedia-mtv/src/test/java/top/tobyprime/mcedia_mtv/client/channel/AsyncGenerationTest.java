package top.tobyprime.mcedia_mtv.client.channel;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AsyncGenerationTest {
    /** Collects work posted to the "client thread" so the test decides when it runs. */
    private static final class QueueExecutor implements java.util.concurrent.Executor {
        final ArrayDeque<Runnable> queue = new ArrayDeque<>();

        @Override
        public void execute(Runnable command) {
            queue.add(command);
        }

        void drain() {
            while (!queue.isEmpty()) {
                queue.poll().run();
            }
        }
    }

    @Test
    void completionIsMarshalledToTheOwnerThread() {
        var owner = new QueueExecutor();
        var loads = new AsyncGeneration(owner);
        var applied = new ArrayList<String>();
        var future = new CompletableFuture<String>();

        future.whenComplete(loads.deliver(loads.next(), (value, error) -> applied.add(value)));
        future.complete("media");

        assertTrue(applied.isEmpty(), "must not run on the completing thread");
        owner.drain();
        assertEquals(List.of("media"), applied);
    }

    @Test
    void supersededLoadIsDropped() {
        var owner = new QueueExecutor();
        var loads = new AsyncGeneration(owner);
        var applied = new ArrayList<String>();
        var first = new CompletableFuture<String>();
        var second = new CompletableFuture<String>();

        first.whenComplete(loads.deliver(loads.next(), (value, error) -> applied.add(value)));
        second.whenComplete(loads.deliver(loads.next(), (value, error) -> applied.add(value)));
        first.complete("old");
        second.complete("new");
        owner.drain();

        assertEquals(List.of("new"), applied);
    }

    @Test
    void stopBetweenCompletionAndDeliveryDropsTheCallback() {
        var owner = new QueueExecutor();
        var loads = new AsyncGeneration(owner);
        var applied = new ArrayList<String>();
        var future = new CompletableFuture<String>();
        future.whenComplete(loads.deliver(loads.next(), (value, error) -> applied.add(value)));

        future.complete("media");
        loads.invalidate();
        owner.drain();

        assertTrue(applied.isEmpty());
    }

    @Test
    void destroyedOwnerRejectsLateSuccessAndFailure() {
        var owner = new QueueExecutor();
        var loads = new AsyncGeneration(owner);
        var applied = new ArrayList<String>();
        var ok = new CompletableFuture<String>();
        var failed = new CompletableFuture<String>();
        long generation = loads.next();
        ok.whenComplete(loads.deliver(generation, (value, error) -> applied.add("ok")));
        failed.whenComplete(loads.deliver(generation, (value, error) -> applied.add("failed")));

        loads.destroy();
        ok.complete("media");
        failed.completeExceptionally(new IllegalStateException("boom"));
        owner.drain();

        assertTrue(applied.isEmpty());
        assertTrue(loads.isDestroyed());
    }
}
