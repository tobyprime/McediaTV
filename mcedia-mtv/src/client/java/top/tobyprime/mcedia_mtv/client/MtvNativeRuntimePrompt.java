package top.tobyprime.mcedia_mtv.client;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.tobyprime.mcedia.runtime.NativeRuntime;

import java.util.Objects;

/**
 * Decides when to bother the player about the native decoder runtime.
 *
 * <p>Nothing happens at startup. The runtime is configured and loaded lazily the
 * first time a real MTV screen or HUD channel shows up; only if it is still
 * unavailable does the player get a single, non-modal chat hint. The download
 * screen opens on explicit request ({@code /mtvhud runtime}) or on the first
 * click on a TV. All methods run on the client thread.
 */
public final class MtvNativeRuntimePrompt {
    public static final String CHAT_PROMPT_KEY = "mcedia_mtv.native_runtime.prompt_chat";

    private static final Logger LOGGER = LoggerFactory.getLogger(MtvNativeRuntimePrompt.class);
    private static final MtvNativeRuntimePrompt INSTANCE = new MtvNativeRuntimePrompt(new NativeRuntimeAccess());

    private final RuntimeAccess runtime;
    private boolean checked;
    private boolean runtimeMissing;
    private boolean chatPending;
    private boolean chatShown;
    private boolean clickPromptUsed;
    private boolean screenRequested;

    MtvNativeRuntimePrompt(RuntimeAccess runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
    }

    public static MtvNativeRuntimePrompt getInstance() {
        return INSTANCE;
    }

    /** Client END tick driver shared by every version's entry point. */
    public static void tickClient(Minecraft client) {
        var prompt = INSTANCE;
        if (client.player != null && prompt.consumeChatPrompt()) {
            MtvNativeRuntimeScreen.showChatPrompt(client, Component.translatable(CHAT_PROMPT_KEY));
        }
        if (prompt.screenRequested() && MtvNativeRuntimeScreen.open(client)) {
            prompt.onScreenOpened();
        }
    }

    /** Called when an actual MTV screen or HUD channel is encountered. Cheap after the first call. */
    public void onMediaEncountered() {
        if (checked) {
            return;
        }
        checked = true;
        runtime.configure();
        if (runtime.ensureLoaded()) {
            runtimeMissing = false;
            return;
        }
        var state = runtime.state();
        if (state == NativeRuntime.State.UNSUPPORTED || state == NativeRuntime.State.BUILTIN) {
            // Nothing the player can download; playback errors surface on the screen itself.
            runtimeMissing = false;
            return;
        }
        runtimeMissing = true;
        LOGGER.info("MTV native runtime unavailable on first media encounter: state={}", state);
        if (!chatShown) {
            chatPending = true;
        }
    }

    /** True exactly once per connection when the chat hint should be shown now. */
    public boolean consumeChatPrompt() {
        if (!chatPending) {
            return false;
        }
        chatPending = false;
        chatShown = true;
        return true;
    }

    /** Explicit request, e.g. from {@code /mtvhud runtime}; opens once no other screen is shown. */
    public void requestScreen() {
        runtime.configure();
        screenRequested = true;
    }

    /**
     * Called for a click on a TV. Returns true when the click should open the
     * download screen instead of reaching the TV controls; this happens at most
     * once per connection so "Later" is respected.
     */
    public boolean onTvClicked() {
        if (!runtimeMissing || clickPromptUsed) {
            return false;
        }
        if (runtime.isAvailable()) {
            runtimeMissing = false;
            return false;
        }
        clickPromptUsed = true;
        screenRequested = true;
        return true;
    }

    public boolean screenRequested() {
        return screenRequested;
    }

    public void onScreenOpened() {
        screenRequested = false;
    }

    public boolean runtimeMissing() {
        return runtimeMissing;
    }

    /** Forget per-connection prompt state; called on disconnect and server switch. */
    public void reset() {
        checked = false;
        runtimeMissing = false;
        chatPending = false;
        chatShown = false;
        clickPromptUsed = false;
        screenRequested = false;
    }

    interface RuntimeAccess {
        void configure();

        boolean ensureLoaded();

        boolean isAvailable();

        NativeRuntime.State state();
    }

    private static final class NativeRuntimeAccess implements RuntimeAccess {
        @Override
        public void configure() {
            MtvNativeRuntimeConfig.applyIfNeeded(FabricLoader.getInstance().getGameDir());
        }

        @Override
        public boolean ensureLoaded() {
            try {
                return NativeRuntime.ensureLoaded();
            } catch (RuntimeException | LinkageError e) {
                LOGGER.warn("MTV native runtime load check failed", e);
                return false;
            }
        }

        @Override
        public boolean isAvailable() {
            try {
                return NativeRuntime.isAvailable();
            } catch (RuntimeException | LinkageError e) {
                LOGGER.warn("MTV native runtime availability check failed", e);
                return false;
            }
        }

        @Override
        public NativeRuntime.State state() {
            return NativeRuntime.state();
        }
    }
}
