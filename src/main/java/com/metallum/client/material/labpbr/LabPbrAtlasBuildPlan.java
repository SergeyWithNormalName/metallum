package com.metallum.client.material.labpbr;

/** Allocation policy for the companion atlases; independent of Minecraft client objects. */
record LabPbrAtlasBuildPlan(boolean fullNormalAtlas, boolean fullSpecularAtlas) {
    static LabPbrAtlasBuildPlan resolve(int authoredMapCount, int eligibleSssFallbackCount, boolean sssEnabled) {
        boolean authoredMaps = authoredMapCount > 0;
        boolean sssFallbacks = sssEnabled && eligibleSssFallbackCount > 0;
        return new LabPbrAtlasBuildPlan(authoredMaps, authoredMaps || sssFallbacks);
    }

    static long estimateRgba8MipBytes(int width, int height, int maxMipLevel) {
        if (width <= 0 || height <= 0) return 0L;
        int mipLimit = Math.max(0, maxMipLevel);
        long texels = 0L;
        int levelWidth = width;
        int levelHeight = height;
        for (int level = 0; level <= mipLimit; level++) {
            texels = Math.addExact(texels, Math.multiplyExact((long) levelWidth, levelHeight));
            if (levelWidth == 1 && levelHeight == 1) break;
            levelWidth = Math.max(1, levelWidth >> 1);
            levelHeight = Math.max(1, levelHeight >> 1);
        }
        return Math.multiplyExact(texels, 4L);
    }
}
