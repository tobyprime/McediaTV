package top.tobyprime.mcedia_mtv.client.channel;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;

/**
 * Orders MTV's client-side connection cleanup.
 *
 * <p>{@code phases} run in order on DISCONNECT, and also on a JOIN that was not
 * preceded by a DISCONNECT: a proxy (e.g. Velocity) server switch delivers a
 * fresh JOIN on the same client, and without this the previous server's HUD
 * binding and channel playback would keep running on a server without MTV.
 * {@code joinPhases} run on every JOIN after any such cleanup. A failing phase
 * is logged and never prevents the following ones.
 */
public final class MtvClientConnectionLifecycle {
    private static final Logger LOGGER = LoggerFactory.getLogger(MtvClientConnectionLifecycle.class);

    private final List<Phase> phases;
    private final List<Phase> joinPhases;
    private boolean connected;

    public MtvClientConnectionLifecycle(Runnable hudCleanup, Runnable sessionClear) {
        this(List.of(new Phase("HUD peripherals", hudCleanup), new Phase("channel sessions", sessionClear)), List.of());
    }

    public MtvClientConnectionLifecycle(List<Phase> phases, List<Phase> joinPhases) {
        this.phases = List.copyOf(phases);
        this.joinPhases = List.copyOf(joinPhases);
    }

    public void onJoin() {
        if (connected) {
            LOGGER.info("MTV client JOIN without DISCONNECT (server switch): cleaning previous server state");
            runAll("JOIN", phases);
        } else {
            LOGGER.info("MTV client JOIN: retain channel sessions until binding routing completes");
        }
        connected = true;
        runAll("JOIN", joinPhases);
    }

    public void onDisconnect() {
        LOGGER.info("MTV client DISCONNECT: cleaning screens and HUD peripherals before channel sessions");
        runAll("DISCONNECT", phases);
        connected = false;
        LOGGER.info("MTV client DISCONNECT: channel sessions cleared");
    }

    public boolean connected() {
        return connected;
    }

    private static void runAll(String event, List<Phase> toRun) {
        for (var phase : toRun) {
            try {
                phase.action().run();
            } catch (Exception e) {
                LOGGER.warn("MTV client {}: {} cleanup failed; continuing", event, phase.name(), e);
            }
        }
    }

    public record Phase(String name, Runnable action) {
        public Phase {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(action, "action");
        }
    }
}
