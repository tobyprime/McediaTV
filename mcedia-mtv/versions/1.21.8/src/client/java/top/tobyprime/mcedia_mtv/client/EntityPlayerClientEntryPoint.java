package top.tobyprime.mcedia_mtv.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import top.tobyprime.mcedia_mtv.client.channel.ClientChannelPlaybackManager;
import top.tobyprime.mcedia_mtv.client.channel.MtvClientChannelPayloads;
import top.tobyprime.mcedia_mtv.client.command.MtvHudCommand;
import top.tobyprime.mcedia_mtv.client.entityplayer.EntityPlayerManager;

public class EntityPlayerClientEntryPoint implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        MtvNativeRuntimeConfig.loadDefaultsFromModMetadata();
        MtvClientChannelPayloads.register();
        ClientChannelPlaybackManager.getInstance().clear();
        MtvHudCommand.register();
        EntityPlayerManager.getInstance().onInitialize();
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            HudChannelPlayer.getInstance().onClientTick();
            MtvNativeRuntimePrompt.tickClient(client);
        });
    }
}
