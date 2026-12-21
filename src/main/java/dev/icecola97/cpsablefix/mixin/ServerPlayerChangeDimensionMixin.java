// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 icecola97

package dev.icecola97.cpsablefix.mixin;

import dev.icecola97.cpsablefix.CompatMod;
import dev.icecola97.cpsablefix.SableBridge;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.portal.DimensionTransition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * ServerPlayer overrides Entity.changeDimension entirely, so the Entity mixin never sees
 * player portal transitions. Rewriting the transition argument here is what fixes the
 * reported cross-dimension crash.
 */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerChangeDimensionMixin {
    @ModifyVariable(method = "changeDimension", at = @At("HEAD"), argsOnly = true)
    private DimensionTransition cpsablefix$redirectSableDestination(DimensionTransition transition) {
        Entity self = (Entity) (Object) this;
        if (transition != null) {
            CompatMod.LOGGER.info(
                    "[ServerPlayer.changeDimension] intercepted -> target={} pos={}",
                    transition.newLevel() == null ? "null" : transition.newLevel().dimension().location(),
                    transition.pos());
        }
        return SableBridge.adjustTransition(self, transition, "ServerPlayer.changeDimension");
    }
}
