// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 icecola97

package dev.icecola97.cpsablefix;

import net.neoforged.fml.common.Mod;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

@Mod(CompatMod.MOD_ID)
public final class CompatMod {
    public static final String MOD_ID = "custom_portals_sable_fix";
    public static final Logger LOGGER = LogManager.getLogger(MOD_ID);

    public CompatMod() {
        LOGGER.info("Custom Portals / Sable compatibility fix initialized");
    }
}
