package com.metallum.client.lighting.reflection.geometry;

/** Java external atlas binding: existing Sodium samplers1/2, GI6..9, history10,
 * planar11, cloud12, CSM13..15. Slot5 is checked against canonical resources and emitted MSL. */
public final class ChestReflectionBindingAbi {
    public static final int TEXTURE_SLOT = 5;
    public static final String SAMPLER = "metallumChestAtlasV1";
    public static final int ATLAS_FLAG = 8;
    public static final int CULL_FLAG = 16;
    private ChestReflectionBindingAbi() { }
    public static void validateMsl(String msl) {
        if (!msl.contains(SAMPLER + " [[texture(5)]]")
                || !msl.contains(SAMPLER + "Smplr [[sampler(5)]]"))
            throw new IllegalStateException("chest atlas actual texture/sampler slot5 missing");
    }
}
