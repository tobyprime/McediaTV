package top.tobyprime.mcedia_mtv.client.channel;

import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * One consumer's reference on a shared, reference-counted channel session.
 *
 * <p>The invariant that keeps several screens on the same channel safe is that
 * a consumer gives back <em>exactly</em> the references it holds: it detaches
 * only while it owns a session. A screen that was powered off (or never got a
 * session) and is then unloaded must not detach again, otherwise it would
 * decrement the count owned by another screen and stop its playback.
 *
 * @param <S> session type handed out by the {@link Binder}
 */
public final class ChannelAttachment<S> {
    private final Binder<S> binder;
    private final Listener<S> listener;
    private @Nullable String channelId;
    private @Nullable S session;
    private boolean powered = true;

    public ChannelAttachment(Binder<S> binder, Listener<S> listener) {
        this.binder = Objects.requireNonNull(binder, "binder");
        this.listener = Objects.requireNonNull(listener, "listener");
    }

    /**
     * Moves this consumer to the desired power/channel state.
     *
     * @return true when the binding changed
     */
    public boolean sync(boolean desiredPowered, @Nullable String desiredChannelId) {
        if (!desiredPowered) {
            boolean changed = powered || !Objects.equals(channelId, desiredChannelId);
            if (session != null) {
                var released = session;
                session = null;
                listener.beforeRelease(released);
                binder.detachForPowerOff(channelId);
                listener.afterPowerOff();
            }
            powered = false;
            channelId = desiredChannelId;
            return changed;
        }

        boolean wasPowered = powered;
        powered = true;
        if (wasPowered && Objects.equals(channelId, desiredChannelId)) {
            return false;
        }
        releaseSession();
        channelId = desiredChannelId;
        if (desiredChannelId != null && !desiredChannelId.isBlank()) {
            session = binder.attach(desiredChannelId);
            if (session != null) {
                listener.afterAttach(session);
            }
        }
        return true;
    }

    /** Gives back the held reference, if any, and resets to the initial state. */
    public void release() {
        releaseSession();
        channelId = null;
        powered = true;
    }

    private void releaseSession() {
        if (session == null) {
            return;
        }
        var released = session;
        session = null;
        listener.beforeRelease(released);
        binder.detach(channelId);
    }

    public @Nullable String channelId() {
        return channelId;
    }

    public @Nullable S session() {
        return session;
    }

    public boolean powered() {
        return powered;
    }

    public interface Binder<S> {
        /** Takes one reference; may return null when the channel cannot be attached. */
        @Nullable S attach(String channelId);

        /** Gives one reference back. */
        void detach(String channelId);

        /** Gives one reference back because the consumer was powered off. */
        void detachForPowerOff(String channelId);
    }

    public interface Listener<S> {
        /** The consumer is about to give {@code session} back; detach its outputs now. */
        default void beforeRelease(S session) {
        }

        /** A new session is held; attach outputs to it. */
        default void afterAttach(S session) {
        }

        /** The consumer just lost its session because it was powered off. */
        default void afterPowerOff() {
        }
    }
}
