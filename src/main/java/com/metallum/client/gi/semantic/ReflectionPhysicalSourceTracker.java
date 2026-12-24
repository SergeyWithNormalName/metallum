package com.metallum.client.gi.semantic;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;

/** Reflection source observations, independent of GI grid placement and task admission. */
final class ReflectionPhysicalSourceTracker {
    record Source(Object sectionOwner, long incarnation, long revision) {}

    private final int capacity;
    private final LongSupplier nextIdentifier;
    private final Map<Long, Source> sources = new HashMap<>();

    ReflectionPhysicalSourceTracker(int capacity, LongSupplier nextIdentifier) {
        if (capacity <= 0) throw new IllegalArgumentException("physical source capacity");
        this.capacity = capacity;
        this.nextIdentifier = Objects.requireNonNull(nextIdentifier);
    }

    /** Only an actual source/task capture may establish an incarnation. Capacity fails closed. */
    Source observe(long key, Object sectionOwner) {
        Objects.requireNonNull(sectionOwner, "sectionOwner");
        Source previous = sources.get(key);
        if (previous != null && previous.sectionOwner() == sectionOwner) return previous;
        if (previous == null && sources.size() >= capacity) return null;
        long identifier = nextIdentifier.getAsLong();
        Source source = new Source(sectionOwner, identifier, identifier);
        sources.put(key, source);
        return source;
    }

    /** Read-only: absence or a replacement section never creates/refreshes source authority. */
    Source current(long key, Object sectionOwner) {
        Source source = sources.get(key);
        return source != null && source.sectionOwner() == sectionOwner ? source : null;
    }

    void dirty(long key) {
        Source source = sources.get(key);
        if (source != null) sources.put(key,
                new Source(source.sectionOwner(), source.incarnation(), nextIdentifier.getAsLong()));
    }

    /** A stale RenderSection disposal cannot retire a replacement at the same coordinates. */
    void retire(long key, Object sectionOwner) {
        Source source = sources.get(key);
        if (source != null && source.sectionOwner() == sectionOwner) sources.remove(key);
    }

    void retireColumn(int x, int z) {
        sources.keySet().removeIf(key -> GiSemanticCoordinates.sectionX(key) == x
                && GiSemanticCoordinates.sectionZ(key) == z);
    }

    void clear() { sources.clear(); }
    int size() { return sources.size(); }
}
