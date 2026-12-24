package com.metallum.client.lighting.shader;

import com.metallum.client.renderer.PlanarReflectionLayout;

/** Fixed fragment shader binding contract for planar and separately captured cloud reflections. */
public final class PlanarReflectionBindingAbi {
    public static final int TEXTURE_SLOT = PlanarReflectionLayout.TEXTURE_SLOT;
    public static final int SAMPLER_SLOT = PlanarReflectionLayout.SAMPLER_SLOT;
    /** Texture-only image slot; its index is independent from buffer binding 23. */
    public static final int CLOUD_CAPTURE_TEXTURE_SLOT = 23;
    public static final int GEOMETRY_BASE_BUFFER_SLOT = PlanarReflectionLayout.GEOMETRY_BASE_BUFFER_SLOT;
    public static final String GEOMETRY_BASE_BLOCK = "MetallumPlanarGeometryBaseV1";

    private PlanarReflectionBindingAbi() {
    }
}
