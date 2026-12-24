package com.metallum.client.compat.sodium;

/** Primitive hand-off from Sodium's finalized live BSP to modified mesh publication. */
public interface SodiumG5CarrierUpdatedQuadsAccess {
    void metallum$setLiveHasG5Carrier(boolean liveHasG5Carrier);

    boolean metallum$liveHasG5Carrier();
}
