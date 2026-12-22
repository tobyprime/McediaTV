package top.tobyprime.mcedia_mtv.client.worldui;

import org.joml.Vector3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import top.tobyprime.mcedia_mtv.client.MtvClientHooks;
import top.tobyprime.mcedia_mtv.client.entityplayer.EntityPlayerHandle;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * drawControls is called with null render objects: every guard under test must
 * return before touching them, and the last test proves that without the guard
 * the call really would reach the drawing code.
 */
class WorldUiRendererGuardTest {
    private static final UUID MTV = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @AfterEach
    void resetPresentation() {
        WorldUiRenderer.presentation().collapse();
        WorldUiRenderer.presentation().clearHover();
    }

    private static EntityPlayerHandle.WorldUiScreen screen(String channelId) {
        var plane = new WorldUiScreenRaycast.Screen("screen_0", new Vector3d(0, 1, 0),
                new Vector3f(1, 0, 0), new Vector3f(0, 1, 0), 1.6F, 0.9F);
        return new EntityPlayerHandle.WorldUiScreen(MTV, "screen_0", channelId, true, null, plane);
    }

    private static void expand(String channelId) {
        WorldUiRenderer.presentation().expand(new WorldUiInteractionState.Target(MTV, "screen_0", channelId, 0L));
    }

    @Test
    void idlePresentationSkipsAllPerScreenWork() {
        assertFalse(WorldUiRenderer.presentation().hasActiveUi());
        assertDoesNotThrow(() -> WorldUiRenderer.drawControls(null, null, null, screen("self:tv")));
    }

    @Test
    void blankOrMissingChannelIsSkippedInsteadOfThrowing() {
        expand("self:tv");
        assertTrue(WorldUiRenderer.presentation().hasActiveUi());

        assertDoesNotThrow(() -> WorldUiRenderer.drawControls(null, null, null, screen("")));
        assertDoesNotThrow(() -> WorldUiRenderer.drawControls(null, null, null, screen("   ")));
        assertDoesNotThrow(() -> WorldUiRenderer.drawControls(null, null, null, screen(null)));
    }

    @Test
    void renderSuppressorHidesControls() {
        expand("self:tv");
        var registration = MtvClientHooks.registerWorldUiRenderSuppressor(() -> true);
        try {
            assertDoesNotThrow(() -> WorldUiRenderer.drawControls(null, null, null, screen("self:tv")));
        } finally {
            registration.unregister();
        }
        // Control: with the guard gone the expanded screen is really drawn (and hits the null pose).
        assertThrows(NullPointerException.class, () -> WorldUiRenderer.drawControls(null, null, null, screen("self:tv")));
    }
}
