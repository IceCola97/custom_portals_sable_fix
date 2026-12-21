// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 icecola97

package dev.icecola97.cpsablefix.mixin;

import dev.icecola97.cpsablefix.CompatMod;
import dev.icecola97.cpsablefix.SableBridge;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.portal.DimensionTransition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Rewrites Sable plot-space portal destinations into world space for non-player entities.
 * ServerPlayer overrides changeDimension, so a separate mixin covers players.
 */
@Mixin(Entity.class)
public abstract class EntityChangeDimensionMixin {
    @ModifyVariable(method = "changeDimension", at = @At("HEAD"), argsOnly = true)
    private DimensionTransition cpsablefix$redirectSableDestination(DimensionTransition transition) {
        Entity self = (Entity) (Object) this;
        if (transition != null) {
            CompatMod.LOGGER.info(
                    "[Entity.changeDimension] intercepted {} -> target={} pos={}",
                    self.getClass().getName(),
                    transition.newLevel() == null ? "null" : transition.newLevel().dimension().location(),
                    transition.pos());
        }
        return SableBridge.adjustTransition(self, transition, "Entity.changeDimension");
    }
}
