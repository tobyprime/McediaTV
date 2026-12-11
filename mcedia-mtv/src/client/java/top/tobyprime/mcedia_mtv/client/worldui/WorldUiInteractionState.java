package top.tobyprime.mcedia_mtv.client.worldui;

import top.tobyprime.mcedia_mtv.client.channel.worldui.WorldUiControlArgument;
import top.tobyprime.mcedia_mtv.client.channel.worldui.WorldUiControlOperation;
import top.tobyprime.mcedia_mtv.client.channel.worldui.WorldUiControlRequest;
import top.tobyprime.mcedia_mtv.client.channel.worldui.WorldUiRequestIds;

import java.util.Objects;
import java.util.UUID;

/** Keeps local hover, expansion and drag state independent of Minecraft mappings. */
public final class WorldUiInteractionState {
    private final ControlSender sender;

    private Target expandedTarget;
    private Drag activeDrag = Drag.NONE;
    private float dragU;
    private float dragV;
    private long dragDurationUs;
    private int speedIndex;
    private String playOrderMode = "SEQUENTIAL";
    private float masterVolume = 1.0F;
    private float savedVolume = 1.0F;
    private boolean danmakuVisible = true;

    public WorldUiInteractionState(ControlSender sender) {
        this.sender = Objects.requireNonNull(sender, "sender");
    }

    public boolean isExpanded(Target target) {
        return sameScreen(target, expandedTarget);
    }

    /** Refreshes the revision carried by later controls without changing the expanded screen. */
    public void refreshTarget(Target target) {
        if (sameScreen(target, expandedTarget)) {
            expandedTarget = target;
        }
    }

    public void setPlayOrderMode(String mode) {
        if (mode != null && !mode.isBlank()) playOrderMode = mode;
    }

    public void setMasterVolume(float volume) {
        if (!Float.isFinite(volume)) return;
        masterVolume = Math.max(0.0F, Math.min(1.0F, volume));
        if (masterVolume > 0.0F) savedVolume = masterVolume;
    }

    public void setDanmakuVisible(boolean visible) {
        danmakuVisible = visible;
    }

    public void onPrimaryPress(Target target, WorldUiHit hit, float u, float v, long durationUs) {
        if (target == null || hit == null) {
            return;
        }
        if (hit.isToggle()) {
            toggle(target);
            return;
        }
        if (!isExpanded(target)) {
            return;
        }
        dragU = clamp(u);
        dragV = clamp(v);
        dragDurationUs = Math.max(0L, durationUs);
        activeDrag = switch (hit.kind()) {
            case SEEK -> Drag.SEEK;
            case VOLUME -> Drag.VOLUME;
            case BRIGHTNESS -> Drag.BRIGHTNESS;
            default -> Drag.NONE;
        };
        if (activeDrag == Drag.NONE) {
            sendImmediate(target, hit, durationUs);
        }
    }

    public void onPointerMove(float u, float v) {
        if (activeDrag == Drag.NONE) {
            return;
        }
        dragU = clamp(u);
        dragV = clamp(v);
    }

    public void onPrimaryRelease(float u, float v, long durationUs) {
        if (activeDrag == Drag.NONE || expandedTarget == null) {
            return;
        }
        dragU = clamp(u);
        dragV = clamp(v);
        if (activeDrag == Drag.SEEK) {
            send(expandedTarget, dragU, dragV, WorldUiControlOperation.SEEK_ABSOLUTE,
                    new WorldUiControlArgument.PositionUs(Math.round(Math.max(0L, durationUs) * WorldUiLayout.seekFraction(dragU))));
        } else if (activeDrag == Drag.BRIGHTNESS) {
            send(expandedTarget, dragU, dragV, WorldUiControlOperation.SET_BRIGHTNESS,
                    new WorldUiControlArgument.Scalar(Math.round(15.0F * WorldUiLayout.brightnessFraction(dragV))));
        } else {
            send(expandedTarget, dragU, dragV, WorldUiControlOperation.SET_MASTER_VOLUME,
                    new WorldUiControlArgument.Scalar(WorldUiLayout.volumeFraction(dragV)));
        }
        activeDrag = Drag.NONE;
    }

    /**
     * Finalizes a drag when the pointer left the screen before mouse release.
     * The last local preview is still authoritative for this client gesture;
     * no additional hover or network update is required.
     */
    public void onPrimaryRelease() {
        onPrimaryRelease(dragU, dragV, dragDurationUs);
    }

    public void collapse() {
        if (expandedTarget != null) {
            sender.unwatch(expandedTarget);
        }
        expandedTarget = null;
        activeDrag = Drag.NONE;
    }

    /** Abandons an in-progress drag without sending its final value (input was interrupted). */
    public void cancelDrag() {
        activeDrag = Drag.NONE;
    }

    /** Drops the expanded target without an unwatch packet, for connection teardown. */
    public void reset() {
        expandedTarget = null;
        activeDrag = Drag.NONE;
    }

    private void toggle(Target target) {
        if (sameScreen(target, expandedTarget)) {
            collapse();
            return;
        }
        collapse();
        expandedTarget = target;
        sender.watch(target);
    }

    private void sendImmediate(Target target, WorldUiHit hit, long durationUs) {
        WorldUiControlOperation operation = switch (hit.kind()) {
            case TOGGLE_PAUSE -> WorldUiControlOperation.TOGGLE_PAUSE;
            case NEXT -> WorldUiControlOperation.NEXT;
            case PREVIOUS -> WorldUiControlOperation.PREVIOUS;
            case SPEED -> WorldUiControlOperation.SET_SPEED;
            case MUTE -> WorldUiControlOperation.SET_MASTER_VOLUME;
            case DANMAKU -> WorldUiControlOperation.SET_DANMAKU_VISIBLE;
            case PLAYLIST_ITEM -> WorldUiControlOperation.PLAY_INDEX;
            case REMOVE_ITEM -> WorldUiControlOperation.REMOVE;
            case MOVE_FRONT -> WorldUiControlOperation.MOVE_FRONT;
            case MOVE_BACK -> WorldUiControlOperation.MOVE_BACK;
            case MOVE_UP -> WorldUiControlOperation.MOVE_UP;
            case MOVE_DOWN -> WorldUiControlOperation.MOVE_DOWN;
            case CLEAR_PLAYLIST -> WorldUiControlOperation.CLEAR;
            case SET_PLAY_ORDER -> WorldUiControlOperation.SET_PLAY_ORDER;
            default -> null;
        };
        if (operation != null) {
            WorldUiControlArgument argument = switch (hit.kind()) {
                case PLAYLIST_ITEM, REMOVE_ITEM, MOVE_FRONT, MOVE_BACK, MOVE_UP, MOVE_DOWN -> new WorldUiControlArgument.PlaylistIndex(hit.index());
                case SET_PLAY_ORDER -> new WorldUiControlArgument.PlayOrderMode(nextPlayOrderMode());
                case SPEED -> new WorldUiControlArgument.Scalar(nextSpeed());
                case MUTE -> new WorldUiControlArgument.Scalar(masterVolume <= 0.0F ? savedVolume : 0.0F);
                case DANMAKU -> new WorldUiControlArgument.BooleanValue(!danmakuVisible);
                default -> WorldUiControlArgument.None.INSTANCE;
            };
            send(target, dragU, dragV, operation, argument);
        }
    }

    private float nextSpeed() {
        float[] speeds = {0.5F, 1.0F, 1.5F, 2.0F};
        float value = speeds[speedIndex % speeds.length];
        speedIndex++;
        return value;
    }

    private String nextPlayOrderMode() {
        String next = switch (playOrderMode) {
            case "SEQUENTIAL" -> "SHUFFLE";
            case "SHUFFLE" -> "LOOP_ALL";
            case "LOOP_ALL" -> "LOOP_ONE";
            case "LOOP_ONE" -> "CURRENT_ONLY";
            default -> "SEQUENTIAL";
        };
        playOrderMode = next;
        return next;
    }

    private void send(Target target, float u, float v, WorldUiControlOperation operation, WorldUiControlArgument argument) {
        sender.send(new WorldUiControlRequest(target.mtvUuid(), target.screenId(), target.channelId(), WorldUiRequestIds.next(),
                target.revision(), u, v, operation, argument));
    }

    private static float clamp(float value) {
        return Float.isFinite(value) ? Math.max(0.0F, Math.min(1.0F, value)) : 0.0F;
    }

    private static boolean sameScreen(Target first, Target second) {
        return first != null && second != null
                && first.mtvUuid().equals(second.mtvUuid())
                && first.screenId().equals(second.screenId())
                && first.channelId().equals(second.channelId());
    }

    public record Target(UUID mtvUuid, String screenId, String channelId, long revision) {
        public Target {
            Objects.requireNonNull(mtvUuid, "mtvUuid");
            if (screenId == null || screenId.isBlank() || channelId == null || channelId.isBlank() || revision < 0L) {
                throw new IllegalArgumentException("target fields are invalid");
            }
        }
    }

    public interface ControlSender {
        void send(WorldUiControlRequest request);

        void watch(Target target);

        void unwatch(Target target);
    }

    private enum Drag {
        NONE,
        SEEK,
        VOLUME,
        BRIGHTNESS
    }
}
