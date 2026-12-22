package top.tobyprime.mcedia_mtv.client.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.tobyprime.mcedia_mtv.client.worldui.MtvWorldUiInputHook;

/**
 * Routes left clicks to the MTV world UI before vanilla attacks. The press is
 * decided synchronously at {@code startAttack} (once per queued click), so fast
 * taps that never show up as "held" at a tick boundary still hit the UI instead
 * of the block behind the screen.
 */
@Mixin(Minecraft.class)
public abstract class MixinMinecraftWorldUiInput {
    @Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
    private void mcediaMtv$consumeWorldUiAttack(CallbackInfoReturnable<Boolean> callback) {
        if (MtvWorldUiInputHook.onStartAttack((Minecraft) (Object) this)) {
            callback.setReturnValue(false);
        }
    }

    @Inject(method = "continueAttack", at = @At("HEAD"), cancellable = true)
    private void mcediaMtv$consumeHeldWorldUiAttack(boolean down, CallbackInfo callback) {
        if (MtvWorldUiInputHook.consumesAttack()) {
            callback.cancel();
        }
    }
}
