package com.metallum.client.lighting;

import com.metallum.client.renderer.LocalVoxelShadowLayout;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;

/** Selects the nearest useful rigid proxies without an unbounded entity-to-shadow work list. */
public final class BoundedEntityShadowProxyCollector {
    private static final double DETAIL_DISTANCE_SQUARED = 12.0 * 12.0;

    private final LightWorldToken world;
    private final int capacity;
    private final double cameraX;
    private final double cameraY;
    private final double cameraZ;
    private final Comparator<EntityShadowProxy> admissionOrder;
    private final PriorityQueue<EntityShadowProxy> worstFirst;
    private Map<Long, EntityShadowSilhouette> details;
    private int offered;

    public BoundedEntityShadowProxyCollector(
            final LightWorldToken world,
            final int capacity,
            final double cameraX,
            final double cameraY,
            final double cameraZ
    ) {
        this.world = Objects.requireNonNull(world, "world");
        if (capacity < 1 || capacity > LocalVoxelShadowLayout.MAX_ENTITY_PROXIES
                || !Double.isFinite(cameraX) || !Double.isFinite(cameraY) || !Double.isFinite(cameraZ)) {
            throw new IllegalArgumentException("Invalid L6 proxy collector bounds");
        }
        this.capacity = capacity;
        this.cameraX = cameraX;
        this.cameraY = cameraY;
        this.cameraZ = cameraZ;
        this.admissionOrder = (left, right) -> {
            int distanceOrder = Double.compare(
                    left.distanceSquaredTo(cameraX, cameraY, cameraZ),
                    right.distanceSquaredTo(cameraX, cameraY, cameraZ)
            );
            if (distanceOrder != 0) {
                return distanceOrder;
            }
            int volumeOrder = Double.compare(right.volume(), left.volume());
            return volumeOrder != 0 ? volumeOrder : Long.compareUnsigned(left.stableId(), right.stableId());
        };
        this.worstFirst = new PriorityQueue<>(capacity, admissionOrder.reversed());
    }

    public LightWorldToken world() {
        return world;
    }

    public void offer(final EntityShadowProxy proxy) {
        if (proxy != null) {
            offer(proxy, null);
        }
    }

    void offer(final EntityShadowProxy proxy, final EntityShadowSilhouette detail) {
        offered++;
        if (detail != null) {
            offered += detail.boxes().size() - 1;
        }
        if (worstFirst.size() == capacity) {
            EntityShadowProxy worst = worstFirst.peek();
            if (admissionOrder.compare(proxy, worst) >= 0) {
                return;
            }
            worstFirst.remove();
            if (details != null) {
                details.remove(worst.stableId());
            }
        }
        worstFirst.add(proxy);
        if (detail != null) {
            if (details == null) {
                details = new HashMap<>();
            }
            details.put(proxy.stableId(), detail);
        }
    }

    public void offerEntity(final Entity entity, final float partialTick) {
        if (entity instanceof LivingEntity living) {
            List<EntityShadowSilhouette.Box> boxes = EntityShadowSilhouette.boxesFor(entity.getType(), living.isBaby());
            if (!boxes.isEmpty()) {
                EntityShadowProxy fallback = EntityShadowProxy.fromEntity(entity, partialTick, world);
                EntityShadowSilhouette detail = fallback.distanceSquaredTo(cameraX, cameraY, cameraZ)
                        <= DETAIL_DISTANCE_SQUARED
                        ? EntityShadowSilhouette.capture(living, boxes, partialTick)
                        : null;
                offer(fallback, detail);
                return;
            }
        }
        offerAll(EntityShadowProxy.proxiesForEntity(entity, partialTick, world, true));
    }

    public void offerAll(final List<EntityShadowProxy> proxies) {
        if (proxies != null) {
            for (EntityShadowProxy proxy : proxies) {
                offer(proxy);
            }
        }
    }

    public int offered() {
        return offered;
    }

    public List<EntityShadowProxy> finish() {
        List<EntityShadowProxy> ranked = new ArrayList<>(worstFirst);
        ranked.sort(admissionOrder);
        return List.copyOf(ranked);
    }

    EntityShadowProxySnapshot finishSnapshot(final long epoch) {
        List<EntityShadowProxy> proxies = finish();
        if (details == null || details.isEmpty()) {
            return new EntityShadowProxySnapshot(
                    EntityShadowProxySnapshot.CURRENT_VERSION, world, epoch, proxies, offered
            );
        }
        int nearbyProxyCount = 0;
        for (EntityShadowProxy proxy : proxies) {
            if (proxy.distanceSquaredTo(cameraX, cameraY, cameraZ) > DETAIL_DISTANCE_SQUARED) {
                break;
            }
            nearbyProxyCount++;
        }
        return new EntityShadowProxySnapshot(
                EntityShadowProxySnapshot.CURRENT_VERSION, world, epoch, proxies, offered, details, nearbyProxyCount
        );
    }
}
