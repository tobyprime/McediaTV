package top.tobyprime.mcedia_mtv.client.worldui;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;

/** 26.2 adapter for {@link WorldUiInputController}; only the mapping-specific calls live here. */
public final class MtvWorldUiInputHook {
    private static final WorldUiInputController CONTROLLER = new WorldUiInputController(new WorldUiInputController.Platform() {
        @Override
        public boolean isScreenOpen(Minecraft client) {
            return client.gui.screen() != null;
        }

        @Override
        public Camera mainCamera(Minecraft client) {
            return client.gameRenderer.mainCamera();
        }
    });
    private static boolean initialized;

    private MtvWorldUiInputHook() { }

    public static void initialize() {
        if (initialized) return;
        initialized = true;
        ClientTickEvents.START_CLIENT_TICK.register(CONTROLLER::tick);
    }

    public static boolean consumesAttack() {
        return CONTROLLER.consumesAttack();
    }

    /** Called from {@code Minecraft#startAttack}; true cancels the vanilla attack. */
    public static boolean onStartAttack(Minecraft client) {
        return CONTROLLER.onStartAttack(client);
    }
}
