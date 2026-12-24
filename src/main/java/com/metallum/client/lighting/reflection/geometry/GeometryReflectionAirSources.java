package com.metallum.client.lighting.reflection.geometry;

import com.metallum.client.gi.semantic.GiSemanticController.ReflectionRootAuthority;
import net.minecraft.core.SectionPos;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongPredicate;
import org.jspecify.annotations.Nullable;

/** Scene-lock-owned AIR observations and named requests; never GI mesh/task ownership. */
final class GeometryReflectionAirSources {
    record Observation(Object chunk, Object section, boolean loaded, boolean inHeight, boolean onlyAir) {}
    record Authority(Object manager, Object world, ReflectionRootAuthority root, long atlas, long key, Object owner,
            Object chunk, Object section, long sourceEpoch, long hardFloor, long incarnation, long revision) {}
    private record Request(Authority source, Thread thread) {}
    private final int capacity;
    private final Map<Long, Authority> sources = new HashMap<>();
    private final Map<Long, Request> requests = new HashMap<>();
    private long identifier;
    GeometryReflectionAirSources(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("air source capacity");
        this.capacity = capacity;
    }
    @Nullable Authority observe(Object manager, Object world, long atlas, long key, Object owner,
            long sourceEpoch, long hardFloor, @Nullable ReflectionRootAuthority root, @Nullable Observation observation) {
        if (!validObservation(manager, world, owner, root, observation)) return null;
        Authority previous = sources.get(key);
        if (previous != null && matches(previous, manager, world, atlas, key, owner, sourceEpoch, hardFloor, root, observation)) return previous;
        if (previous == null && sources.size() >= capacity) return null;
        long id = identifier = Math.incrementExact(identifier);
        Authority source = new Authority(manager, world, root, atlas, key, owner, observation.chunk(), observation.section(),
                sourceEpoch, hardFloor, id, id);
        sources.put(key, source); requests.remove(key); return source;
    }
    boolean current(Authority source, Object manager, Object world, long atlas, long key, Object owner,
            long sourceEpoch, long hardFloor, @Nullable ReflectionRootAuthority root, @Nullable Observation observation) {
        return source != null && sources.get(key) == source && validObservation(manager, world, owner, root, observation)
                && matches(source, manager, world, atlas, key, owner, sourceEpoch, hardFloor, root, observation);
    }
    private static boolean validObservation(Object manager, Object world, Object owner, ReflectionRootAuthority root, Observation observation) {
        return manager != null && world != null && owner != null && root != null && observation != null
                && observation.chunk() != null && observation.section() != null
                && observation.loaded() && observation.inHeight() && observation.onlyAir();
    }
    private static boolean matches(Authority source, Object manager, Object world, long atlas, long key, Object owner,
            long sourceEpoch, long hardFloor, ReflectionRootAuthority root, Observation observation) {
        return source.manager() == manager && source.world() == world && source.atlas() == atlas
                && source.key() == key && source.owner() == owner
                && source.sourceEpoch() == sourceEpoch && source.hardFloor() == hardFloor
                && source.root().equals(root) && source.chunk() == observation.chunk() && source.section() == observation.section();
    }
    boolean queue(Authority source) {
        if (source == null || sources.get(source.key()) != source) return false;
        requests.put(source.key(), new Request(source, Thread.currentThread())); return true;
    }
    @Nullable Authority claim(long key, Object manager, Object owner) {
        Request request = requests.remove(key);
        return request != null && request.thread() == Thread.currentThread() && request.source().manager() == manager
                && request.source().owner() == owner
                && sources.get(key) == request.source() ? request.source() : null;
    }
    void retire(Object world, long key, Object owner) {
        Authority source = sources.get(key);
        if (source != null && source.world() == world && source.owner() == owner) { sources.remove(key); requests.remove(key); }
    }
    /** Actual RenderSection disposal also retires pending-only observations before any geometry bind. */
    void retireOwner(Object owner) {
        sources.entrySet().removeIf(entry -> {
            boolean remove = entry.getValue().owner() == owner;
            if (remove) requests.remove(entry.getKey());
            return remove;
        });
    }
    void invalidate(Object world, long key) {
        Authority source = sources.get(key);
        if (source != null && source.world() == world) { sources.remove(key); requests.remove(key); }
    }
    void invalidateRange(Object world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        sources.entrySet().removeIf(e -> {
            long k = e.getKey();
            boolean remove = e.getValue().world() == world && SectionPos.x(k) >= minX && SectionPos.x(k) <= maxX
                    && SectionPos.y(k) >= minY && SectionPos.y(k) <= maxY && SectionPos.z(k) >= minZ && SectionPos.z(k) <= maxZ;
            if (remove) requests.remove(k); return remove;
        });
    }
    void column(Object world, int x, int z) {
        sources.entrySet().removeIf(e -> {
            boolean remove = e.getValue().world() == world && SectionPos.x(e.getKey()) == x && SectionPos.z(e.getKey()) == z;
            if (remove) requests.remove(e.getKey()); return remove;
        });
    }
    /** Evicted old proof becomes unverifiable; later actual capture always gets a fresh ID. */
    void prune(LongPredicate relevant) {
        sources.keySet().removeIf(key -> {
            boolean remove = !relevant.test(key);
            if (remove) requests.remove(key);
            return remove;
        });
    }
    void clear() { sources.clear(); requests.clear(); }
    int size() { return sources.size(); }
}
