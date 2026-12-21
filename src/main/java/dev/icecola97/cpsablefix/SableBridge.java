// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 icecola97

package dev.icecola97.cpsablefix;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Position;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.DimensionTransition;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import org.joml.Vector3dc;

/**
 * Reflection bridge to Sable's optional API. No compile-time dependency on Sable or Custom
 * Portals, so this mod loads safely when either is absent.
 *
 * <p>API resolution is layered: the CORE API ({@code Sable.HELPER} +
 * {@code projectOutOfSubLevel(Level, Vec3)}) is all the primary fix needs. Every enhancement
 * is resolved independently so a single bad optional signature can never disable the whole
 * bridge (0.1.2 regressed exactly this way; see the 2026-12-21 01:51 log).
 *
 * <p>0.1.5 fixes the fallback DATA SOURCE. 0.1.3 used {@code getAllSubLevels()} (loaded only);
 * 0.1.4 used {@code allHoldingSubLevels} (only holding chunks actually read into memory).
 * Neither contains a sub-level that was moved far away and whose holding chunk was never
 * touched — which is precisely the failing case. This build mirrors Sable's own
 * {@code /sable storage find_all_sub_levels} command: it walks every .slvlr region file on
 * disk, reads each persisted {@code SubLevelData} (pose + world bounds), and picks the pose
 * whose transform of the plot coordinate lands inside that sub-level's own bounds. A point
 * outside every sub-level's bounds is rejected instead of being fabricated from an unrelated
 * pose (the 0.1.3/0.1.4 bogus {@code (1293, 344, 1577)} landing).
 */
public final class SableBridge {
    private static final double PLOT_COORD_THRESHOLD = 10_000_000.0;
    private static final double BOUNDS_TOLERANCE = 4.0;

    private static boolean initialized;
    private static Object helper;

    // Core API - required for the primary fix.
    private static Method projectOutOfSubLevel;
    private static Method getContaining;

    // Fallback: disk storage traversal (mirrors /sable storage find_all_sub_levels).
    private static Method getContainer;
    private static Method getHoldingChunkMap;
    private static Method getStorage;
    private static Method getFolder;
    private static Method attemptLoadHoldingChunk;
    private static Method attemptLoadSubLevel;
    private static Method getSubLevelPointers;
    private static Method dataPose;
    private static Method dataBounds;
    private static Method dataUuid;
    private static Field boundsMinX;
    private static Field boundsMinY;
    private static Field boundsMinZ;
    private static Field boundsMaxX;
    private static Field boundsMaxY;
    private static Field boundsMaxZ;
    private static Method poseTransform; // Pose3dc.transformPosition(Vec3): Vec3
    private static Method posePosition; // Pose3dc.position(): Vector3dc
    private static String regionFileExtension;
    private static int regionSideLength;

    // Orphan-plot block update guard.
    private static Method inBounds;
    private static Method getChunkHolder;

    private static long cancelledPlotUpdates;

    private SableBridge() {}

    /** @return true when Sable is loaded and the CORE API resolved. */
    public static boolean available() {
        init();
        return helper != null;
    }

    private static synchronized void init() {
        if (initialized) return;
        initialized = true;

        if (!ModList.get().isLoaded("sable")) return;

        // ---- CORE: HELPER + projectOutOfSubLevel(Level, Vec3) ----
        try {
            Class<?> sable = Class.forName("dev.ryanhcode.sable.Sable");
            helper = sable.getField("HELPER").get(null);

            for (Method method : helper.getClass().getMethods()) {
                Class<?>[] params = method.getParameterTypes();
                String name = method.getName();
                if (name.equals("projectOutOfSubLevel")
                        && method.getReturnType() == Vec3.class
                        && params.length == 2
                        && params[0].isAssignableFrom(Level.class)
                        && params[1] == Vec3.class) {
                    projectOutOfSubLevel = method;
                } else if (name.equals("getContaining")
                        && method.getReturnType() != void.class
                        && params.length == 2
                        && params[0].isAssignableFrom(Level.class)
                        && params[1].isAssignableFrom(Position.class)) {
                    getContaining = method;
                }
            }
        } catch (Throwable t) {
            helper = null;
            projectOutOfSubLevel = null;
            CompatMod.LOGGER.warn("Failed to resolve Sable CORE API; compatibility fix disabled", t);
            return;
        }

        if (projectOutOfSubLevel == null) {
            helper = null;
            CompatMod.LOGGER.warn("Sable projectOutOfSubLevel not found; compatibility fix disabled");
            return;
        }

        // ---- OPTIONAL: disk-storage fallback + plot guard, each independent ----
        try {
            Class<?> containerClass = Class.forName("dev.ryanhcode.sable.api.sublevel.SubLevelContainer");
            getContainer = find(containerClass, "getContainer", true, Object.class, Level.class);
            inBounds = find(containerClass, "inBounds", false, boolean.class, BlockPos.class);
            getChunkHolder = find(containerClass, "getChunkHolder", false, Object.class, ChunkPos.class);

            Class<?> serverContainerClass = Class.forName("dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer");
            getHoldingChunkMap = find(serverContainerClass, "getHoldingChunkMap", false, Object.class);

            Class<?> holdingMapClass = Class.forName("dev.ryanhcode.sable.sublevel.storage.holding.SubLevelHoldingChunkMap");
            getStorage = find(holdingMapClass, "getStorage", false, Object.class);

            Class<?> storageClass = Class.forName("dev.ryanhcode.sable.sublevel.storage.serialization.SubLevelStorage");
            getFolder = find(storageClass, "getFolder", false, Path.class);
            attemptLoadHoldingChunk = find(storageClass, "attemptLoadHoldingChunk", false, Object.class, ChunkPos.class);

            Class<?> pointerClass = Class.forName("dev.ryanhcode.sable.sublevel.storage.holding.SavedSubLevelPointer");
            attemptLoadSubLevel = find(storageClass, "attemptLoadSubLevel", false, Object.class, ChunkPos.class, pointerClass);

            Class<?> holdingChunkClass = Class.forName("dev.ryanhcode.sable.sublevel.storage.holding.SubLevelHoldingChunk");
            getSubLevelPointers = find(holdingChunkClass, "getSubLevelPointers", false, List.class);

            Class<?> dataClass = Class.forName("dev.ryanhcode.sable.sublevel.storage.serialization.SubLevelData");
            dataPose = find(dataClass, "pose", false, Object.class);
            dataBounds = find(dataClass, "bounds", false, Object.class);
            dataUuid = find(dataClass, "uuid", false, Object.class);

            Class<?> boundsClass = Class.forName("dev.ryanhcode.sable.companion.math.BoundingBox3d");
            boundsMinX = field(boundsClass, "minX");
            boundsMinY = field(boundsClass, "minY");
            boundsMinZ = field(boundsClass, "minZ");
            boundsMaxX = field(boundsClass, "maxX");
            boundsMaxY = field(boundsClass, "maxY");
            boundsMaxZ = field(boundsClass, "maxZ");

            Class<?> poseClass = Class.forName("dev.ryanhcode.sable.companion.math.Pose3dc");
            poseTransform = find(poseClass, "transformPosition", false, Object.class, Vec3.class);
            posePosition = find(poseClass, "position", false, Vector3dc.class);

            Class<?> regionFileClass = Class.forName("dev.ryanhcode.sable.sublevel.storage.region.SubLevelRegionFile");
            regionFileExtension = (String) regionFileClass.getField("FILE_EXTENSION").get(null);
            regionSideLength = (Integer) regionFileClass.getField("SIDE_LENGTH").get(null);
        } catch (Throwable t) {
            CompatMod.LOGGER.warn("Failed to resolve optional Sable APIs; disk fallback/guard may be limited", t);
        }

        boolean diskFallbackReady = getContainer != null && getHoldingChunkMap != null
                && getStorage != null && getFolder != null && attemptLoadHoldingChunk != null
                && attemptLoadSubLevel != null && getSubLevelPointers != null
                && dataPose != null && dataBounds != null && dataUuid != null
                && poseTransform != null && posePosition != null && boundsMinX != null
                && regionFileExtension != null && regionSideLength > 0;
        boolean guardReady = getContainer != null && inBounds != null && getChunkHolder != null;
        CompatMod.LOGGER.info(
                "Sable CORE API resolved; diskFallback={} plotGuard={}",
                diskFallbackReady, guardReady);
    }

    private static Method find(
            Class<?> owner, String name, boolean staticOnly, Class<?> returnTypeOrBase, Class<?>... paramTypes) {
        for (Method method : owner.getMethods()) {
            if (!method.getName().equals(name)) continue;
            if (staticOnly && !Modifier.isStatic(method.getModifiers())) continue;

            Class<?>[] params = method.getParameterTypes();
            if (params.length != paramTypes.length) continue;

            boolean matches = true;
            for (int i = 0; i < params.length; i++) {
                if (paramTypes[i] != null && !params[i].isAssignableFrom(paramTypes[i])) {
                    matches = false;
                    break;
                }
            }
            if (!matches) continue;
            if (returnTypeOrBase != null && !returnTypeOrBase.isAssignableFrom(method.getReturnType())) continue;

            return method;
        }
        return null;
    }

    private static Field field(Class<?> owner, String name) {
        try {
            Field field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isPlotCoordinate(Vec3 pos) {
        return pos != null
                && (Math.abs(pos.x) > PLOT_COORD_THRESHOLD || Math.abs(pos.z) > PLOT_COORD_THRESHOLD);
    }

    private static boolean isPlotCoordinate(BlockPos pos) {
        return pos != null
                && (Math.abs(pos.getX()) > PLOT_COORD_THRESHOLD || Math.abs(pos.getZ()) > PLOT_COORD_THRESHOLD);
    }

    /** Project a plot-space position into world space, using the disk-storage fallback. */
    private static Vec3 project(Level level, Vec3 plotPos, String source) {
        if (level == null || plotPos == null || level.isClientSide()) return null;

        try {
            Object subLevel = getContaining == null ? null : getContaining.invoke(helper, level, plotPos);
            Object projected = projectOutOfSubLevel.invoke(helper, level, plotPos);
            boolean unchanged = projected == plotPos
                    || (projected instanceof Vec3 vec && vec.equals(plotPos));

            if (projected instanceof Vec3 worldPos && !unchanged) {
                CompatMod.LOGGER.info(
                        "[{}] Sable {} -> world {} (subLevel={})",
                        source, plotPos, worldPos, subLevel == null ? "null" : subLevel);
                return worldPos;
            }

            if (!isPlotCoordinate(plotPos)) return null;

            CompatMod.LOGGER.warn(
                    "[{}] Sable getContaining={} and projectOutOfSubLevel returned the plot coordinate unchanged; using disk fallback",
                    source, subLevel == null ? "null" : subLevel);
            return fallbackProject(level, plotPos, source);
        } catch (Throwable t) {
            CompatMod.LOGGER.warn("[{}] Failed to project Sable plot coordinate {}", source, plotPos, t);
            return null;
        }
    }

    private static final class Candidate {
        final Vec3 world;
        final String id;
        final boolean insideBounds;
        final double distance;
        Candidate(Vec3 world, String id, boolean insideBounds, double distance) {
            this.world = world;
            this.id = id;
            this.insideBounds = insideBounds;
            this.distance = distance;
        }
    }

    /**
     * Walks every persisted sub-level on disk (loaded or not), transforms the plot coordinate
     * through each pose, and accepts a result only when it lies inside that sub-level's own
     * world bounds. This is the same enumeration Sable's own find_all_sub_levels command uses.
     * No "nearest loaded sub-level" hard-coded result: an unexplained point is rejected.
     */
    private static Vec3 fallbackProject(Level level, Vec3 plotPos, String source) {
        if (getContainer == null || getStorage == null || poseTransform == null) {
            CompatMod.LOGGER.warn("[{}] Disk fallback unavailable (optional Sable APIs not resolved)", source);
            return null;
        }

        try {
            Object container = getContainer.invoke(null, level);
            if (container == null) {
                CompatMod.LOGGER.warn("[{}] No Sable sub-level container on {}", source, level.dimension().location());
                return null;
            }

            Object holdingMap = getHoldingChunkMap.invoke(container);
            Object storage = getStorage.invoke(holdingMap);
            Path folder = (Path) getFolder.invoke(storage);
            File[] regionFiles = folder.toFile().listFiles(
                    (dir, name) -> name.endsWith(regionFileExtension));
            if (regionFiles == null) {
                CompatMod.LOGGER.warn("[{}] No Sable region files under {}", source, folder);
                return null;
            }

            Candidate best = null;
            int candidates = 0;

            for (File regionFile : regionFiles) {
                String name = regionFile.getName();
                String base = name.substring(0, name.length() - regionFileExtension.length());
                String[] parts = base.split("\\.");
                if (parts.length != 3) continue;

                final int regionX;
                final int regionZ;
                try {
                    regionX = Integer.parseInt(parts[1]);
                    regionZ = Integer.parseInt(parts[2]);
                } catch (NumberFormatException e) {
                    continue;
                }

                for (int localX = 0; localX < regionSideLength; localX++) {
                    for (int localZ = 0; localZ < regionSideLength; localZ++) {
                        ChunkPos chunkPos = new ChunkPos(
                                regionX * regionSideLength + localX,
                                regionZ * regionSideLength + localZ);
                        Object holdingChunk = attemptLoadHoldingChunk.invoke(storage, chunkPos);
                        if (holdingChunk == null) continue;

                        List<?> pointers = (List<?>) getSubLevelPointers.invoke(holdingChunk);
                        if (pointers == null) continue;

                        for (Object pointer : pointers) {
                            Object data = attemptLoadSubLevel.invoke(storage, chunkPos, pointer);
                            if (data == null) continue;

                            Object pose = dataPose.invoke(data);
                            if (pose == null) continue;

                            Object bounds = dataBounds.invoke(data);
                            Vec3 world = (Vec3) poseTransform.invoke(pose, plotPos);
                            Vector3dc centreVec = (Vector3dc) posePosition.invoke(pose);
                            Vec3 centre = new Vec3(centreVec.x(), centreVec.y(), centreVec.z());

                            boolean inside = bounds != null && contains(bounds, world);
                            double distance = world.distanceToSqr(centre);
                            String id = "persisted:" + dataUuid.invoke(data);

                            candidates++;
                            CompatMod.LOGGER.warn(
                                    "[{}] disk candidate {} centre={} -> world={} (dist={}, inBounds={})",
                                    source, id, centre, world, Math.sqrt(distance), inside);

                            if (inside && (best == null || distance < best.distance)) {
                                best = new Candidate(world, id, true, distance);
                            }
                        }
                    }
                }
            }

            if (best == null) {
                CompatMod.LOGGER.warn(
                        "[{}] No persisted sub-level bounds contains plot {} ({} candidates); refusing to fabricate a landing point",
                        source, plotPos, candidates);
                return null;
            }

            CompatMod.LOGGER.warn(
                    "[{}] Fallback plot {} -> {} using {} (dist={}, inBounds=true)",
                    source, plotPos, best.world, best.id, Math.sqrt(best.distance));
            return best.world;
        } catch (Throwable t) {
            CompatMod.LOGGER.warn("[{}] Disk fallback projection failed for {}", source, plotPos, t);
            return null;
        }
    }

    private static boolean contains(Object bounds, Vec3 point) {
        try {
            return point.x >= boundsMinX.getDouble(bounds) - BOUNDS_TOLERANCE
                    && point.x <= boundsMaxX.getDouble(bounds) + BOUNDS_TOLERANCE
                    && point.y >= boundsMinY.getDouble(bounds) - BOUNDS_TOLERANCE
                    && point.y <= boundsMaxY.getDouble(bounds) + BOUNDS_TOLERANCE
                    && point.z >= boundsMinZ.getDouble(bounds) - BOUNDS_TOLERANCE
                    && point.z <= boundsMaxZ.getDouble(bounds) + BOUNDS_TOLERANCE;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Rewrites a dimension transition that lands inside a Sable plot so the entity is placed
     * in world space instead of plot space.
     */
    public static DimensionTransition adjustTransition(
            Entity entity, DimensionTransition transition, String source) {
        if (transition == null) return null;
        if (!available()) return transition;

        ServerLevel destination = transition.newLevel();
        Vec3 plotPos = transition.pos();
        if (destination == null || plotPos == null) return transition;
        if (entity != null && entity.level() != null && entity.level().isClientSide()) return transition;

        try {
            Vec3 worldPos = project(destination, plotPos, source);
            if (worldPos == null) return transition;

            DimensionTransition adjusted = new DimensionTransition(
                    destination,
                    worldPos,
                    transition.speed(),
                    transition.yRot(),
                    transition.xRot(),
                    transition.missingRespawnBlock(),
                    transition.postDimensionTransition());

            CompatMod.LOGGER.warn(
                    "Sable plot destination {} in {} -> world {}",
                    plotPos, destination.dimension().location(), worldPos);
            return adjusted;
        } catch (Throwable t) {
            CompatMod.LOGGER.warn("[{}] Failed to adjust Sable destination; transition left unchanged", source, t);
            return transition;
        }
    }

    /** Convenience overload used by the changeDimension mixins. */
    public static DimensionTransition adjustTransition(Entity entity, DimensionTransition transition) {
        return adjustTransition(entity, transition, "changeDimension");
    }

    /**
     * Computes a safe world-space position for a player whose saved position is still in
     * Sable plot space. Called once on the first server tick after joining.
     */
    public static Vec3 rescuePlayerPosition(ServerPlayer player) {
        if (!available() || player == null) return null;
        Vec3 pos = player.position();
        if (!isPlotCoordinate(pos)) return null;

        Vec3 target = project(player.level(), pos, "playerRescue");
        if (target == null) {
            CompatMod.LOGGER.warn("Could not rescue player from plot coordinate {}; no projection available", pos);
            return null;
        }

        CompatMod.LOGGER.warn("Rescued player from plot coordinate {} to world {}", pos, target);
        return target;
    }

    /**
     * True when a block update targets a plot cell inside Sable's grid that has no holding
     * chunk. Sable throws for that case, which crashes the whole world tick on load.
     */
    public static boolean shouldCancelInvalidPlotUpdate(Level level, BlockPos pos) {
        if (!available() || level == null || !isPlotCoordinate(pos)) return false;
        if (getContainer == null || inBounds == null || getChunkHolder == null) return false;

        try {
            Object container = getContainer.invoke(null, level);
            if (container == null) return false;
            if (!Boolean.TRUE.equals(inBounds.invoke(container, pos))) return false;

            Object holder = getChunkHolder.invoke(container, new ChunkPos(pos));
            if (holder != null) return false;

            if ((++cancelledPlotUpdates & 63L) == 1L) {
                CompatMod.LOGGER.warn(
                        "Suppressed block update in Sable plot grid without a chunk holder at {} in {} ({} total)",
                        pos, level.dimension().location(), cancelledPlotUpdates);
            }
            return true;
        } catch (Throwable t) {
            CompatMod.LOGGER.warn("Failed to validate Sable plot block update at {}", pos, t);
            return false;
        }
    }
}
