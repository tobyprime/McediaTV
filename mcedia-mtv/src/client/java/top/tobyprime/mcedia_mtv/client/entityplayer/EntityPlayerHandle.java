package top.tobyprime.mcedia_mtv.client.entityplayer;

import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Display.ItemDisplay;
import net.minecraft.world.item.component.CustomData;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.tobyprime.mcedia_core.client.audio.SpeakerAudioChannelMode;
import top.tobyprime.mcedia_core.client.player.MediaPlayerHostManager;
import top.tobyprime.mcedia_core.client.player.PlayerHost;
import top.tobyprime.mcedia_core.client.player.ScreenPeripheral.ScreenFillMode;
import top.tobyprime.mcedia_core.client.player.SpeakerPeripheral;
import top.tobyprime.mcedia_mtv.client.channel.ChannelAttachment;
import top.tobyprime.mcedia_mtv.client.channel.ClientChannelPlaybackManager;
import top.tobyprime.mcedia_mtv.client.channel.ClientChannelSession;
import top.tobyprime.mcedia_mtv.client.channel.MtvHostGuard;
import top.tobyprime.mcedia_mtv.client.worldui.WorldUiScreenRaycast;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class EntityPlayerHandle {
    private static final Logger LOGGER = LoggerFactory.getLogger(EntityPlayerHandle.class);
    private static final Identifier DEFAULT_BACKGROUND_TEXTURE = Identifier.fromNamespaceAndPath("mcedia", "textures/gui/idle_screen.png");
    private static final float DEFAULT_SCREEN_WIDTH = 1.6F;
    private static final float DEFAULT_SCREEN_HEIGHT = 0.9F;

    private final ItemDisplay display;
    private final Map<String, RuntimePeripheralHandle> runtimePeripherals = new LinkedHashMap<>();
    private final ChannelAttachment<ClientChannelSession> channel = new ChannelAttachment<>(
            new ChannelAttachment.Binder<>() {
                @Override
                public @Nullable ClientChannelSession attach(String channelId) {
                    return ClientChannelPlaybackManager.getInstance().attach(channelId);
                }

                @Override
                public void detach(String channelId) {
                    ClientChannelPlaybackManager.getInstance().detach(channelId);
                }

                @Override
                public void detachForPowerOff(String channelId) {
                    ClientChannelPlaybackManager.getInstance().detachForPowerOff(channelId);
                }
            },
            new ChannelAttachment.Listener<>() {
                @Override
                public void beforeRelease(ClientChannelSession session) {
                    detachPeripheralsFromHost(session.getHost());
                }

                @Override
                public void afterAttach(ClientChannelSession session) {
                    reattachPeripherals();
                    releaseStandbyHost();
                }

                @Override
                public void afterPowerOff() {
                    attachPeripheralsToStandbyHost();
                }
            });

    /** Created on the first power-off that needs it; most TVs never do. */
    private @Nullable PlayerHost standbyHost;
    private boolean missingHostConfigLogged;

    // Change detection: re-parse NBT and re-apply peripherals only when the
    // (immutable) custom data instance or the host pose actually changed.
    private @Nullable CustomData lastCustomData;
    private @Nullable HostConfig parsedConfig;
    private double lastX = Double.NaN;
    private double lastY = Double.NaN;
    private double lastZ = Double.NaN;
    private float lastYaw = Float.NaN;
    private float lastPitch = Float.NaN;
    private boolean lastInRange;
    private @Nullable List<WorldUiScreen> worldUiScreensCache;

    public EntityPlayerHandle(ItemDisplay display) {
        this.display = display;
    }

    /**
     * Applies the host display's config. Idle TVs cost a reference comparison
     * plus five primitive comparisons per tick (and a distance check only when
     * {@code max_active_range} is set).
     *
     * @return true when anything visible to the world UI may have changed
     */
    public boolean tick() {
        try {
            var customData = MtvHostConfigProbe.customData(display);
            boolean dataChanged = parsedConfig == null || customData != lastCustomData;
            if (dataChanged) {
                parsedConfig = readConfig(customData);
                lastCustomData = customData;
            }
            double x = display.getX();
            double y = display.getY();
            double z = display.getZ();
            float yaw = display.getYRot();
            float pitch = display.getXRot();
            boolean poseChanged = x != lastX || y != lastY || z != lastZ || yaw != lastYaw || pitch != lastPitch;
            var config = parsedConfig;
            boolean inRange = isWithinActiveRange(config.maxActiveRange());
            if (!dataChanged && !poseChanged && inRange == lastInRange) {
                return false;
            }
            lastX = x;
            lastY = y;
            lastZ = z;
            lastYaw = yaw;
            lastPitch = pitch;
            lastInRange = inRange;
            worldUiScreensCache = null;

            channel.sync(config.powered() && inRange, config.channelId());
            if (dataChanged || poseChanged) {
                syncPeripherals(config.masterVolume(), config.peripherals());
            }
            return true;
        } catch (Exception e) {
            LOGGER.warn("Error ticking item display player id={}", display.getId(), e);
            // Force a full re-evaluation next tick instead of caching a half-applied state.
            parsedConfig = null;
            worldUiScreensCache = null;
            return true;
        }
    }

    private void syncPeripherals(float masterVolume, List<PeripheralConfig> desiredPeripherals) {
        if (desiredPeripherals.isEmpty() && !runtimePeripherals.isEmpty()) {
            LOGGER.info(
                    "MTV host config resolved to empty peripheral list while runtimes still exist: entityId={}, uuid={}, runtimeCount={}, channelId={}",
                    display.getId(),
                    display.getUUID(),
                    runtimePeripherals.size(),
                    channel.channelId()
            );
        }

        var nextIds = new LinkedHashSet<String>();
        for (var peripheral : desiredPeripherals) {
            String id = peripheral.id();
            nextIds.add(id);

            var runtime = runtimePeripherals.get(id);
            boolean created = false;
            if (runtime == null || runtime.kind() != peripheral.kind()) {
                if (runtime != null) {
                    destroyRuntimePeripheral(runtime);
                    runtimePeripherals.remove(id);
                }
                runtime = createRuntimePeripheral(peripheral);
                if (runtime == null) {
                    continue;
                }
                runtimePeripherals.put(id, runtime);
                created = true;
            }

            applyPeripheralConfig(runtime, peripheral, masterVolume);
            if (created) {
                assignRuntimePeripheral(runtime);
            }
        }

        var staleIds = new LinkedHashSet<>(runtimePeripherals.keySet());
        staleIds.removeAll(nextIds);
        for (var id : staleIds) {
            var runtime = runtimePeripherals.remove(id);
            if (runtime != null) {
                destroyRuntimePeripheral(runtime);
            }
        }
    }

    private void reattachPeripherals() {
        for (var runtime : runtimePeripherals.values()) {
            assignRuntimePeripheral(runtime);
        }
    }

    private void detachPeripheralsFromHost(PlayerHost host) {
        for (var runtime : runtimePeripherals.values()) {
            switch (runtime) {
                case ScreenRuntimeHandle screenRuntime -> host.removePeripheral(screenRuntime.screen());
                case SpeakerRuntimeHandle speakerRuntime -> host.removePeripheral(speakerRuntime.speaker());
            }
        }
    }

    private void attachPeripheralsToStandbyHost() {
        boolean hasScreen = false;
        for (var runtime : runtimePeripherals.values()) {
            if (runtime instanceof ScreenRuntimeHandle) {
                hasScreen = true;
                break;
            }
        }
        if (!hasScreen) {
            return;
        }
        if (standbyHost == null) {
            standbyHost = MediaPlayerHostManager.get().createHost();
        }
        var standbyHostId = MediaPlayerHostManager.get().getHostId(standbyHost);
        if (standbyHostId == null) {
            return;
        }
        for (var runtime : runtimePeripherals.values()) {
            if (runtime instanceof ScreenRuntimeHandle screenRuntime) {
                MediaPlayerHostManager.get().assignPeripheralToHost(standbyHostId, screenRuntime.screen());
            }
        }
    }

    /**
     * Drops the idle standby host once the screens moved to a channel host
     * (assignPeripheralToHost already detached them from it); a later power-off
     * creates a fresh one on demand.
     */
    private void releaseStandbyHost() {
        if (standbyHost == null) {
            return;
        }
        MtvHostGuard.requestDestroy(standbyHost);
        standbyHost = null;
    }

    private void assignRuntimePeripheral(RuntimePeripheralHandle runtime) {
        var session = channel.session();
        if (session == null) {
            return;
        }
        var hostId = MediaPlayerHostManager.get().getHostId(session.getHost());
        if (hostId == null) {
            return;
        }
        switch (runtime) {
            case ScreenRuntimeHandle screenRuntime -> MediaPlayerHostManager.get().assignPeripheralToHost(hostId, screenRuntime.screen());
            case SpeakerRuntimeHandle speakerRuntime -> MediaPlayerHostManager.get().assignPeripheralToHost(hostId, speakerRuntime.speaker());
        }
    }

    private @Nullable RuntimePeripheralHandle createRuntimePeripheral(PeripheralConfig config) {
        var level = Minecraft.getInstance().level;
        if (level == null) {
            return null;
        }

        return switch (config.kind()) {
            case SCREEN -> {
                var screen = new MtvScreenPeripheral(level);
                LOGGER.info("Create MTV screen runtime: hostEntityId={}, hostUuid={}, runtimeId={}", display.getId(), display.getUUID(), config.id());
                yield new ScreenRuntimeHandle(config.id(), screen);
            }
            case SPEAKER -> {
                var speaker = new SpeakerPeripheral(level);
                speaker.setMaxRange(SpeakerPeripheral.DEFAULT_MAX_RANGE);
                LOGGER.info("Create MTV speaker runtime: hostEntityId={}, hostUuid={}, runtimeId={}", display.getId(), display.getUUID(), config.id());
                yield new SpeakerRuntimeHandle(config.id(), speaker);
            }
        };
    }

    private void applyPeripheralConfig(RuntimePeripheralHandle runtime, PeripheralConfig peripheral, float masterVolume) {
        switch (runtime) {
            case ScreenRuntimeHandle screenRuntime when peripheral instanceof ScreenPeripheralConfig screenConfig ->
                    applyScreenConfig(screenRuntime.screen(), screenConfig);
            case SpeakerRuntimeHandle speakerRuntime when peripheral instanceof SpeakerPeripheralConfig speakerConfig ->
                    applySpeakerConfig(speakerRuntime.speaker(), speakerConfig, masterVolume);
            default -> {
            }
        }
    }

    private void applyScreenConfig(MtvScreenPeripheral screen, ScreenPeripheralConfig config) {
        var transform = computeTransform(config);
        screen.setPos(transform.position().x(), transform.position().y(), transform.position().z());
        screen.setWorldRotation(transform.rotation());
        screen.setMinBrightness(config.minBrightness());
        screen.setFillMode(config.fillMode());
        screen.setBackgroundTextureId(config.backgroundTextureId());
        screen.setDanmakuVisible(config.danmakuVisible());
        // MTV renders its own interactive timeline, including for entities saved before the migration.
        screen.setProgressBarVisible(false);

        float width = config.width() > 0.0F ? config.width() : DEFAULT_SCREEN_WIDTH;
        float height = config.height() > 0.0F ? config.height() : DEFAULT_SCREEN_HEIGHT;
        screen.setScreenSize(width, height);
    }

    private void applySpeakerConfig(SpeakerPeripheral speaker, SpeakerPeripheralConfig config, float masterVolume) {
        var transform = computeTransform(config);
        speaker.setPos(transform.position().x(), transform.position().y(), transform.position().z());
        speaker.setMaxRange(config.maxRange());
        speaker.setVolume(config.volume() * masterVolume);
        speaker.setAudioChannelMode(parseChannelMode(config.channelMode()));
    }

    private static SpeakerAudioChannelMode parseChannelMode(String mode) {
        return switch (mode) {
            case "left" -> SpeakerAudioChannelMode.LEFT;
            case "right" -> SpeakerAudioChannelMode.RIGHT;
            default -> SpeakerAudioChannelMode.MIX;
        };
    }

    private TransformState computeTransform(PeripheralConfig config) {
        var hostRotation = new Quaternionf()
                .rotateY((float) Math.toRadians(-display.getYRot()))
                .rotateX((float) Math.toRadians(-display.getXRot()));
        var finalRotation = new Quaternionf(hostRotation);

        if (config.offsetRx() != 0.0F || config.offsetRy() != 0.0F || config.offsetRz() != 0.0F || config.offsetRw() != 0.0F) {
            var rotOffset = new Quaternionf(config.offsetRx(), config.offsetRy(), config.offsetRz(), config.offsetRw()).normalize();
            finalRotation.mul(rotOffset);
        }

        var localOffset = new Vector3f(config.offsetX(), config.offsetY(), config.offsetZ());
        if (localOffset.x() != 0.0F || localOffset.y() != 0.0F || localOffset.z() != 0.0F) {
            hostRotation.transform(localOffset);
        }

        var pos = display.position();
        return new TransformState(
                new Vector3d(
                        pos.x() + localOffset.x(),
                        pos.y() + localOffset.y(),
                        pos.z() + localOffset.z()
                ),
                finalRotation
        );
    }

    private HostConfig readConfig(@Nullable CustomData customData) {
        if (customData == null || customData.isEmpty()) {
            if (!missingHostConfigLogged) {
                LOGGER.info("MTV host display custom data became empty: entityId={}, uuid={}", display.getId(), display.getUUID());
                missingHostConfigLogged = true;
            }
            return HostConfig.DEFAULT;
        }

        var tag = customData.copyTag();
        var configTag = tag.getCompoundOrEmpty(EntityPlayerManager.ENTITY_CONFIG_KEY);
        if (configTag.isEmpty()) {
            configTag = tag.getCompoundOrEmpty(EntityPlayerManager.CONFIG_KEY);
        }
        if (configTag.isEmpty()) {
            configTag = tag.getCompoundOrEmpty(EntityPlayerManager.LEGACY_CONFIG_KEY);
        }
        if (configTag.isEmpty()) {
            if (!missingHostConfigLogged) {
                LOGGER.info("MTV host display lost player config compound: entityId={}, uuid={}", display.getId(), display.getUUID());
                missingHostConfigLogged = true;
            }
            return HostConfig.DEFAULT;
        }

        if (missingHostConfigLogged) {
            LOGGER.info("MTV host display config recovered: entityId={}, uuid={}", display.getId(), display.getUUID());
            missingHostConfigLogged = false;
        }

        String boundChannelId = null;
        var bindingTag = tag.getCompoundOrEmpty("channel_binding");
        if (!bindingTag.isEmpty()) {
            String bindingType = bindingTag.getStringOr("type", "self");
            if ("broadcast".equalsIgnoreCase(bindingType)) {
                boundChannelId = bindingTag.getStringOr("channel_id", "");
                if (boundChannelId != null && boundChannelId.isBlank()) {
                    boundChannelId = null;
                }
            } else if ("self".equalsIgnoreCase(bindingType)) {
                boundChannelId = "self:" + display.getUUID();
            } else {
                boundChannelId = bindingTag.getStringOr("channel_id", "");
                if (boundChannelId != null && boundChannelId.isBlank()) {
                    boundChannelId = null;
                }
            }
        }
        if (boundChannelId == null) {
            boundChannelId = "self:" + display.getUUID();
        }

        boolean powered = configTag.getBooleanOr("powered", true);
        float maxActiveRange = Math.max(0.0F, configTag.getFloatOr("max_active_range", 0.0F));

        var peripherals = readPeripheralList(configTag.getListOrEmpty("peripherals"));
        float masterVolume = Math.max(0.0F, Math.min(1.0F, configTag.getFloatOr("master_volume", 1.0F)));
        return new HostConfig(powered, boundChannelId, masterVolume, maxActiveRange, peripherals);
    }

    private List<PeripheralConfig> readPeripheralList(ListTag peripheralsTag) {
        var result = new java.util.ArrayList<PeripheralConfig>();
        var usedIds = new LinkedHashSet<String>();

        for (int i = 0; i < peripheralsTag.size(); i++) {
            var peripheralTag = peripheralsTag.getCompoundOrEmpty(i);
            var peripheral = readPeripheral(peripheralTag, i, usedIds);
            if (peripheral != null) {
                result.add(peripheral);
            }
        }

        return List.copyOf(result);
    }

    private @Nullable PeripheralConfig readPeripheral(CompoundTag peripheralTag, int index, Set<String> usedIds) {
        String type = peripheralTag.getStringOr("type", "");
        PeripheralKind kind = PeripheralKind.fromString(type);
        if (kind == null) {
            LOGGER.warn("Ignore item display player peripheral with unknown type: {}", type);
            return null;
        }

        String id = peripheralTag.getStringOr("id", "");
        if (id.isBlank()) {
            id = kind.idPrefix() + "_" + index;
        }
        if (!usedIds.add(id)) {
            LOGGER.warn("Ignore duplicate item display player peripheral id: {}", id);
            return null;
        }

        float offsetX = peripheralTag.getFloatOr("offset_x", 0.0F);
        float offsetY = peripheralTag.getFloatOr("offset_y", 0.0F);
        float offsetZ = peripheralTag.getFloatOr("offset_z", 0.0F);
        float offsetRx = peripheralTag.getFloatOr("offset_rx", 0.0F);
        float offsetRy = peripheralTag.getFloatOr("offset_ry", 0.0F);
        float offsetRz = peripheralTag.getFloatOr("offset_rz", 0.0F);
        float offsetRw = peripheralTag.getFloatOr("offset_rw", 1.0F);

        return switch (kind) {
            case SCREEN -> new ScreenPeripheralConfig(
                    id,
                    offsetX,
                    offsetY,
                    offsetZ,
                    offsetRx,
                    offsetRy,
                    offsetRz,
                    offsetRw,
                    peripheralTag.getIntOr("min_brightness", 8),
                    peripheralTag.getFloatOr("width", 0.0F),
                    peripheralTag.getFloatOr("height", 0.0F),
                    parseFillMode(peripheralTag.getStringOr("fill_mode", "keep_aspect_cover")),
                    parseBackgroundTexture(peripheralTag.getStringOr("background_texture", "")),
                    peripheralTag.getBooleanOr("danmaku_visible", true),
                    peripheralTag.getBooleanOr("progress_bar_visible", true)
            );
            case SPEAKER -> new SpeakerPeripheralConfig(
                    id,
                    offsetX,
                    offsetY,
                    offsetZ,
                    offsetRx,
                    offsetRy,
                    offsetRz,
                    offsetRw,
                    peripheralTag.getFloatOr("max_range", SpeakerPeripheral.DEFAULT_MAX_RANGE),
                    peripheralTag.getFloatOr("volume", 1.0F),
                    peripheralTag.getStringOr("channel_mode", "mix")
            );
        };
    }

    private static ScreenFillMode parseFillMode(String value) {
        return switch (value) {
            case "fill", "FILL" -> ScreenFillMode.FILL;
            case "keep_aspect_fit" -> ScreenFillMode.KEEP_ASPECT_FIT;
            default -> ScreenFillMode.KEEP_ASPECT_COVER;
        };
    }

    private static @Nullable Identifier parseBackgroundTexture(String value) {
        if (value == null || value.isBlank()) {
            return DEFAULT_BACKGROUND_TEXTURE;
        }
        var id = Identifier.tryParse(value);
        return id != null ? id : DEFAULT_BACKGROUND_TEXTURE;
    }

    private boolean isWithinActiveRange(float maxActiveRange) {
        if (maxActiveRange <= 0.0F) {
            return true;
        }
        var clientPlayer = Minecraft.getInstance().player;
        if (clientPlayer == null || clientPlayer.level() != display.level()) {
            return false;
        }
        double maxDistanceSquared = maxActiveRange * maxActiveRange;
        return clientPlayer.distanceToSqr(display) <= maxDistanceSquared;
    }

    public void destroy(String reason) {
        LOGGER.info(
                "Destroy MTV handle: entityId={}, uuid={}, reason={}, runtimeCount={}, channelId={}",
                display.getId(),
                display.getUUID(),
                reason,
                runtimePeripherals.size(),
                channel.channelId()
        );
        if (standbyHost != null) {
            standbyHost.clearPeripherals();
            MtvHostGuard.requestDestroy(standbyHost);
            standbyHost = null;
        }
        // Gives back only a reference this handle still holds: a powered-off or
        // out-of-range TV already returned it and must not detach a second time.
        channel.release();
        destroyAllRuntimePeripherals();
        worldUiScreensCache = null;
        parsedConfig = null;
        lastCustomData = null;
    }

    public @Nullable String getChannelId() {
        return channel.channelId();
    }

    /**
     * A render/input snapshot derived from the runtime screen peripheral itself,
     * so raycast, video layer and control overlay share one geometry.  The plane
     * is centred on the video quad (peripheral anchor plus half its height), not
     * on the anchor, because the core renderer draws the quad hanging upward
     * from the anchor.  Unpowered screens stay in the list so the MTV renderer
     * can keep drawing the idle background; interaction filters them out.
     * Cached until the next tick that changes config, pose or power.
     */
    public List<WorldUiScreen> worldUiScreens() {
        var cached = worldUiScreensCache;
        if (cached != null) {
            return cached;
        }
        if (runtimePeripherals.isEmpty()) {
            worldUiScreensCache = List.of();
            return worldUiScreensCache;
        }
        var screens = new java.util.ArrayList<WorldUiScreen>(runtimePeripherals.size());
        var channelId = channel.channelId();
        boolean powered = channel.powered();
        for (var runtime : runtimePeripherals.values()) {
            if (!(runtime instanceof ScreenRuntimeHandle screenRuntime)) {
                continue;
            }
            var screen = screenRuntime.screen();
            float width = screen.getScreenWidth();
            float height = screen.getScreenHeight();
            var rotation = screen.getWorldRotation();
            var right = rotation.transform(new Vector3f(1.0F, 0.0F, 0.0F));
            var up = rotation.transform(new Vector3f(0.0F, 1.0F, 0.0F));
            // Core's video layer offsets the quad by half its height along the world Y axis
            // and then rotates around that point (PoseStack.translate happens before mulPose),
            // so the quad's centre is anchor + (0, h/2, 0), not anchor + R·(0, h/2, 0). The
            // UI plane must share that centre or it detaches from the video under pitch/roll.
            // Double precision keeps the centre exact at large world coordinates.
            var center = new Vector3d(
                    screen.getPosition().x,
                    screen.getPosition().y + height * 0.5F,
                    screen.getPosition().z
            );
            screens.add(new WorldUiScreen(display.getUUID(), screenRuntime.id(), channelId, powered, screen,
                    new WorldUiScreenRaycast.Screen(screenRuntime.id(), center, right, up, width, height)));
        }
        worldUiScreensCache = List.copyOf(screens);
        return worldUiScreensCache;
    }

    private void destroyRuntimePeripheral(RuntimePeripheralHandle runtime) {
        switch (runtime) {
            case ScreenRuntimeHandle screenRuntime -> {
                LOGGER.info(
                        "Destroy MTV screen runtime: hostEntityId={}, hostUuid={}, runtimeId={}",
                        display.getId(),
                        display.getUUID(),
                        runtime.id()
                );
                screenRuntime.screen().close();
            }
            case SpeakerRuntimeHandle speakerRuntime -> {
                LOGGER.info(
                        "Destroy MTV speaker runtime: hostEntityId={}, hostUuid={}, runtimeId={}",
                        display.getId(),
                        display.getUUID(),
                        runtime.id()
                );
                speakerRuntime.speaker().close();
            }
        }
    }

    private void destroyAllRuntimePeripherals() {
        for (var runtime : runtimePeripherals.values()) {
            destroyRuntimePeripheral(runtime);
        }
        runtimePeripherals.clear();
    }

    private record HostConfig(
            boolean powered,
            @Nullable String channelId,
            float masterVolume,
            float maxActiveRange,
            List<PeripheralConfig> peripherals
    ) {
        private static final HostConfig DEFAULT = new HostConfig(true, null, 1.0F, 0.0F, List.of());
    }

    private sealed interface PeripheralConfig permits ScreenPeripheralConfig, SpeakerPeripheralConfig {
        String id();

        PeripheralKind kind();

        float offsetX();

        float offsetY();

        float offsetZ();

        float offsetRx();

        float offsetRy();

        float offsetRz();

        float offsetRw();
    }

    private record ScreenPeripheralConfig(
            String id,
            float offsetX,
            float offsetY,
            float offsetZ,
            float offsetRx,
            float offsetRy,
            float offsetRz,
            float offsetRw,
            int minBrightness,
            float width,
            float height,
            ScreenFillMode fillMode,
            @Nullable Identifier backgroundTextureId,
            boolean danmakuVisible,
            boolean progressBarVisible
    ) implements PeripheralConfig {
        @Override
        public PeripheralKind kind() {
            return PeripheralKind.SCREEN;
        }
    }

    private record SpeakerPeripheralConfig(
            String id,
            float offsetX,
            float offsetY,
            float offsetZ,
            float offsetRx,
            float offsetRy,
            float offsetRz,
            float offsetRw,
            float maxRange,
            float volume,
            String channelMode
    ) implements PeripheralConfig {
        @Override
        public PeripheralKind kind() {
            return PeripheralKind.SPEAKER;
        }
    }

    private enum PeripheralKind {
        SCREEN("screen"),
        SPEAKER("speaker");

        private final String idPrefix;

        PeripheralKind(String idPrefix) {
            this.idPrefix = idPrefix;
        }

        public String idPrefix() {
            return idPrefix;
        }

        public static @Nullable PeripheralKind fromString(String value) {
            return switch (value) {
                case "screen" -> SCREEN;
                case "speaker" -> SPEAKER;
                default -> null;
            };
        }
    }

    private sealed interface RuntimePeripheralHandle permits ScreenRuntimeHandle, SpeakerRuntimeHandle {
        String id();

        PeripheralKind kind();
    }

    private record ScreenRuntimeHandle(String id, MtvScreenPeripheral screen) implements RuntimePeripheralHandle {
        @Override
        public PeripheralKind kind() {
            return PeripheralKind.SCREEN;
        }
    }

    private record SpeakerRuntimeHandle(String id, SpeakerPeripheral speaker) implements RuntimePeripheralHandle {
        @Override
        public PeripheralKind kind() {
            return PeripheralKind.SPEAKER;
        }
    }

    private record TransformState(Vector3d position, Quaternionf rotation) {
    }

    public record WorldUiScreen(UUID mtvUuid, String screenId, String channelId, boolean powered,
                                MtvScreenPeripheral peripheral, WorldUiScreenRaycast.Screen plane) {
    }
}
