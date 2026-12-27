package com.metallum.client.lighting.reflection.geometry;

/** Separate ownership from GI, direct-light and compact-position carrier state. */
public interface GeometryReflectionAccess {
    interface Section {
        void metallum$geometryBind(Object world, long key);
        Object metallum$geometryWorld();
        long metallum$geometryKey();
        boolean metallum$geometryHasPendingMesh();
        void metallum$noteTerrainMeshTask(int submitTime);
        boolean metallum$hasTerrainMeshTaskAt(int submitTime);
        boolean metallum$geometryDisposed();
        long metallum$geometryPositionKey();
        void metallum$rememberAcceptedTerrainBounds(GeometryReflectionTerrainPagePublisher.BoundsReceipt receipt);
        GeometryReflectionTerrainPagePublisher.BoundsReceipt metallum$acceptedTerrainBounds();
    }
    interface Scheduler {
        Class<?> metallum$geometrySchedulerClass();
    }
    interface Task {
        void metallum$geometryStamp(GeometryReflectionScene.Stamp stamp);
        void metallum$terrainPageTicket(GeometryReflectionTerrainPagePublisher.Ticket ticket);
        void metallum$terrainBoundsTicket(GeometryReflectionTerrainPagePublisher.BoundsTicket ticket);
        boolean metallum$hasTerrainPageTicket();
        GeometryReflectionScene.Stamp metallum$geometryStamp();
        long metallum$geometryContextOriginKey();
    }
    interface Output {
        GeometryReflectionScene.Candidate metallum$geometryTake();
        GeometryReflectionTerrainPagePublisher.Capture metallum$terrainPageTake();
        GeometryReflectionTerrainPagePublisher.BoundsReceipt metallum$terrainBoundsTake();
    }
}
