package top.tobyprime.mcedia_mtv.client;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MtvClientHooksTest {
    @AfterEach
    void clear() {
        MtvClientHooks.clearForTesting();
    }

    @Test
    void nothingIsSuppressedWithoutRegistrations() {
        assertFalse(MtvClientHooks.isInputSuppressed());
        assertFalse(MtvClientHooks.isWorldUiRenderSuppressed());
    }

    @Test
    void inputAndRenderSuppressorsAreIndependentAndLive() {
        var freeCam = new AtomicBoolean();
        MtvClientHooks.registerInputSuppressor(freeCam::get);

        assertFalse(MtvClientHooks.isInputSuppressed());
        freeCam.set(true);
        assertTrue(MtvClientHooks.isInputSuppressed());
        assertFalse(MtvClientHooks.isWorldUiRenderSuppressed());

        MtvClientHooks.registerWorldUiRenderSuppressor(() -> true);
        assertTrue(MtvClientHooks.isWorldUiRenderSuppressed());
    }

    @Test
    void registrationCanBeRemoved() {
        var registration = MtvClientHooks.registerWorldUiRenderSuppressor(() -> true);
        assertTrue(MtvClientHooks.isWorldUiRenderSuppressed());

        registration.unregister();
        registration.unregister();

        assertFalse(MtvClientHooks.isWorldUiRenderSuppressed());
    }

    @Test
    void anySuppressorWinsAndAFailingOneIsIgnored() {
        MtvClientHooks.registerInputSuppressor(() -> {
            throw new IllegalStateException("broken integration");
        });
        assertFalse(MtvClientHooks.isInputSuppressed());

        MtvClientHooks.registerInputSuppressor(() -> false);
        MtvClientHooks.registerInputSuppressor(() -> true);
        assertTrue(MtvClientHooks.isInputSuppressed());
    }
}
