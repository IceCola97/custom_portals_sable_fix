package dev.icecola97.cpsablefix;

import java.lang.reflect.Method;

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
 * <p>The fix delegates the plot -> world projection to Sable's own public API
 * {@code projectOutOfSubLevel(Level, Vec3)} rather than reimplementing the pose transform.
 * That method already handles pose providers internally and returns the input unchanged when
 * the position is outside any plot, so the bridge stays minimal and automatically follows
 * future Sable changes to the coordinate model. No freeze packet is injected.
 */
public final class SableBridge {
    private static boolean initialized;
    private static Object helper;
    private static Method projectOutOfSubLevel;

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

            // ActiveSableCompanion#projectOutOfSubLevel(Level, Vec3) is Sable's own
            // plot -> world projection. It returns the exact input instance when the
            // position is not inside a plot, and internally picks the correct pose
            // (including any LevelPoseProviderExtension), so the fix automatically
            // follows future Sable changes instead of hand-rolling the transform.
            for (Method method : helper.getClass().getMethods()) {
                Class<?>[] params = method.getParameterTypes();
                if (method.getName().equals("projectOutOfSubLevel")
                        && method.getReturnType() == Vec3.class
                        && params.length == 2
                        && params[0].isAssignableFrom(Level.class)
                        && params[1] == Vec3.class) {
                    projectOutOfSubLevel = method;
                    break;
                }
            }

            if (projectOutOfSubLevel == null) {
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

        try {
            // Sable returns the same instance when the position is not in a plot and a
            // freshly projected Vec3 when it is, so a reference check is a reliable
            // "did a projection happen?" test. The equals() guard also skips the
            // degenerate identity-pose case where rewriting would be pointless.
            Object projected = projectOutOfSubLevel.invoke(helper, destination, plotPos);
            if (!(projected instanceof Vec3 worldPos)
                    || worldPos == plotPos
                    || worldPos.equals(plotPos)) {
                return transition;
            }

            DimensionTransition adjusted = new DimensionTransition(
                    destination,
                    worldPos,
                    transition.speed(),
                    transition.yRot(),
                    transition.xRot(),
                    transition.missingRespawnBlock(),
                    transition.postDimensionTransition());

            CompatMod.LOGGER.info(
                    "Sable plot destination {} in {} -> world {}",
                    plotPos, destination.dimension().location(), worldPos);
            return adjusted;
        } catch (Throwable t) {
            CompatMod.LOGGER.warn("Failed to project Sable plot destination; transition left unchanged", t);
        }
        return transition;
    }
}
