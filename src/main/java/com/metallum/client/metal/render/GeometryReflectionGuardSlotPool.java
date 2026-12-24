package com.metallum.client.metal.render;

/** Fixed immutable guard-buffer slots, retired by the encoder's successful completion watermark. */
final class GeometryReflectionGuardSlotPool {
    private final boolean[] reusable;
    private final boolean[] retired;
    private final long[] lastUseSubmit;
    private final long[] retiredEpoch;
    private final long[] slotEpoch;
    private long completedSubmitIndex = -1L;

    GeometryReflectionGuardSlotPool(int slotCount) {
        if (slotCount <= 0) {
            throw new IllegalArgumentException("Guard slot count must be positive");
        }
        this.reusable = new boolean[slotCount];
        java.util.Arrays.fill(this.reusable, true);
        this.retired = new boolean[slotCount];
        this.lastUseSubmit = new long[slotCount];
        this.retiredEpoch = new long[slotCount];
        this.slotEpoch = new long[slotCount];
        java.util.Arrays.fill(this.lastUseSubmit, -1L);
        java.util.Arrays.fill(this.retiredEpoch, -1L);
    }

    int slotCount() {
        return this.reusable.length;
    }

    void advanceCompleted(long completedSubmitIndex) {
        if (completedSubmitIndex <= this.completedSubmitIndex) return;
        this.completedSubmitIndex = completedSubmitIndex;
        for (int slot = 0; slot < this.reusable.length; slot++) {
            if (this.retired[slot] && this.lastUseSubmit[slot] <= this.completedSubmitIndex
                    && this.retiredEpoch[slot] == this.slotEpoch[slot]) {
                this.retired[slot] = false;
                this.reusable[slot] = true;
                this.lastUseSubmit[slot] = -1L;
                this.retiredEpoch[slot] = -1L;
            }
        }
    }

    int findWritableSlot(int currentSlot) {
        for (int slot = 0; slot < this.reusable.length; slot++) {
            if (this.reusable[slot] && slot != currentSlot) return slot;
        }
        return -1;
    }

    void publish(int slot) {
        if (slot < 0 || slot >= this.reusable.length || !this.reusable[slot]) {
            throw new IllegalStateException("guard slot is not writable");
        }
        this.slotEpoch[slot]++;
        this.reusable[slot] = false;
        this.retired[slot] = false;
        this.lastUseSubmit[slot] = -1L;
        this.retiredEpoch[slot] = -1L;
    }

    void noteUse(int slot, long submitIndex) {
        if (slot < 0 || slot >= this.reusable.length || this.reusable[slot] || this.retired[slot]) {
            throw new IllegalStateException("guard slot is not active for binding");
        }
        this.lastUseSubmit[slot] = Math.max(this.lastUseSubmit[slot], submitIndex);
    }

    void retire(int slot) {
        if (slot < 0 || slot >= this.reusable.length || this.reusable[slot] || this.retired[slot]) {
            throw new IllegalStateException("guard slot is not active for retirement");
        }
        this.retired[slot] = true;
        this.retiredEpoch[slot] = this.slotEpoch[slot];
        if (this.lastUseSubmit[slot] <= this.completedSubmitIndex) {
            this.retired[slot] = false;
            this.reusable[slot] = true;
            this.lastUseSubmit[slot] = -1L;
            this.retiredEpoch[slot] = -1L;
        }
    }

    boolean isReusable(int slot) {
        return slot >= 0 && slot < this.reusable.length && this.reusable[slot];
    }

    String diagnosticState(int currentSlot, long currentSubmit) {
        StringBuilder state = new StringBuilder(this.reusable.length * 52);
        for (int slot = 0; slot < this.reusable.length; slot++) {
            if (slot > 0) state.append(';');
            state.append(slot).append('=')
                    .append(slot == currentSlot ? "current" : this.retired[slot] ? "retired"
                            : this.reusable[slot] ? "free" : "published")
                    .append(":epoch=").append(this.slotEpoch[slot])
                    .append(":last_use=").append(this.lastUseSubmit[slot])
                    .append(":submit_pin=").append(this.lastUseSubmit[slot] == currentSubmit ? 1 : 0);
        }
        return state.toString();
    }
}
