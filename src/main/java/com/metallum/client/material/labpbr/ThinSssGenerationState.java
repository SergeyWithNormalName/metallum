package com.metallum.client.material.labpbr;

/** Pure generation gate: a model set is publishable only after reload completion and current tags. */
final class ThinSssGenerationState {
    record Snapshot(long revision, boolean modelsReady, boolean tagsReady) {
        boolean publishable() { return modelsReady && tagsReady; }
    }

    private long revision;
    private boolean modelsReady;
    private boolean tagsReady;

    void beginResourceReload() {
        revision++;
        modelsReady = false;
        // Keep currently applied tags valid until the server sends their replacement.
    }

    void modelsStaged() {
        revision++;
        modelsReady = false;
    }

    void modelsReloadFinished() {
        revision++;
        modelsReady = true;
    }

    void tagsApplied() {
        revision++;
        tagsReady = true;
    }

    void disconnected() {
        revision++;
        tagsReady = false;
    }

    Snapshot snapshot() { return new Snapshot(revision, modelsReady, tagsReady); }

    boolean isCurrentAndPublishable(Snapshot expected) {
        Snapshot current = snapshot();
        return expected.revision() == current.revision() && current.publishable();
    }
}
