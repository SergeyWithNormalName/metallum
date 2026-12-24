package com.metallum.client.material.labpbr;

/** External fragment textures: Sodium 1/2, LabPBR 3/4, chest 5, GI 6..9,
 * history 10, planar 11, cloud 12 and CSM 13..15. No Java/Swift packet changes. */
public final class LabPbrBindingAbi {
    public static final int NORMAL_SLOT = 3;
    public static final int SPECULAR_SLOT = 4;
    public static final String NORMAL_SAMPLER = "metallumLabPbrNormal";
    public static final String SPECULAR_SAMPLER = "metallumLabPbrSpecular";

    private LabPbrBindingAbi() {}

    public static boolean isExternalSampler(String name) {
        return NORMAL_SAMPLER.equals(name) || SPECULAR_SAMPLER.equals(name);
    }

    public static boolean ownsTextureSlot(int slot) {
        return slot == NORMAL_SLOT || slot == SPECULAR_SLOT;
    }

    public static void validateMsl(String source) {
        validate(source, NORMAL_SAMPLER, NORMAL_SLOT);
        validate(source, SPECULAR_SAMPLER, SPECULAR_SLOT);
    }

    public static void validateSpecularOnlyMsl(String source) {
        if (source.contains(NORMAL_SAMPLER + " [[texture(")
                || source.contains(NORMAL_SAMPLER + "Smplr [[sampler(")) {
            throw new IllegalStateException("Thin SSS fallback exposed an authored normal binding");
        }
        // Thin SSS uses texelFetch, whose Metal lowering reads the texture without a sampler.
        if (!source.contains(SPECULAR_SAMPLER + " [[texture(" + SPECULAR_SLOT + ")]]")) {
            throw new IllegalStateException("Thin SSS specular texture is missing from Metal slot " + SPECULAR_SLOT);
        }
        if (source.contains(SPECULAR_SAMPLER + "Smplr [[sampler(")
                && !source.contains(SPECULAR_SAMPLER + "Smplr [[sampler(" + SPECULAR_SLOT + ")]]")) {
            throw new IllegalStateException("Thin SSS specular sampler is assigned to the wrong Metal slot");
        }
    }

    private static void validate(String source, String name, int slot) {
        if (!source.contains(name + " [[texture(" + slot + ")]]")
                || !source.contains(name + "Smplr [[sampler(" + slot + ")]]")) {
            throw new IllegalStateException("LabPBR texture/sampler missing from Metal slot " + slot + ": " + name);
        }
    }
}
