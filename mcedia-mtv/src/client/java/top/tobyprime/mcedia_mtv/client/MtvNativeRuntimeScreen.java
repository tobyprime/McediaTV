package top.tobyprime.mcedia_mtv.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Native decoder runtime download screen; all state lives in {@link MtvNativeRuntimeScreenModel}. */
public final class MtvNativeRuntimeScreen extends Screen {
    private final MtvNativeRuntimeScreenModel model;
    private Button download;

    private MtvNativeRuntimeScreen(Minecraft client) {
        super(Component.translatable("mcedia_mtv.native_runtime.title"));
        this.model = new MtvNativeRuntimeScreenModel(client::execute);
    }

    /** Opens the screen when no other screen is shown; returns whether it opened. */
    public static boolean open(Minecraft client) {
        if (client.screen != null) return false;
        client.setScreen(new MtvNativeRuntimeScreen(client));
        return true;
    }

    /** Version-specific system chat line used for the non-modal runtime hint. */
    public static void showChatPrompt(Minecraft client, Component message) {
        if (client.player != null) client.player.displayClientMessage(message, false);
    }

    @Override
    protected void init() {
        model.open();
        int left = width / 2 - 150;
        download = addRenderableWidget(Button.builder(Component.translatable("mcedia_mtv.native_runtime.download"),
                button -> model.startDownload()).bounds(left, height / 2 + 25, 300, 20).build());
        download.active = model.canDownload();
        addRenderableWidget(Button.builder(Component.translatable("mcedia_mtv.native_runtime.close"), button -> onClose())
                .bounds(left, height / 2 + 52, 300, 20).build());
    }

    @Override
    public void tick() {
        super.tick();
        if (download != null) download.active = model.canDownload();
    }

    @Override
    public void removed() {
        model.close();
        super.removed();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // Screen#render already draws the (blurred) background; calling renderBackground
        // here as well blurs twice per frame, which 1.21.6+ rejects with a crash.
        super.render(graphics, mouseX, mouseY, partialTick);
        var line = model.statusLine();
        graphics.drawCenteredString(font, title, width / 2, height / 2 - 80, 0xFFFFFFFF);
        graphics.drawCenteredString(font, Component.translatable("mcedia_mtv.native_runtime.message"), width / 2, height / 2 - 48, 0xFFD0D0D0);
        graphics.drawCenteredString(font, Component.translatable("mcedia_mtv.native_runtime.platform", model.platform()), width / 2, height / 2 - 28, 0xFFD0D0D0);
        graphics.drawCenteredString(font, Component.literal(model.statusText()), width / 2, height / 2, statusColor(line));
    }

    private static int statusColor(MtvNativeRuntimeScreenModel.Line line) {
        return switch (line.key()) {
            case MtvNativeRuntimeScreenModel.KEY_FAILED -> 0xFFFF7070;
            case MtvNativeRuntimeScreenModel.KEY_SUCCESS -> 0xFF80FF80;
            default -> 0xFFFFD070;
        };
    }
}
