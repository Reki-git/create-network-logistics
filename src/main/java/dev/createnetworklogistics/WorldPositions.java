package dev.createnetworklogistics;

import com.mojang.logging.LogUtils;
import java.lang.reflect.Method;
import net.minecraft.core.Position;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;

final class WorldPositions {
    private static Object helper;
    private static Method projection;
    private static Method containing;
    private static boolean initialized;

    private static void initialize() {
        if (!initialized) {
            initialized = true;
            if (ModList.get().isLoaded("sable")) {
                try {
                    helper = Class.forName("dev.ryanhcode.sable.Sable").getField("HELPER").get(null);
                    projection = helper.getClass().getMethod("projectOutOfSubLevel", Level.class, Vec3.class);
                    containing = helper.getClass().getMethod("getContaining", Level.class, Position.class);
                } catch (ReflectiveOperationException | LinkageError error) {
                    LogUtils.getLogger().warn("Could not initialize Sable coordinate projection", error);
                }
            }
        }
    }

    static boolean inSubLevel(Level level, Vec3 point) {
        initialize();
        if (containing != null) {
            try {
                return containing.invoke(helper, level, point) != null;
            } catch (ReflectiveOperationException error) {
                LogUtils.getLogger().warn("Could not identify logistics devices in Sable sublevels", error);
                containing = null;
            }
        }
        return false;
    }

    static Vec3 project(Level level, Vec3 point) {
        initialize();
        if (projection != null) {
            try {
                return (Vec3) projection.invoke(helper, level, point);
            } catch (ReflectiveOperationException error) {
                LogUtils.getLogger().warn("Could not project logistics coordinates through Sable", error);
                projection = null;
            }
        }
        return point;
    }

    private WorldPositions() {}
}
