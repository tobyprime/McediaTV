package top.tobyprime.mcedia_mtv.client.channel;

import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;

/**
 * Tags asynchronous work with a generation so late completions can be dropped.
 *
 * <p>Every new request {@link #next() starts} a generation; anything that makes
 * outstanding work obsolete (a newer request, stop, destroy) {@link #invalidate()
 * invalidates} it. Completions are marshalled to the owner's thread and applied
 * only if their generation is still current and the owner is not destroyed, so
 * owner state is only ever touched on that one thread.
 */
public final class AsyncGeneration {
    private final Executor ownerThread;
    private volatile long current;
    private volatile boolean destroyed;

    public AsyncGeneration(Executor ownerThread) {
        this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
    }

    /** Starts a new generation, superseding all outstanding work. */
    public long next() {
        return ++current;
    }

    /** Makes all outstanding work stale without starting new work. */
    public void invalidate() {
        current++;
    }

    /** Permanently rejects every outstanding and future completion. */
    public void destroy() {
        destroyed = true;
        current++;
    }

    public boolean isDestroyed() {
        return destroyed;
    }

    public boolean isCurrent(long generation) {
        return !destroyed && generation == current;
    }

    /**
     * Wraps a completion callback: it runs on the owner thread, and only when
     * {@code generation} is still current at that point.
     */
    public <T> BiConsumer<T, Throwable> deliver(long generation, BiConsumer<T, Throwable> callback) {
        Objects.requireNonNull(callback, "callback");
        return (value, error) -> {
            if (!isCurrent(generation)) {
                return;
            }
            ownerThread.execute(() -> {
                if (isCurrent(generation)) {
                    callback.accept(value, error);
                }
            });
        };
    }
}
