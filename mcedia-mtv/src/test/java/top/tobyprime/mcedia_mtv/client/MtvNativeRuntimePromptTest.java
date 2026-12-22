package top.tobyprime.mcedia_mtv.client;

import org.junit.jupiter.api.Test;
import top.tobyprime.mcedia.runtime.NativeRuntime.State;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MtvNativeRuntimePromptTest {
    private static final class FakeRuntime implements MtvNativeRuntimePrompt.RuntimeAccess {
        State state = State.MISSING;
        boolean available;
        int configures;
        int loadChecks;

        @Override
        public void configure() {
            configures++;
        }

        @Override
        public boolean ensureLoaded() {
            loadChecks++;
            return available;
        }

        @Override
        public boolean isAvailable() {
            return available;
        }

        @Override
        public State state() {
            return state;
        }
    }

    @Test
    void nothingHappensUntilMediaIsEncountered() {
        var runtime = new FakeRuntime();
        var prompt = new MtvNativeRuntimePrompt(runtime);

        assertFalse(prompt.consumeChatPrompt());
        assertFalse(prompt.screenRequested());
        assertEquals(0, runtime.configures);
        assertEquals(0, runtime.loadChecks);
    }

    @Test
    void missingRuntimeShowsOneChatHintAndChecksOnlyOnce() {
        var runtime = new FakeRuntime();
        var prompt = new MtvNativeRuntimePrompt(runtime);

        prompt.onMediaEncountered();
        prompt.onMediaEncountered();

        assertEquals(1, runtime.loadChecks);
        assertTrue(prompt.consumeChatPrompt());
        assertFalse(prompt.consumeChatPrompt());
        assertFalse(prompt.screenRequested(), "the download screen never opens by itself");
    }

    @Test
    void installedRuntimeIsLoadedSilently() {
        var runtime = new FakeRuntime();
        runtime.available = true;
        var prompt = new MtvNativeRuntimePrompt(runtime);

        prompt.onMediaEncountered();

        assertEquals(1, runtime.configures);
        assertFalse(prompt.consumeChatPrompt());
        assertFalse(prompt.runtimeMissing());
    }

    @Test
    void unsupportedPlatformIsNotNagged() {
        var runtime = new FakeRuntime();
        runtime.state = State.UNSUPPORTED;
        var prompt = new MtvNativeRuntimePrompt(runtime);

        prompt.onMediaEncountered();

        assertFalse(prompt.consumeChatPrompt());
        assertFalse(prompt.onTvClicked());
    }

    @Test
    void firstTvClickOpensTheScreenOnceSoLaterIsRespected() {
        var runtime = new FakeRuntime();
        var prompt = new MtvNativeRuntimePrompt(runtime);
        prompt.onMediaEncountered();

        assertTrue(prompt.onTvClicked());
        assertTrue(prompt.screenRequested());
        prompt.onScreenOpened();
        assertFalse(prompt.onTvClicked());
        assertFalse(prompt.screenRequested());
    }

    @Test
    void clickAfterSuccessfulDownloadReachesTheControls() {
        var runtime = new FakeRuntime();
        var prompt = new MtvNativeRuntimePrompt(runtime);
        prompt.onMediaEncountered();

        runtime.available = true;

        assertFalse(prompt.onTvClicked());
        assertFalse(prompt.runtimeMissing());
    }

    @Test
    void commandRequestAndDisconnectReset() {
        var runtime = new FakeRuntime();
        var prompt = new MtvNativeRuntimePrompt(runtime);
        prompt.requestScreen();
        assertTrue(prompt.screenRequested());
        assertEquals(1, runtime.configures);

        prompt.onMediaEncountered();
        prompt.consumeChatPrompt();
        prompt.reset();

        assertFalse(prompt.screenRequested());
        prompt.onMediaEncountered();
        assertTrue(prompt.consumeChatPrompt(), "a new connection may hint once again");
    }
}
