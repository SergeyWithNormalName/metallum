package com.metallum.client.lighting.reflection.geometry;

/** Bounds accepted direct textures without allocating another GPU image or sampler binding. */
final class GeometryReflectionModelMaterialPolicy {
    static final int MAX_DIRECT_TEXTURE_DIMENSION = 8192;

    private GeometryReflectionModelMaterialPolicy() { }

    static boolean supports(int width, int height) {
        return width > 0 && height > 0
                && width <= MAX_DIRECT_TEXTURE_DIMENSION && height <= MAX_DIRECT_TEXTURE_DIMENSION;
    }

    /**
     * A null render-setup sampler means the texture-owned sampler is used. An explicit sampler
     * is compatible only when its complete descriptor matches the live texture sampler.
     */
    static boolean compatibleSamplerDescriptors(String declaredSamplerKey, String textureSamplerKey) {
        return textureSamplerKey != null
                && (declaredSamplerKey == null || declaredSamplerKey.equals(textureSamplerKey));
    }
}
