package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.travel.TravelBoosts;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.MinecartBehavior;
import net.minecraft.world.entity.vehicle.minecart.OldMinecartBehavior;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * High-speed rails for the default (non-experimental) minecart physics. See
 * {@link TravelBoosts#minecartMaxSpeed}. Worlds with the experimental minecart improvements use
 * vanilla's own {@code max_minecart_speed} game rule instead and are left alone.
 */
@Mixin(OldMinecartBehavior.class)
public abstract class MinecartSpeedMixin extends MinecartBehavior {
    protected MinecartSpeedMixin(AbstractMinecart minecart) {
        super(minecart);
    }

    @Inject(method = "getMaxSpeed", at = @At("RETURN"), cancellable = true)
    private void ttd$fastRails(ServerLevel level, CallbackInfoReturnable<Double> cir) {
        double boosted = TravelBoosts.minecartMaxSpeed(this.minecart, level, cir.getReturnValueD());
        if (boosted != cir.getReturnValueD()) cir.setReturnValue(boosted);
    }
}
