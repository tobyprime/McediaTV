package top.tobyprime.mcedia_mtv.client.channel;

import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.tobyprime.mcedia_mtv.client.HudChannelPlayer;
import top.tobyprime.mcedia_mtv.client.MtvNativeRuntimePrompt;
import top.tobyprime.mcedia_mtv.client.channel.worldui.WorldUiCapabilityState;
import top.tobyprime.mcedia_mtv.client.channel.worldui.WorldUiControlSender;
import top.tobyprime.mcedia_mtv.client.channel.worldui.WorldUiControlStateCache;
import top.tobyprime.mcedia_mtv.client.channel.worldui.WorldUiPlaylistCache;
import top.tobyprime.mcedia_mtv.client.entityplayer.EntityPlayerManager;
import top.tobyprime.mcedia_mtv.client.metadata.MtvMediaCoverCache;
import top.tobyprime.mcedia_mtv.client.worldui.MtvWorldUiRenderResources;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The single, version-independent owner of MTV's connection cleanup order:
 * screens give back their channel references, then the HUD, then the channel
 * sessions are destroyed, then world-UI state, caches and cover textures go.
 * Releasing references before clearing sessions avoids "detach without session"
 * noise and the window in which a stale screen could re-attach to a cleared map.
 */
public final class MtvClientCleanup {
    private static final Logger LOGGER = LoggerFactory.getLogger(MtvClientCleanup.class);
    private static final List<Runnable> WORLD_UI_RESETS = new CopyOnWriteArrayList<>();
    private static final MtvClientConnectionLifecycle LIFECYCLE = new MtvClientConnectionLifecycle(
            List.of(
                    new MtvClientConnectionLifecycle.Phase("teardown mode", () -> ClientChannelPlaybackManager.getInstance().beginTeardown()),
                    new MtvClientConnectionLifecycle.Phase("MTV screens", () -> EntityPlayerManager.getInstance().reset()),
                    new MtvClientConnectionLifecycle.Phase("HUD peripherals", () -> HudChannelPlayer.getInstance().cleanup()),
                    new MtvClientConnectionLifecycle.Phase("channel sessions", () -> ClientChannelPlaybackManager.getInstance().clear()),
                    new MtvClientConnectionLifecycle.Phase("world UI state", MtvClientCleanup::resetWorldUi),
                    new MtvClientConnectionLifecycle.Phase("cover cache", () -> MtvMediaCoverCache.getInstance().clear()),
                    new MtvClientConnectionLifecycle.Phase("native runtime prompt", () -> MtvNativeRuntimePrompt.getInstance().reset())
            ),
            List.of(new MtvClientConnectionLifecycle.Phase("world UI caches", MtvClientCleanup::clearWorldUiCaches))
    );

    private MtvClientCleanup() {
    }

    /** Lets version-specific world-UI code (input/presentation) reset with the connection. */
    public static void registerWorldUiReset(Runnable reset) {
        WORLD_UI_RESETS.add(reset);
    }

    public static void onJoin(Minecraft client) {
        onClientThread(client, () -> {
            LIFECYCLE.onJoin();
            LOGGER.info("Open MTV client channel state: server={}", serverName(client));
        });
    }

    public static void onDisconnect(Minecraft client) {
        onClientThread(client, () -> {
            LOGGER.info("Close MTV client channel state: server={}", serverName(client));
            LIFECYCLE.onDisconnect();
        });
    }

    /**
     * Connection events can fire on the network thread (e.g. on a lost connection), but
     * every structure cleaned here is owned by the client thread and some own GL resources.
     */
    private static void onClientThread(Minecraft client, Runnable action) {
        if (client.isSameThread()) {
            action.run();
        } else {
            client.execute(action);
        }
    }

    private static void resetWorldUi() {
        for (var reset : WORLD_UI_RESETS) {
            try {
                reset.run();
            } catch (RuntimeException e) {
                LOGGER.warn("MTV world UI reset failed; continuing", e);
            }
        }
        clearWorldUiCaches();
    }

    private static void clearWorldUiCaches() {
        WorldUiCapabilityState.getInstance().clear();
        WorldUiControlSender.getInstance().clearResult();
        WorldUiPlaylistCache.getInstance().clear();
        MtvWorldUiRenderResources.getInstance().clear();
        WorldUiControlStateCache.getInstance().clear();
    }

    private static String serverName(Minecraft client) {
        return client.getCurrentServer() == null ? "singleplayer" : client.getCurrentServer().ip;
    }
}
