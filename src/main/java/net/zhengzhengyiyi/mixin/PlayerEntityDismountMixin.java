package net.zhengzhengyiyi.mixin;

import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Works around a Carpet bug: its {@code dontUnmountFromIfPermanentVehicle}
 * mixin injects into {@link PlayerEntity#shouldDismount} and calls
 * {@code getVehicle().isPermanentVehicle()} without a null check, which
 * NPEs and crashes the server whenever a player ticks with no vehicle
 * (seen constantly when a spectator overlaps a fake player).
 *
 * Vanilla {@code shouldDismount} is just {@code return isSneaking()}, and
 * Carpet's permanent-vehicle check is meaningless without a vehicle anyway,
 * so when {@code getVehicle() == null} we return the vanilla value at HEAD
 * and the buggy injector never runs. When a vehicle exists the method runs
 * untouched and Carpet's behavior is preserved.
 */
@Mixin(PlayerEntity.class)
public class PlayerEntityDismountMixin {

    @Inject(method = "shouldDismount", at = @At("HEAD"), cancellable = true)
    private void pvpbot$guardNullVehicle(CallbackInfoReturnable<Boolean> cir) {
        PlayerEntity self = (PlayerEntity) (Object) this;
        if (self.getVehicle() == null) {
            cir.setReturnValue(self.isSneaking());
        }
    }
}
