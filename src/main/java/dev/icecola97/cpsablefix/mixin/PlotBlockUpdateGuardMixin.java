// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 icecola97

package dev.icecola97.cpsablefix.mixin;

import dev.icecola97.cpsablefix.SableBridge;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Prevents a world tick crash when a mod updates a block inside Sable's far-away plot grid
 * but Sable has no allocated plot/chunk holder for that cell.
 *
 * <p>Sable 2.0.6 throws {@code UnsupportedOperationException} from
 * {@code ServerChunkCache.blockChanged()} in that situation. The affected block is usually a
 * vine or other growing plant ticking after a bad portal placement or a bad player position.
 * Suppressing the update packet is safe here: there is no holder to send the update to, and
 * the alternative is a crash that makes the save unloadable.
 */
@Mixin(ServerLevel.class)
public abstract class PlotBlockUpdateGuardMixin {
    @Inject(method = "sendBlockUpdated", at = @At("HEAD"), cancellable = true)
    private void cpsablefix$skipOrphanPlotUpdate(
            BlockPos pos, BlockState oldState, BlockState newState, int flags, CallbackInfo ci) {
        if (SableBridge.shouldCancelInvalidPlotUpdate((ServerLevel) (Object) this, pos)) {
            ci.cancel();
        }
    }
}
