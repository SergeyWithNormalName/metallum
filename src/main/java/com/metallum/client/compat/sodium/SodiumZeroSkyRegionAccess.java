package com.metallum.client.compat.sodium;

/** Render-thread state belonging to the currently uploaded section mesh. */
public interface SodiumZeroSkyRegionAccess {
    void metallum$setZeroSkyPassMask(int sectionIndex, int passMask);
    int metallum$getZeroSkyPassMask(int sectionIndex);
    int metallum$reflectionReceivers(int sectionIndex);
}
