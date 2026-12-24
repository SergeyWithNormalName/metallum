package com.metallum.client.lighting.reflection.geometry;

/** Small CPU-only contract for entity texture sampler compatibility. */
public final class GeometryReflectionModelSamplerPolicyTests {
    private GeometryReflectionModelSamplerPolicyTests() { }

    public static void run() {
        String descriptorA = new String("REPEAT/REPEAT/NEAREST/NEAREST/1/0x0.0p0/Never/temporalMipBias=false");
        String descriptorB = new String("REPEAT/REPEAT/NEAREST/NEAREST/1/0x0.0p0/Never/temporalMipBias=false");
        String incompatible = "CLAMP_TO_EDGE/REPEAT/NEAREST/NEAREST/1/0x0.0p0/Never/temporalMipBias=false";
        require(descriptorA != descriptorB, "test descriptors must be distinct objects");
        require(GeometryReflectionModelMaterialPolicy.compatibleSamplerDescriptors(null, descriptorA),
                "an omitted render-setup sampler uses the live texture sampler");
        require(GeometryReflectionModelMaterialPolicy.compatibleSamplerDescriptors(descriptorA, descriptorB),
                "distinct sampler objects with identical complete descriptors are compatible");
        require(!GeometryReflectionModelMaterialPolicy.compatibleSamplerDescriptors(descriptorA, incompatible),
                "an explicit descriptor mismatch is rejected");
        require(!GeometryReflectionModelMaterialPolicy.compatibleSamplerDescriptors(descriptorA, null)
                        && !GeometryReflectionModelMaterialPolicy.compatibleSamplerDescriptors(null, null),
                "missing live texture sampler descriptor fails closed");
    }

    public static void main(String[] args) {
        run();
        System.out.println("GEOMETRY_REFLECTION_SAMPLER_POLICY PASS null-default/value-equality/mismatch/fail-closed");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
