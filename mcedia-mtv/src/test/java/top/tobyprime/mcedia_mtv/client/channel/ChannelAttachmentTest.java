package top.tobyprime.mcedia_mtv.client.channel;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChannelAttachmentTest {
    /** Mirrors ClientChannelPlaybackManager: one session per channel, destroyed at zero references. */
    private static final class RefCountingBinder implements ChannelAttachment.Binder<String> {
        final Map<String, Integer> refs = new HashMap<>();
        final List<String> events = new ArrayList<>();
        int spuriousDetaches;

        @Override
        public String attach(String channelId) {
            refs.merge(channelId, 1, Integer::sum);
            events.add("attach:" + channelId);
            return "session:" + channelId;
        }

        @Override
        public void detach(String channelId) {
            release(channelId, "detach:");
        }

        @Override
        public void detachForPowerOff(String channelId) {
            release(channelId, "power-off:");
        }

        private void release(String channelId, String prefix) {
            events.add(prefix + channelId);
            Integer current = refs.get(channelId);
            if (current == null) {
                spuriousDetaches++;
                return;
            }
            if (current == 1) {
                refs.remove(channelId);
            } else {
                refs.put(channelId, current - 1);
            }
        }

        boolean alive(String channelId) {
            return refs.containsKey(channelId);
        }
    }

    private static ChannelAttachment<String> attachment(RefCountingBinder binder) {
        return new ChannelAttachment<>(binder, new ChannelAttachment.Listener<>() { });
    }

    @Test
    void poweredOffScreenUnloadDoesNotStopAnotherScreenOnTheSameChannel() {
        var binder = new RefCountingBinder();
        var first = attachment(binder);
        var second = attachment(binder);
        first.sync(true, "broadcast:news");
        second.sync(true, "broadcast:news");
        assertEquals(2, binder.refs.get("broadcast:news"));

        first.sync(false, "broadcast:news");
        assertEquals(1, binder.refs.get("broadcast:news"));

        // Unloading the unpowered TV used to detach a second time and kill the other TV's session.
        first.release();

        assertTrue(binder.alive("broadcast:news"));
        assertEquals(1, binder.refs.get("broadcast:news"));
        assertEquals(0, binder.spuriousDetaches);
        assertNotNull(second.session());
    }

    @Test
    void outOfRangeScreenThatChangedChannelWhileOffNeverDetachesTheNewChannel() {
        var binder = new RefCountingBinder();
        var first = attachment(binder);
        var second = attachment(binder);
        first.sync(true, "a");
        second.sync(true, "b");

        first.sync(false, "a");
        first.sync(false, "b");
        first.release();

        assertEquals(1, binder.refs.get("b"));
        assertFalse(binder.alive("a"));
        assertEquals(0, binder.spuriousDetaches);
    }

    @Test
    void poweredScreenReleasesItsReferenceExactlyOnce() {
        var binder = new RefCountingBinder();
        var screen = attachment(binder);
        screen.sync(true, "c");

        screen.release();
        screen.release();

        assertFalse(binder.alive("c"));
        assertEquals(List.of("attach:c", "detach:c"), binder.events);
        assertEquals(0, binder.spuriousDetaches);
    }

    @Test
    void powerCycleReattachesAndChannelSwitchMovesTheReference() {
        var binder = new RefCountingBinder();
        var screen = attachment(binder);
        assertTrue(screen.sync(true, "a"));
        assertFalse(screen.sync(true, "a"));
        assertTrue(screen.sync(false, "a"));
        assertNull(screen.session());
        assertTrue(screen.sync(true, "a"));
        assertTrue(screen.sync(true, "b"));

        assertEquals(List.of("attach:a", "power-off:a", "attach:a", "detach:a", "attach:b"), binder.events);
        assertEquals(Map.of("b", 1), binder.refs);
    }

    @Test
    void listenerDetachesOutputsBeforeTheReferenceIsReturned() {
        var binder = new RefCountingBinder();
        var order = new ArrayList<String>();
        var screen = new ChannelAttachment<>(binder, new ChannelAttachment.Listener<String>() {
            @Override
            public void beforeRelease(String session) {
                order.add("outputs-off:" + session + ":refs=" + binder.refs.get("c"));
            }

            @Override
            public void afterPowerOff() {
                order.add("standby");
            }
        });
        screen.sync(true, "c");
        screen.sync(false, "c");

        assertEquals(List.of("outputs-off:session:c:refs=1", "standby"), order);
    }
}
