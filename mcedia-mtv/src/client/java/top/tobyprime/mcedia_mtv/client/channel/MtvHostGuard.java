package top.tobyprime.mcedia_mtv.client.channel;

import top.tobyprime.mcedia_core.client.player.MediaPlayerHostManager;
import top.tobyprime.mcedia_core.client.player.PlayerHost;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Remembers which player hosts MTV asked core to destroy.
 *
 * <p>Core destroys hosts lazily, and {@code PlayerHost#getTexture()} throws while
 * a destroy is pending. {@code PlayerHost#isDestroyRequested()} is not public in
 * Mcedia 1.3.4, so MTV records its own requests here (weakly, so hosts are never
 * kept alive) and render paths consult it before touching a host.
 */
public final class MtvHostGuard {
    private static final Set<PlayerHost> CLOSING = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private MtvHostGuard() {
    }

    public static void requestDestroy(PlayerHost host) {
        if (host == null) {
            return;
        }
        CLOSING.add(host);
        MediaPlayerHostManager.get().requestDestroy(host);
    }

    public static boolean isClosing(PlayerHost host) {
        return host != null && CLOSING.contains(host);
    }
}
