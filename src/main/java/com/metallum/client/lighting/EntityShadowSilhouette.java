package com.metallum.client.lighting;

import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;

import java.util.List;

/** Rigid approximations of the resting models, in model pixels above the feet. */
record EntityShadowSilhouette(List<Box> boxes, float scale, float yaw) {
    static final List<Box> RABBIT = List.of(
            new Box(0, 5.2f, -1.4f, 4, 3.9f, 5.4f),
            new Box(0, 9.5f, 3, 2.5f, 2.5f, 2.5f),
            new Box(-1.5f, 14.5f, 1.8f, 1, 2.5f, 0.5f),
            new Box(1.5f, 14.5f, 1.8f, 1, 2.5f, 0.5f),
            new Box(0, 1.5f, 2, 3.0f, 1.5f, 2)
    );
    static final List<Box> BABY_RABBIT = List.of(
            new Box(0, 3.5f, -0.5f, 2, 2.7f, 3.3f),
            new Box(0, 6.5f, 2, 2.5f, 2.5f, 2),
            new Box(-1.5f, 10.5f, 2, 1, 2, 0.5f),
            new Box(1.5f, 10.5f, 2, 1, 2, 0.5f),
            new Box(0, 1.3f, 1.5f, 1.6f, 1.3f, 1.2f)
    );
    private static final List<Box> PIG = List.of(
            new Box(0, 10, 0, 5, 4, 8),
            new Box(0, 12, 10, 4, 4, 4.5f),
            new Box(-3, 3, 5, 2, 3, 2),
            new Box(3, 3, 5, 2, 3, 2),
            new Box(-3, 3, -7, 2, 3, 2),
            new Box(3, 3, -7, 2, 3, 2)
    );
    private static final List<Box> COW = List.of(
            new Box(0, 17, -1, 6, 5, 9),
            new Box(0, 20, 11, 4, 4, 3.5f),
            new Box(-4, 6, 5, 2, 6, 2),
            new Box(4, 6, 5, 2, 6, 2),
            new Box(-4, 6, -7, 2, 6, 2),
            new Box(4, 6, -7, 2, 6, 2)
    );
    private static final List<Box> SHEEP = List.of(
            new Box(0, 17, 0, 5.5f, 5, 9),
            new Box(0, 19, 10, 3.5f, 3.5f, 4),
            new Box(-3, 6, 5, 2, 6, 2),
            new Box(3, 6, 5, 2, 6, 2),
            new Box(-3, 6, -7, 2, 6, 2),
            new Box(3, 6, -7, 2, 6, 2)
    );

    static List<Box> boxesFor(final EntityType<?> type, final boolean baby) {
        if (type == EntityTypes.RABBIT) {
            return baby ? BABY_RABBIT : RABBIT;
        }
        if (baby) {
            return List.of();
        }
        if (type == EntityTypes.PIG) {
            return PIG;
        }
        if (type == EntityTypes.COW) {
            return COW;
        }
        if (type == EntityTypes.SHEEP) {
            return SHEEP;
        }
        return List.of();
    }

    static EntityShadowSilhouette capture(final LivingEntity entity, final List<Box> boxes, final float partialTick) {
        float yaw = Mth.rotLerp(partialTick, entity.yBodyRotO, entity.yBodyRot);
        float scale = entity.getScale();
        if (!Float.isFinite(yaw) || !Float.isFinite(scale) || scale <= 0.0f) {
            return null;
        }
        return new EntityShadowSilhouette(boxes, scale, yaw);
    }

    void appendProxies(final EntityShadowProxy fallback, final List<EntityShadowProxy> output) {
        float radians = yaw * Mth.DEG_TO_RAD;
        float cos = Mth.cos(radians);
        float sin = Mth.sin(radians);
        float absCos = Math.abs(cos);
        float absSin = Math.abs(sin);
        float unit = scale / 16.0f;
        double feetY = fallback.centerY() - fallback.halfExtentY();
        for (Box box : boxes) {
            // Tight world-axis bounds of each rotated part keep the existing GPU slab test.
            output.add(new EntityShadowProxy(
                    fallback.stableId(),
                    fallback.centerX() + (box.side() * cos - box.forward() * sin) * unit,
                    feetY + box.up() * unit,
                    fallback.centerZ() + (box.side() * sin + box.forward() * cos) * unit,
                    (box.halfWidth() * absCos + box.halfDepth() * absSin) * unit,
                    box.halfHeight() * unit,
                    (box.halfWidth() * absSin + box.halfDepth() * absCos) * unit
            ));
        }
    }

    record Box(float side, float up, float forward, float halfWidth, float halfHeight, float halfDepth) {
    }
}
