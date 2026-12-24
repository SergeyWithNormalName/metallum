package com.metallum.client.lighting.reflection.geometry;

/** One-use proof for a real non-null Sodium task created inside its exact updateChunks scope. */
final class GeometryReflectionOrdinaryTaskReceipt {
    record Authority(Object world, long atlas, long key, Object owner, Object task,
            long sourceEpoch, long presentationGeneration, long hardFloor) {
        boolean matches(Object candidateWorld, long candidateAtlas, long candidateKey,
                Object candidateOwner, Object candidateTask, long candidateSourceEpoch,
                long candidatePresentationGeneration, long candidateHardFloor) {
            return world == candidateWorld && atlas == candidateAtlas && key == candidateKey
                    && owner == candidateOwner && task == candidateTask
                    && sourceEpoch == candidateSourceEpoch
                    && presentationGeneration == candidatePresentationGeneration && hardFloor == candidateHardFloor;
        }

        BoundTaskAuthority boundTaskAuthority(long outputSourceEpoch, long currentHardFloor, long sceneTask) {
            return new BoundTaskAuthority(world, atlas, key, owner, task,
                    outputSourceEpoch, currentHardFloor, sceneTask);
        }
    }

    /** Short-lived binding carried until the stamp is installed on the exact returned task. */
    record BoundTaskAuthority(Object world, long atlas, long key, Object owner, Object task,
            long sourceEpoch, long hardFloor, long sceneTask) {
        OutputAuthority outputAuthority() {
            return new OutputAuthority(world, atlas, key, owner, sourceEpoch, hardFloor, sceneTask);
        }
    }

    /** Detached after the exact Sodium task has accepted the stamp; does not retain task objects. */
    record OutputAuthority(Object world, long atlas, long key, Object owner,
            long sourceEpoch, long hardFloor, long sceneTask) {}

    private enum State { ISSUED, CONSUMED, CANCELLED }

    private final Object world;
    private final long atlas;
    private final long key;
    private final Object owner;
    private final Object task;
    private final long sourceEpoch;
    private final long presentationGeneration;
    private final long hardFloor;
    private State state = State.ISSUED;

    private GeometryReflectionOrdinaryTaskReceipt(Object world, long atlas, long key,
            Object owner, Object task, long sourceEpoch, long presentationGeneration, long hardFloor) {
        this.world = world;
        this.atlas = atlas;
        this.key = key;
        this.owner = owner;
        this.task = task;
        this.sourceEpoch = sourceEpoch;
        this.presentationGeneration = presentationGeneration;
        this.hardFloor = hardFloor;
    }

    static GeometryReflectionOrdinaryTaskReceipt issue(Object world, long atlas, long key,
            Object owner, Object task, long sourceEpoch, long presentationGeneration, long hardFloor) {
        if (world == null || owner == null || task == null || sourceEpoch < 0L
                || presentationGeneration < 0L || hardFloor < 0L) return null;
        return new GeometryReflectionOrdinaryTaskReceipt(world, atlas, key, owner, task,
                sourceEpoch, presentationGeneration, hardFloor);
    }

    /** Every attempt consumes the receipt, including a mismatched one. */
    synchronized Authority consume(Object world, long atlas, long key, Object owner,
            Object task, long sourceEpoch, long presentationGeneration, long hardFloor) {
        if (state != State.ISSUED) return null;
        state = State.CONSUMED;
        if (this.world != world || this.atlas != atlas || this.key != key || this.owner != owner
                || this.task != task || this.sourceEpoch != sourceEpoch
                || this.presentationGeneration != presentationGeneration || this.hardFloor != hardFloor) return null;
        return new Authority(this.world, this.atlas, this.key, this.owner, this.task,
                this.sourceEpoch, this.presentationGeneration, this.hardFloor);
    }

    synchronized boolean cancel() {
        if (state != State.ISSUED) return false;
        state = State.CANCELLED;
        return true;
    }
}
