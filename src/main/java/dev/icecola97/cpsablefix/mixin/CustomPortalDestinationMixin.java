// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 icecola97

package dev.icecola97.cpsablefix.mixin;

import dev.icecola97.cpsablefix.CompatMod;
import dev.icecola97.cpsablefix.SableBridge;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.portal.DimensionTransition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Extra diagnostic/fallback hook at the source of the bad coordinate.
 *
 * <p>CustomPortals builds the DimensionTransition from the linked portal's stored block
 * position. If that portal is inside a Sable sub-level, the stored position is in plot
 * space. This mixin needs no compile-time dependency on CustomPortals: it references the
 * target class by name and is skipped safely when CustomPortals is absent.
 */
@Mixin(targets = "dev.customportalsfoxified.blocks.CustomPortalBlock", remap = false)
public abstract class CustomPortalDestinationMixin {
    @Inject(
            method = "getPortalDestination(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/portal/DimensionTransition;",
            at = @At("RETURN"),
            cancellable = true,
            remap = false)
    private void cpsablefix$adjustCustomPortalDestination(
            ServerLevel level,
            Entity entity,
            BlockPos pos,
            CallbackInfoReturnable<DimensionTransition> cir) {
        DimensionTransition transition = cir.getReturnValue();
        if (transition == null) return;

        CompatMod.LOGGER.info(
                "[CustomPortalBlock.getPortalDestination] source={} pos={} target={} destPos={}",
                level.dimension().location(),
                pos,
                transition.newLevel() == null ? "null" : transition.newLevel().dimension().location(),
                transition.pos());

        cir.setReturnValue(SableBridge.adjustTransition(
                entity, transition, "CustomPortalBlock.getPortalDestination"));
    }
}
