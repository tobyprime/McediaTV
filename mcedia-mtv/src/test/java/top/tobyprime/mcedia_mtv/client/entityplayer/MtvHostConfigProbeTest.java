package top.tobyprime.mcedia_mtv.client.entityplayer;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.item.component.CustomData;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MtvHostConfigProbeTest {
    private static CompoundTag mtvRoot() {
        var entityConfig = new CompoundTag();
        entityConfig.put(MtvHostConfigProbe.PERIPHERALS_KEY, new ListTag());
        var root = new CompoundTag();
        root.putInt(MtvHostConfigProbe.SCHEMA_VERSION_KEY, 6);
        root.put(EntityPlayerManager.ENTITY_CONFIG_KEY, entityConfig);
        return root;
    }

    @Test
    void recognisesThePluginSchemaAndLegacyRoots() {
        assertTrue(MtvHostConfigProbe.isMtvConfig(mtvRoot()));

        var legacy = new CompoundTag();
        legacy.put(EntityPlayerManager.LEGACY_CONFIG_KEY, new CompoundTag());
        assertTrue(MtvHostConfigProbe.isMtvConfig(legacy));

        var bound = new CompoundTag();
        bound.put(EntityPlayerManager.ENTITY_CONFIG_KEY, new CompoundTag());
        bound.put(MtvHostConfigProbe.CHANNEL_BINDING_KEY, new CompoundTag());
        assertTrue(MtvHostConfigProbe.isMtvConfig(bound));
    }

    @Test
    void bareEntityConfigFromAnotherPluginIsIgnored() {
        var foreign = new CompoundTag();
        var config = new CompoundTag();
        config.putString("model", "statue");
        foreign.put(EntityPlayerManager.ENTITY_CONFIG_KEY, config);
        assertFalse(MtvHostConfigProbe.isMtvConfig(foreign));

        var wrongType = new CompoundTag();
        wrongType.putString(EntityPlayerManager.ENTITY_CONFIG_KEY, "not a compound");
        wrongType.putInt(MtvHostConfigProbe.SCHEMA_VERSION_KEY, 6);
        assertFalse(MtvHostConfigProbe.isMtvConfig(wrongType));

        assertFalse(MtvHostConfigProbe.isMtvConfig(new CompoundTag()));
        assertFalse(MtvHostConfigProbe.isMtvConfig(null));
    }

    @Test
    void reparsesOnlyWhenTheCustomDataInstanceChanges() {
        var probe = new MtvHostConfigProbe();
        var mtv = CustomData.of(mtvRoot());

        assertTrue(probe.test(mtv));
        assertTrue(probe.test(mtv));
        assertFalse(probe.test((CustomData) null));
        assertFalse(probe.test(CustomData.EMPTY));
        assertTrue(probe.test(CustomData.of(mtvRoot())));
    }
}
