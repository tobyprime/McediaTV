package top.tobyprime.mcedia_mtv.client.worldui;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;
import top.tobyprime.mcedia_mtv.client.MtvClientHooks;
import top.tobyprime.mcedia_mtv.client.MtvNativeRuntimePrompt;
import top.tobyprime.mcedia_mtv.client.channel.ClientChannelPlaybackManager;
import top.tobyprime.mcedia_mtv.client.channel.MtvClientCleanup;
import top.tobyprime.mcedia_mtv.client.channel.worldui.WorldUiCapabilityState;
import top.tobyprime.mcedia_mtv.client.channel.worldui.WorldUiControlSender;
import top.tobyprime.mcedia_mtv.client.channel.worldui.WorldUiControlStateCache;
import top.tobyprime.mcedia_mtv.client.channel.worldui.WorldUiPlaylistCache;
import top.tobyprime.mcedia_mtv.client.channel.worldui.WorldUiPlaylistPageSender;
import top.tobyprime.mcedia_mtv.client.entityplayer.EntityPlayerHandle;
import top.tobyprime.mcedia_mtv.client.entityplayer.EntityPlayerManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Version-independent world-UI input: hover tracking, press dispatch, drag and
 * release. Each Minecraft version only supplies a tiny {@link Platform} adapter.
 *
 * <p>Presses are decided synchronously from {@code Minecraft#startAttack}, the
 * same call that would otherwise attack whatever is behind the screen, so a
 * click that starts and ends between two client ticks (quick taps, trackpad
 * clicks) can no longer slip past the UI. The client tick only tracks hover,
 * drag and the release edge. Everything runs on the client thread.
 */
public final class WorldUiInputController {
    private final Platform platform;
    private final WorldUiInteractionState interaction = new WorldUiInteractionState(WorldUiControlSender.getInstance());
    private boolean pressActive;
    private boolean consumesAttack;
    private List<EntityPlayerHandle.WorldUiScreen> candidateSource = List.of();
    private final List<EntityPlayerHandle.WorldUiScreen> candidates = new ArrayList<>();
    private final List<WorldUiScreenRaycast.Screen> candidatePlanes = new ArrayList<>();

    public WorldUiInputController(Platform platform) {
        this.platform = Objects.requireNonNull(platform, "platform");
        MtvClientCleanup.registerWorldUiReset(this::resetQuietly);
    }

    /** True while a press consumed by the world UI is held, so vanilla attack must stay off. */
    public boolean consumesAttack() {
        return consumesAttack;
    }

    /** START_CLIENT_TICK: hover, drag and release edge. */
    public void tick(Minecraft client) {
        if (!inputAvailable(client)) {
            return;
        }
        var presentation = WorldUiRenderer.presentation();
        var selection = select(client);
        updateHover(selection);
        presentation.tickHoverFade(selection != null && presentation.hoveringToggleTrigger());
        if (selection != null && presentation.isPlaylistExpanded()) {
            requestVisiblePage(selection.target());
        }
        if (!pressActive) {
            return;
        }
        if (client.options.keyAttack.isDown()) {
            if (selection != null) {
                interaction.onPointerMove(selection.u(), selection.v());
            }
        } else {
            releasePress();
        }
    }

    /**
     * {@code Minecraft#startAttack} entry: raycasts now and returns true when the
     * click belongs to the world UI (the vanilla attack must then be cancelled).
     */
    public boolean onStartAttack(Minecraft client) {
        if (!inputAvailable(client)) {
            return false;
        }
        if (pressActive) {
            // Another click arrived before the previous release was seen (several clicks queued
            // in one tick): finish the previous press first, wherever this one lands.
            releasePress();
        }
        var selection = select(client);
        if (selection == null) {
            return false;
        }
        updateHover(selection);
        if (MtvNativeRuntimePrompt.getInstance().onTvClicked()) {
            pressActive = true;
            consumesAttack = true;
            return true;
        }
        var presentation = WorldUiRenderer.presentation();
        var hit = presentation.hit();
        boolean consume = hit.kind() != WorldUiHit.Kind.NONE && (hit.isToggle() || presentation.isExpanded(selection.target()));
        if (!consume) {
            return false;
        }
        pressActive = true;
        consumesAttack = true;
        dispatchPress(client, selection, hit);
        return true;
    }

    private void dispatchPress(Minecraft client, Selection selection, WorldUiHit hit) {
        var presentation = WorldUiRenderer.presentation();
        var target = selection.target();
        switch (hit.kind()) {
            case ADD_MEDIA -> {
                MtvAddMediaScreen.open(client, target);
                return;
            }
            case QUEUE -> {
                presentation.togglePlaylist();
                if (presentation.isPlaylistExpanded()) requestVisiblePage(target);
                return;
            }
            case PLAYLIST_PREVIOUS_PAGE, PLAYLIST_NEXT_PAGE -> {
                WorldUiPlaylistCache.getInstance().manifest(target.channelId()).ifPresent(manifest -> {
                    if (hit.kind() == WorldUiHit.Kind.PLAYLIST_PREVIOUS_PAGE) presentation.previousPlaylistPage();
                    else presentation.nextPlaylistPage(manifest.itemCount());
                    requestVisiblePage(target);
                });
                return;
            }
            default -> {
            }
        }
        if (isPlaylistOperation(hit.kind()) && !hasCachedItem(target.channelId(), hit.index())) {
            requestVisiblePage(target);
            return;
        }
        boolean wasExpanded = presentation.isExpanded(target);
        interaction.onPrimaryPress(target, hit, selection.u(), selection.v(), selection.durationUs());
        if (hit.isToggle()) {
            if (wasExpanded) presentation.collapse();
            else presentation.expand(target);
        }
    }

    private void releasePress() {
        interaction.onPrimaryRelease();
        pressActive = false;
        consumesAttack = false;
    }

    private boolean inputAvailable(Minecraft client) {
        if (!WorldUiCapabilityState.getInstance().supported() || client.player == null) {
            reset();
            return false;
        }
        if (MtvClientHooks.isInputSuppressed() || platform.isScreenOpen(client)) {
            resetInput();
            return false;
        }
        return true;
    }

    private void updateHover(@Nullable Selection selection) {
        var presentation = WorldUiRenderer.presentation();
        if (selection == null) {
            presentation.clearHover();
            return;
        }
        var target = selection.target();
        presentation.update(target, selection.u(), selection.v());
        interaction.refreshTarget(target);
        var controlState = WorldUiControlStateCache.getInstance().state(target.mtvUuid(), target.screenId());
        if (controlState != null) {
            interaction.setMasterVolume(controlState.masterVolume());
            interaction.setDanmakuVisible(controlState.danmakuVisible());
        }
        WorldUiPlaylistCache.getInstance().manifest(target.channelId()).ifPresent(m -> interaction.setPlayOrderMode(m.playOrderMode()));
    }

    private @Nullable Selection select(Minecraft client) {
        var screens = EntityPlayerManager.getInstance().worldUiScreens();
        if (screens.isEmpty()) {
            return null;
        }
        Camera camera = platform.mainCamera(client);
        if (camera == null) {
            return null;
        }
        refreshCandidates(screens);
        if (candidatePlanes.isEmpty()) {
            return null;
        }
        Vec3 origin = camera.position();
        var hit = WorldUiScreenRaycast.select(new Vector3d(origin.x, origin.y, origin.z),
                new Vector3d(camera.forwardVector()), candidatePlanes).orElse(null);
        if (hit == null || blockedByBlock(client, origin, hit.distance())) {
            return null;
        }
        for (var screen : candidates) {
            if (screen.plane() != hit.screen()) continue;
            var snapshot = ClientChannelPlaybackManager.getInstance().snapshot(screen.channelId());
            return new Selection(new WorldUiInteractionState.Target(screen.mtvUuid(), screen.screenId(), screen.channelId(),
                    Math.max(0L, snapshot.revision())), hit.u(), hit.v(), snapshot.resolvedDurationUs());
        }
        return null;
    }

    /** Interactive screens only change when the manager publishes a new snapshot list. */
    private void refreshCandidates(List<EntityPlayerHandle.WorldUiScreen> screens) {
        if (screens == candidateSource) {
            return;
        }
        candidateSource = screens;
        candidates.clear();
        candidatePlanes.clear();
        for (var screen : screens) {
            if (screen.powered() && screen.channelId() != null && !screen.channelId().isBlank()) {
                candidates.add(screen);
                candidatePlanes.add(screen.plane());
            }
        }
    }

    private static boolean blockedByBlock(Minecraft client, Vec3 origin, float screenDistance) {
        if (client.hitResult == null || client.hitResult.getType() != HitResult.Type.BLOCK) return false;
        return client.hitResult.getLocation().distanceToSqr(origin) + 1.0E-4D < screenDistance * screenDistance;
    }

    private void resetInput() {
        WorldUiRenderer.presentation().clearHover();
        if (pressActive) {
            interaction.cancelDrag();
        }
        pressActive = false;
        consumesAttack = false;
    }

    private void reset() {
        resetInput();
        WorldUiRenderer.presentation().collapse();
        interaction.collapse();
    }

    /** Connection teardown: drop all UI state without sending packets. */
    private void resetQuietly() {
        resetInput();
        WorldUiRenderer.presentation().collapse();
        interaction.reset();
        candidateSource = List.of();
        candidates.clear();
        candidatePlanes.clear();
    }

    private void requestVisiblePage(WorldUiInteractionState.Target target) {
        WorldUiPlaylistCache.getInstance().manifest(target.channelId()).ifPresent(manifest -> {
            int start = WorldUiRenderer.presentation().playlistStart();
            int last = Math.max(0, manifest.itemCount() - 1);
            WorldUiPlaylistCache.getInstance().prefetchRange(target.channelId(), start, Math.min(last, start + 6));
            WorldUiPlaylistCache.getInstance().prefetchRange(target.channelId(), Math.max(0, manifest.cursor() - 1), Math.min(last, manifest.cursor() + 1));
            requestRange(target.channelId(), manifest.revision(), start, Math.min(last, start + 6));
            requestRange(target.channelId(), manifest.revision(), Math.max(0, manifest.cursor() - 1), Math.min(last, manifest.cursor() + 1));
            requestRange(target.channelId(), manifest.revision(), Math.max(0, start - 32), Math.min(last, start + 31));
            requestRange(target.channelId(), manifest.revision(), start + 32, Math.min(last, start + 63));
        });
    }

    private static void requestRange(String channelId, long revision, int start, int end) {
        if (end < start) return;
        for (int offset : WorldUiPlaylistCache.getInstance().missingOffsetsForVisibleRange(channelId, start, end)) {
            WorldUiPlaylistPageSender.request(channelId, revision, offset);
        }
    }

    private static boolean hasCachedItem(String channelId, int index) {
        if (index < 0) return false;
        int offset = (index / 32) * 32;
        return WorldUiPlaylistCache.getInstance().pageAt(channelId, offset)
                .map(page -> index - page.offset() >= 0 && index - page.offset() < page.mediaUrls().size())
                .orElse(false);
    }

    private static boolean isPlaylistOperation(WorldUiHit.Kind kind) {
        return kind == WorldUiHit.Kind.PLAYLIST_ITEM || kind == WorldUiHit.Kind.REMOVE_ITEM
                || kind == WorldUiHit.Kind.MOVE_FRONT || kind == WorldUiHit.Kind.MOVE_BACK
                || kind == WorldUiHit.Kind.MOVE_UP || kind == WorldUiHit.Kind.MOVE_DOWN;
    }

    /** The few calls whose names differ between Minecraft versions. */
    public interface Platform {
        boolean isScreenOpen(Minecraft client);

        @Nullable Camera mainCamera(Minecraft client);
    }

    private record Selection(WorldUiInteractionState.Target target, float u, float v, long durationUs) {
    }
}
