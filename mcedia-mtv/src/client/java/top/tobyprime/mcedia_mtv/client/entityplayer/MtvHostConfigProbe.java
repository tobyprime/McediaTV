package top.tobyprime.mcedia_mtv.client.entityplayer;

import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.entity.Display;
import net.minecraft.world.item.component.CustomData;
import org.jspecify.annotations.Nullable;

/**
 * Recognises MTV host displays without copying NBT on the hot path.
 *
 * <p>{@link CustomData} is immutable and replaced (never mutated) when the item
 * changes, so caching the last seen instance per display and re-parsing only
 * when the reference changes makes repeated checks a pointer comparison.
 */
public final class MtvHostConfigProbe {
    public static final String SCHEMA_VERSION_KEY = "schema_version";
    public static final String CHANNEL_BINDING_KEY = "channel_binding";
    public static final String PERIPHERALS_KEY = "peripherals";

    private @Nullable CustomData lastData;
    private boolean evaluated;
    private boolean mtv;

    /** True when the display currently carries an MTV host config. Cheap when unchanged. */
    public boolean test(Display.ItemDisplay display) {
        return test(customData(display));
    }

    boolean test(@Nullable CustomData data) {
        if (evaluated && data == lastData) {
            return mtv;
        }
        lastData = data;
        evaluated = true;
        mtv = data != null && !data.isEmpty() && isMtvConfig(data.copyTag());
        return mtv;
    }

    public static @Nullable CustomData customData(Display.ItemDisplay display) {
        var stack = display.getItemStack();
        return stack.isEmpty() ? null : stack.get(DataComponents.CUSTOM_DATA);
    }

    /**
     * MTV-specific structure check. A bare {@code entity_config} key is common
     * enough that other plugins may use it, so it only counts together with an
     * MTV marker: the schema version, a channel binding, or a peripheral list.
     * The legacy root keys are MTV-owned and accepted as-is.
     */
    public static boolean isMtvConfig(@Nullable CompoundTag root) {
        if (root == null || root.isEmpty()) {
            return false;
        }
        if (root.get(EntityPlayerManager.CONFIG_KEY) instanceof CompoundTag
                || root.get(EntityPlayerManager.LEGACY_CONFIG_KEY) instanceof CompoundTag) {
            return true;
        }
        if (!(root.get(EntityPlayerManager.ENTITY_CONFIG_KEY) instanceof CompoundTag entityConfig)) {
            return false;
        }
        return root.contains(SCHEMA_VERSION_KEY)
                || root.get(CHANNEL_BINDING_KEY) instanceof CompoundTag
                || entityConfig.get(PERIPHERALS_KEY) instanceof ListTag;
    }
}
