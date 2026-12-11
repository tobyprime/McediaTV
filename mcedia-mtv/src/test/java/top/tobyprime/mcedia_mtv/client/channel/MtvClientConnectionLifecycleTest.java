package top.tobyprime.mcedia_mtv.client.channel;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

class MtvClientConnectionLifecycleTest {

    @Test
    void joinDoesNotClearRuntimeSessions() {
        var events = new ArrayList<String>();
        var lifecycle = new MtvClientConnectionLifecycle(
                () -> events.add("hud-cleanup"),
                () -> events.add("session-clear")
        );

        lifecycle.onJoin();

        assertEquals(List.of(), events);
    }

    @Test
    void disconnectCleansHudBeforeChannelSessions() {
        var events = new ArrayList<String>();
        var lifecycle = new MtvClientConnectionLifecycle(
                () -> events.add("hud-cleanup"),
                () -> events.add("session-clear")
        );

        lifecycle.onDisconnect();

        assertEquals(List.of("hud-cleanup", "session-clear"), events);
    }

    @Test
    void disconnectClearsSessionsWhenHudCleanupFails() {
        var events = new ArrayList<String>();
        var lifecycle = new MtvClientConnectionLifecycle(
                () -> {
                    events.add("hud-cleanup");
                    throw new IllegalStateException("HUD cleanup failed");
                },
                () -> events.add("session-clear")
        );

        assertDoesNotThrow(lifecycle::onDisconnect);

        assertEquals(List.of("hud-cleanup", "session-clear"), events);
    }

    @Test
    void joinWithoutDisconnectCleansThePreviousServerFirst() {
        var events = new ArrayList<String>();
        var lifecycle = new MtvClientConnectionLifecycle(
                List.of(
                        new MtvClientConnectionLifecycle.Phase("screens", () -> events.add("screens")),
                        new MtvClientConnectionLifecycle.Phase("hud", () -> events.add("hud")),
                        new MtvClientConnectionLifecycle.Phase("sessions", () -> events.add("sessions")),
                        new MtvClientConnectionLifecycle.Phase("world-ui", () -> events.add("world-ui"))),
                List.of(new MtvClientConnectionLifecycle.Phase("join-caches", () -> events.add("join-caches"))));

        lifecycle.onJoin();
        assertEquals(List.of("join-caches"), events);

        events.clear();
        lifecycle.onJoin(); // proxy server switch: JOIN with no DISCONNECT in between
        assertEquals(List.of("screens", "hud", "sessions", "world-ui", "join-caches"), events);
    }

    @Test
    void disconnectRunsEveryPhaseInOrderAndJoinAfterwardsDoesNotRepeatIt() {
        var events = new ArrayList<String>();
        var lifecycle = new MtvClientConnectionLifecycle(
                List.of(
                        new MtvClientConnectionLifecycle.Phase("screens", () -> {
                            events.add("screens");
                            throw new IllegalStateException("boom");
                        }),
                        new MtvClientConnectionLifecycle.Phase("sessions", () -> events.add("sessions"))),
                List.of());

        lifecycle.onJoin();
        lifecycle.onDisconnect();
        assertEquals(List.of("screens", "sessions"), events);

        events.clear();
        lifecycle.onJoin();
        assertEquals(List.of(), events);
    }
}
