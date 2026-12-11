package top.tobyprime.mcedia_mtv.client.mixin;

import net.minecraft.client.renderer.entity.DisplayRenderer;
import net.minecraft.client.renderer.entity.state.ItemDisplayEntityRenderState;
import net.minecraft.world.entity.Display.ItemDisplay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.tobyprime.mcedia_mtv.client.entityplayer.EntityPlayerManager;

@Mixin(DisplayRenderer.ItemDisplayRenderer.class)
public class MixinItemDisplayRenderer {
    /**
     * Hides the carrier item of tracked MTV hosts. Runs for every item display every
     * frame, so it is a map lookup (or a single isEmpty() with no MTV around) and never
     * touches NBT; displays owned by other plugins are left alone.
     */
    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void clearItemForMcediaDisplay(ItemDisplay entity, ItemDisplayEntityRenderState state, float partialTicks, CallbackInfo ci) {
        if (EntityPlayerManager.getInstance().isTracked(entity)) {
            state.item.clear();
        }
    }
}
