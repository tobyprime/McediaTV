package top.tobyprime.mcedia_mtv.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

/**
 * Public, dependency-free extension points that let other client mods arbitrate
 * input and rendering with the MTV world UI (for example a free camera, a photo
 * mode or a modal overlay that must not click through to a TV).
 *
 * <p>Suppressors are polled on the client thread from the input tick, the
 * vanilla attack entry and the world render pass, so they must be cheap and
 * must not block. When no suppressor is registered every query is a single
 * empty-list check. A suppressor that throws is treated as "not suppressing"
 * (and logged) so one broken integration cannot disable MTV for everyone.
 */
public final class MtvClientHooks {
    private static final Logger LOGGER = LoggerFactory.getLogger(MtvClientHooks.class);
    private static final List<BooleanSupplier> INPUT_SUPPRESSORS = new CopyOnWriteArrayList<>();
    private static final List<BooleanSupplier> WORLD_UI_RENDER_SUPPRESSORS = new CopyOnWriteArrayList<>();

    private MtvClientHooks() {
    }

    /**
     * Registers a predicate that, while it returns {@code true}, makes MTV skip
     * world-UI raycasts and never consume a left click.
     *
     * @return a handle that removes the suppressor again
     */
    public static Registration registerInputSuppressor(BooleanSupplier suppressor) {
        return register(INPUT_SUPPRESSORS, suppressor);
    }

    /**
     * Registers a predicate that, while it returns {@code true}, hides the MTV
     * hover controls and tooltips. The video layer keeps rendering.
     *
     * @return a handle that removes the suppressor again
     */
    public static Registration registerWorldUiRenderSuppressor(BooleanSupplier suppressor) {
        return register(WORLD_UI_RENDER_SUPPRESSORS, suppressor);
    }

    public static boolean isInputSuppressed() {
        return anySuppressing(INPUT_SUPPRESSORS);
    }

    public static boolean isWorldUiRenderSuppressed() {
        return anySuppressing(WORLD_UI_RENDER_SUPPRESSORS);
    }

    private static Registration register(List<BooleanSupplier> target, BooleanSupplier suppressor) {
        Objects.requireNonNull(suppressor, "suppressor");
        target.add(suppressor);
        return () -> target.remove(suppressor);
    }

    private static boolean anySuppressing(List<BooleanSupplier> suppressors) {
        if (suppressors.isEmpty()) {
            return false;
        }
        for (var suppressor : suppressors) {
            try {
                if (suppressor.getAsBoolean()) {
                    return true;
                }
            } catch (RuntimeException e) {
                LOGGER.warn("MTV client hook suppressor failed; ignoring it for this query", e);
            }
        }
        return false;
    }

    /** Visible for tests. */
    static void clearForTesting() {
        INPUT_SUPPRESSORS.clear();
        WORLD_UI_RENDER_SUPPRESSORS.clear();
    }

    /** Removes a previously registered suppressor; idempotent. */
    @FunctionalInterface
    public interface Registration extends AutoCloseable {
        void unregister();

        @Override
        default void close() {
            unregister();
        }
    }
}
