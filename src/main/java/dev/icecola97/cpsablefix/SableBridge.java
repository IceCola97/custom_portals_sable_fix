package dev.icecola97.cpsablefix;

import java.lang.reflect.Method;

import net.minecraft.core.Position;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.DimensionTransition;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;

/**
 * Reflection bridge to Sable's optional API.
 *
 * <p>The fix deliberately has no compile-time dependency on either Sable or Custom Portals,
 * so this mod loads safely when either is absent and is not tied to a particular Sable
 * artifact layout.
 *
 * <p>Problem being fixed: CustomPortals reads the destination portal's real block position.
 * For a portal inside a Sable sub-level that block position is in Sable's <em>plot space</em>
 * (tens of millions), while entities live in the level's world space. Sable already corrects
 * this for {@code teleportTo} and nether portals via
 * {@code ActiveSableCompanion.projectOutOfSubLevel}, but not for {@code changeDimension}.
 * As a result a cross-dimension portal drops the player at plot coordinates: Sable's
 * {@code SubLevelTrackingSystem.shouldLoad} no longer recognises the player as being near the
 * sub-level, never sends {@code ClientboundStartTrackingSubLevelPacket}, and the client rejects
 * the plot chunks with "Cannot add chunk ... in nonexistent sub-level plot".
 *
 * <p>The fix converts the transition position from plot space to world space with the same
 * pose transform Sable itself uses ({@code logicalPose().transformPosition}), then lets Sable's
 * ordinary tracking / movement machinery do the rest. No freeze packet is injected.
 */
public final class SableBridge {
    private static boolean initialized;
    private static Object helper;
    private static Class<?> subLevelClass;
    private static Method getContaining;
    private static Method logicalPose;

    private SableBridge() {}

    /** @return true when Sable is loaded and the expected API could be resolved. */
    public static boolean available() {
        init();
        return helper != null;
    }

    private static synchronized void init() {
        if (initialized) return;
        initialized = true;

        if (!ModList.get().isLoaded("sable")) return;

        try {
            Class<?> sable = Class.forName("dev.ryanhcode.sable.Sable");
            helper = sable.getField("HELPER").get(null);
            subLevelClass = Class.forName("dev.ryanhcode.sable.sublevel.SubLevel");

            // ActiveSableCompanion#getContaining(Level, Position) returns the SubLevel whose
            // plot contains the raw plot-space block position.
            for (Method method : helper.getClass().getMethods()) {
                if (!method.getName().equals("getContaining")
                        || !method.getReturnType().equals(subLevelClass)) continue;
                Class<?>[] params = method.getParameterTypes();
                if (params.length == 2
                        && params[0].isAssignableFrom(Level.class)
                        && params[1].isAssignableFrom(Position.class)) {
                    getContaining = method;
                    break;
                }
            }

            logicalPose = findMethod(subLevelClass, "logicalPose", 0, p -> true);

            if (getContaining == null || logicalPose == null) {
                helper = null;
                CompatMod.LOGGER.warn("Sable API reflection incomplete; compatibility fix disabled");
            } else {
                CompatMod.LOGGER.info("Sable API resolved; plot-aware portal transitions enabled");
            }
        } catch (Throwable t) {
            helper = null;
            CompatMod.LOGGER.warn("Failed to resolve Sable API; compatibility fix disabled", t);
        }
    }

    /**
     * Rewrites a dimension transition that lands inside a Sable plot so the entity is placed
     * in world space instead of plot space. Returns the original transition unchanged when
     * Sable is absent, the destination is not inside a plot, or conversion fails.
     */
    public static DimensionTransition adjustTransition(Entity entity, DimensionTransition transition) {
        if (!available() || entity.level().isClientSide()) return transition;

        ServerLevel destination = transition.newLevel();
        Vec3 plotPos = transition.pos();
        Object subLevel = containingSubLevel(destination, plotPos);
        if (subLevel == null) return transition;

        try {
            Object pose = logicalPose.invoke(subLevel);
            Method transform = findMethod(pose.getClass(), "transformPosition", 1,
                    p -> p[0].isAssignableFrom(Vec3.class));
            if (transform == null) {
                CompatMod.LOGGER.warn("Sable pose has no transformPosition(Vec3); transition left unchanged");
                return transition;
            }

            Object result = transform.invoke(pose, plotPos);
            Vec3 worldPos = null;
            if (result instanceof Vec3 vec) {
                worldPos = vec;
            } else if (result instanceof Position pos) {
                worldPos = new Vec3(pos.x(), pos.y(), pos.z());
            }

            if (worldPos == null || !worldPos.equals(plotPos)) {
                DimensionTransition adjusted = new DimensionTransition(
                        destination,
                        worldPos != null ? worldPos : plotPos,
                        transition.speed(),
                        transition.yRot(),
                        transition.xRot(),
                        transition.missingRespawnBlock(),
                        transition.postDimensionTransition());

                CompatMod.LOGGER.info(
                        "Sable plot destination {} in {} -> world {} (sub-level {})",
                        plotPos, destination.dimension().location(),
                        worldPos != null ? worldPos : plotPos, subLevelId(subLevel));
                return adjusted;
            }
        } catch (Throwable t) {
            CompatMod.LOGGER.warn("Failed to convert Sable plot destination; transition left unchanged", t);
        }
        return transition;
    }

    /** @return the SubLevel whose plot contains this raw plot-space position, or null. */
    private static Object containingSubLevel(ServerLevel level, Vec3 plotPos) {
        if (!available()) return null;
        try {
            return getContaining.invoke(helper, level, plotPos);
        } catch (Throwable t) {
            CompatMod.LOGGER.warn("Sable getContaining failed", t);
            return null;
        }
    }

    private static String subLevelId(Object subLevel) {
        try {
            Method id = findMethod(subLevel.getClass(), "getUniqueId", 0, p -> true);
            return id != null ? String.valueOf(id.invoke(subLevel)) : "unknown";
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    private static Method findMethod(Class<?> type, String name, int paramCount,
                                     java.util.function.Predicate<Class<?>[]> matcher) {
        for (Method method : type.getMethods()) {
            if (!method.getName().equals(name)) continue;
            Class<?>[] params = method.getParameterTypes();
            if (params.length == paramCount && matcher.test(params)) return method;
        }
        return null;
    }
}
