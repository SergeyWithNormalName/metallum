package com.metallum.client.lighting;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable, bounded and deterministically ordered proxy view for one extracted entity frame. */
public record EntityShadowProxySnapshot(
        int version,
        LightWorldToken world,
        long epoch,
        List<EntityShadowProxy> proxies,
        int offeredCount,
        Map<Long, EntityShadowSilhouette> details,
        int nearbyProxyCount
) {
    public static final int CURRENT_VERSION = 1;
    private static final int MAX_EXTRA_DETAIL_PROXIES = 12;

    public EntityShadowProxySnapshot(
            final int version, final LightWorldToken world, final long epoch,
            final List<EntityShadowProxy> proxies, final int offeredCount
    ) {
        this(version, world, epoch, proxies, offeredCount, Map.of(), 0);
    }

    public EntityShadowProxySnapshot {
        if (version != CURRENT_VERSION || epoch < 0L || offeredCount < 0) {
            throw new IllegalArgumentException("Invalid L6 proxy snapshot header");
        }
        Objects.requireNonNull(world, "world");
        proxies = List.copyOf(Objects.requireNonNull(proxies, "proxies"));
        details = Map.copyOf(details);
        if (offeredCount < proxies.size()) {
            throw new IllegalArgumentException("Proxy snapshot offered count is below its retained count");
        }
        if (nearbyProxyCount < 0 || nearbyProxyCount > proxies.size()) {
            throw new IllegalArgumentException("Invalid count of nearby shadow casters");
        }
    }

    EntityShadowProxySnapshot withDetail(final int capacity) {
        if (details.isEmpty()) {
            return this;
        }
        // Use the active GPU preset. Prefer free slots, then borrow up to a third of the
        // budget from the farthest casters while always retaining those within detail range.
        int baseCount = Math.min(proxies.size(), capacity);
        int replaceable = Math.min(capacity / 3, Math.max(0, baseCount - nearbyProxyCount));
        int spare = Math.min(capacity - baseCount + replaceable, MAX_EXTRA_DETAIL_PROXIES);
        if (spare == 0) {
            return this;
        }
        List<EntityShadowProxy> resolved = new ArrayList<>(capacity);
        for (int index = 0; index < baseCount && resolved.size() < capacity; index++) {
            EntityShadowProxy proxy = proxies.get(index);
            EntityShadowSilhouette detail = details.get(proxy.stableId());
            if (detail != null && detail.boxes().size() - 1 <= spare) {
                detail.appendProxies(proxy, resolved);
                spare -= detail.boxes().size() - 1;
            } else {
                resolved.add(proxy);
            }
        }
        return new EntityShadowProxySnapshot(version, world, epoch, resolved, offeredCount);
    }

    public int droppedCount() {
        return offeredCount - proxies.size();
    }
}
