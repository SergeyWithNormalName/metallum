package com.metallum.client.lighting.reflection.geometry;

import java.util.List;

/** Small CPU lifecycle seam: only the currently observed owners remain visible to BVH builds. */
final class GeometryReflectionModelSourceCache {
    private Object world;
    private List<GeometryReflectionModelCapture.Source> sources = List.of();
    private long revision;

    GeometryReflectionModelCapture.Snapshot update(Object nextWorld, long frame,
            List<GeometryReflectionModelCapture.Source> nextSources, int unsupportedOwners, int budgetDrops) {
        boolean changed = world != nextWorld || !sameSources(sources, nextSources);
        if (changed) {
            world = nextWorld;
            sources = List.copyOf(nextSources);
            revision++;
        }
        int triangles = 0;
        for (GeometryReflectionModelCapture.Source source : sources) triangles += source.triangleCount();
        return new GeometryReflectionModelCapture.Snapshot(frame, world, sources, triangles,
                unsupportedOwners, budgetDrops, revision);
    }

    /** Remove an owner from the last published visible packet without rebuilding it from retained owners. */
    static List<GeometryReflectionModelCapture.Source> withoutOwner(
            List<GeometryReflectionModelCapture.Source> sources, String ownerId, String kindPrefix) {
        if (sources == null || sources.isEmpty() || ownerId == null || kindPrefix == null) return List.of();
        return sources.stream()
                .filter(source -> !(source.owner().equals(ownerId) && source.kind().startsWith(kindPrefix)))
                .toList();
    }

    static boolean offscreenRetentionExpired(long currentFrame, long lastSeenFrame) {
        return currentFrame > lastSeenFrame
                && currentFrame - lastSeenFrame > GeometryReflectionModelCapture.MAX_OFFSCREEN_RETENTION_FRAMES;
    }

    private static boolean sameSources(List<GeometryReflectionModelCapture.Source> left,
            List<GeometryReflectionModelCapture.Source> right) {
        if (left.size() != right.size()) return false;
        for (int i = 0; i < left.size(); i++) if (left.get(i) != right.get(i)) return false;
        return true;
    }
}
