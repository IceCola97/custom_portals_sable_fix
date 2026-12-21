// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 icecola97

package dev.icecola97.cpsablefix.mixin;

import dev.icecola97.cpsablefix.CompatMod;
import dev.icecola97.cpsablefix.SableBridge;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Rescues a player whose saved position is still in Sable plot space.
 *
 * <p>Once a bad transition has happened, the player is stored around x/z = 2e7. Merely fixing
 * future transitions does not make that save loadable, because the world ticks the plot cell
 * before the player can use another portal. This hook runs once on the first player tick and
 * moves the player back into world space.
 */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerRescueMixin {
    @Unique
    private boolean cpsablefix$plotRescueChecked;

    @Inject(method = "tick", at = @At("HEAD"))
    private void cpsablefix$rescuePlotPlayer(CallbackInfo ci) {
        if (cpsablefix$plotRescueChecked || !SableBridge.available()) return;
        cpsablefix$plotRescueChecked = true;

        ServerPlayer player = (ServerPlayer) (Object) this;
        Vec3 target = SableBridge.rescuePlayerPosition(player);
        if (target == null) return;

        player.teleportTo(target.x, target.y, target.z);
        player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
        CompatMod.LOGGER.warn("Moved player {} to safe world position {}", player.getName().getString(), target);
    }
}
