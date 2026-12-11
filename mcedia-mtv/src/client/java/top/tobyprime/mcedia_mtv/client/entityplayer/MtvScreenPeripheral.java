package top.tobyprime.mcedia_mtv.client.entityplayer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;
import top.tobyprime.mcedia.api.player.MediaPlay;
import top.tobyprime.mcedia.api.player.PlaybackState;
import top.tobyprime.mcedia_core.client.danmaku.runtime.PlayerScreenDanmakuSession;
import top.tobyprime.mcedia_core.client.player.MediaPlayerPeripheral;
import top.tobyprime.mcedia_core.client.player.PeripheralType;
import top.tobyprime.mcedia_core.client.player.PlayerHost;
import top.tobyprime.mcedia_core.client.player.ScreenPeripheral.ScreenFillMode;
import top.tobyprime.mcedia_core.client.renderer.MediaTextureImpl;
import top.tobyprime.mcedia_mtv.client.channel.MtvHostGuard;

/**
 * MTV-owned world screen peripheral.  Carries the same geometry and playback
 * data contract as core's {@code ScreenPeripheral} so the MTV renderer can draw
 * the whole screen (video, danmaku, status, controls) from one source of truth.
 * Deliberately not a {@code ScreenPeripheral}: core's shared renderer never
 * registers it, so there is no double draw, while the host's video decoder stays
 * active because this reports {@link PeripheralType#Screen}.
 */
public final class MtvScreenPeripheral implements MediaPlayerPeripheral, AutoCloseable {
    private static final float MIN_SIZE = 0.01F;

    private final Level level;
    private final Quaternionf worldRotation = new Quaternionf();
    private final PlayerScreenDanmakuSession danmakuSession = new PlayerScreenDanmakuSession();

    private Vec3 position = Vec3.ZERO;
    private float screenWidth = 1.0F;
    private float screenHeight = 1.0F;
    private int minBrightness = 8;
    private ScreenFillMode fillMode = ScreenFillMode.KEEP_ASPECT_COVER;
    private @Nullable Identifier backgroundTextureId = Identifier.fromNamespaceAndPath("mcedia", "textures/gui/idle_screen.png");
    private @Nullable PlayerHost host;
    private boolean danmakuVisible = true;
    private boolean progressBarVisible = true;
    private boolean closed;

    public MtvScreenPeripheral(Level level) {
        this.level = level;
    }

    public Level getLevel() {
        return level;
    }

    public Vec3 getPosition() {
        return position;
    }

    public void setPosition(Vec3 position) {
        this.position = position;
    }

    public void setPos(double x, double y, double z) {
        this.position = new Vec3(x, y, z);
    }

    public Quaternionf getWorldRotation() {
        return new Quaternionf(worldRotation);
    }

    public void setWorldRotation(Quaternionf rotation) {
        worldRotation.set(rotation);
    }

    public float getScreenWidth() {
        return screenWidth;
    }

    public float getScreenHeight() {
        return screenHeight;
    }

    public void setScreenSize(float width, float height) {
        screenWidth = Math.max(width, MIN_SIZE);
        screenHeight = Math.max(height, MIN_SIZE);
    }

    public ScreenFillMode getFillMode() {
        return fillMode;
    }

    public void setFillMode(@Nullable ScreenFillMode fillMode) {
        this.fillMode = fillMode == null ? ScreenFillMode.FILL : fillMode;
    }

    public void setMinBrightness(int minBrightness) {
        this.minBrightness = Mth.clamp(minBrightness, 0, 15);
    }

    public int getMinBrightness() {
        return minBrightness;
    }

    public @Nullable Identifier getBackgroundTextureId() {
        return backgroundTextureId;
    }

    public void setBackgroundTextureId(@Nullable Identifier backgroundTextureId) {
        this.backgroundTextureId = backgroundTextureId;
    }

    public @Nullable MediaTextureImpl getTexture() {
        var current = host;
        if (closed || current == null || MtvHostGuard.isClosing(current)) {
            return null;
        }
        try {
            var texture = current.getTexture();
            return texture instanceof MediaTextureImpl impl ? impl : null;
        } catch (IllegalStateException e) {
            // Core throws while a destroy is pending (e.g. hosts torn down by core itself on
            // disconnect); the frame simply draws the idle background instead of crashing.
            return null;
        }
    }

    public PlayerScreenDanmakuSession getDanmakuSession() {
        return danmakuSession;
    }

    public boolean isDanmakuVisible() {
        return danmakuVisible;
    }

    public void setDanmakuVisible(boolean danmakuVisible) {
        this.danmakuVisible = danmakuVisible;
        if (!danmakuVisible) {
            danmakuSession.clear();
        }
    }

    public boolean isProgressBarVisible() {
        return progressBarVisible;
    }

    public void setProgressBarVisible(boolean progressBarVisible) {
        this.progressBarVisible = progressBarVisible;
    }

    public @Nullable MediaPlay getMediaPlay() {
        return host == null ? null : host.getPlayer().getMedia();
    }

    public PlaybackState getPlaybackState() {
        return host == null ? PlaybackState.IDLE : host.getPlaybackState();
    }

    public @Nullable String getErrorMessage() {
        return host == null ? null : host.getErrorMessage();
    }

    public AABB getBoundingBox() {
        double halfWidth = screenWidth * 0.5F;
        return new AABB(
                position.x - halfWidth,
                position.y,
                position.z - halfWidth,
                position.x + halfWidth,
                position.y + screenHeight,
                position.z + halfWidth
        );
    }

    @Override
    public void setPlayerHost(@Nullable PlayerHost host) {
        this.host = host;
        if (host == null) {
            danmakuSession.clear();
        }
    }

    @Override
    public boolean isActive() {
        return true;
    }

    @Override
    public boolean isAlive() {
        return !closed && Minecraft.getInstance().level == level;
    }

    @Override
    public double getDistance() {
        var camera = Minecraft.getInstance().getCameraEntity();
        return camera == null ? Double.MAX_VALUE : camera.position().distanceToSqr(position);
    }

    @Override
    public PeripheralType getPeripheralType() {
        return PeripheralType.Screen;
    }

    @Override
    public boolean isVisible(@Nullable Frustum frustum) {
        return frustum == null || frustum.isVisible(getBoundingBox());
    }

    @Override
    public void close() {
        closed = true;
        host = null;
        danmakuSession.clear();
    }
}
