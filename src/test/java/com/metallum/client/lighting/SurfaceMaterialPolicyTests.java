package com.metallum.client.lighting;

import com.metallum.client.gi.semantic.GiSemanticMaterial;
import com.metallum.client.gi.semantic.GiSemanticPacking;
import com.metallum.client.gi.receiver.GiReceiverCompatibility;
import com.metallum.client.gi.receiver.CompactPositionCarrierSafety;
import com.metallum.client.hdr.HdrEmissionVertex;
import com.metallum.client.hdr.SodiumHdrShaderPatcher;
import com.metallum.client.compat.sodium.SodiumHdrSemantic;
import com.metallum.client.lighting.reflection.VertexReflectionExperiment;
import com.metallum.client.lighting.reflection.VoxelReflectionFace;
import com.metallum.client.compat.sodium.SodiumRainExposureSnapshot;
import net.caffeinemc.mods.sodium.api.memory.MemoryIntrinsics;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.impl.CompactChunkVertex;
import net.minecraft.server.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.world.level.block.Blocks;
import org.lwjgl.system.MemoryUtil;

/** Deterministic numerical and compact-ABI checks for the L8 surface material policy. */
public final class SurfaceMaterialPolicyTests {
    private SurfaceMaterialPolicyTests() {
    }

    public static void main(final String[] args) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        com.metallum.client.metal.render.HeatHazeTests.checkMaterials();
        testVanillaDefaults();
        testCompactSemanticCoexistence();
        testIceMaterials();
        testGiSharedVoxelReflectionPolicy();
        testReflectionFaceCarrier();
        testWaterSurfaceDoesNotBecomeACausticReceiver();
        testFresnelAndGgx();
        testRainExposureSnapshot();
        testWeatherIndependentRainCarrier();
        testWetnessAndAbsorption();
        testComprehensiveBlockClassifications();
        testWetSurfaceRoughnessBounds();
        System.out.println("PASS L8 GGX, water/glass optics, wetness, and compact material policy tests");
    }

    private static void testVanillaDefaults() {
        require(SurfaceMaterialPolicy.forBlock(Blocks.STONE.defaultBlockState())
                        == SurfaceMaterialPolicy.STONE,
                "stone did not resolve the bounded wet-stone profile");
        require(SurfaceMaterialPolicy.forBlock(Blocks.OAK_PLANKS.defaultBlockState())
                        == SurfaceMaterialPolicy.WOOD,
                "planks did not resolve the bounded wet-wood profile");
        require(SurfaceMaterialPolicy.forBlock(Blocks.SNOW_BLOCK.defaultBlockState())
                        == SurfaceMaterialPolicy.POROUS,
                "snow did not resolve the non-glazing porous profile");
        require(SurfaceMaterialPolicy.forBlock(Blocks.IRON_BLOCK.defaultBlockState())
                        == SurfaceMaterialPolicy.METAL,
                "iron block did not resolve the metal material");
        require(SurfaceMaterialPolicy.forBlock(Blocks.REDSTONE_BLOCK.defaultBlockState())
                        == SurfaceMaterialPolicy.STONE,
                "solid redstone must keep mineral optics even when its sound is metallic");
        require(SurfaceMaterialPolicy.forBlock(Blocks.COPPER_BLOCK.weathering().unaffected().defaultBlockState())
                        == SurfaceMaterialPolicy.METAL,
                "copper block did not resolve the metal material");
        require(SurfaceMaterialPolicy.forBlock(Blocks.COPPER_BLOCK.weathering().oxidized().defaultBlockState())
                        == SurfaceMaterialPolicy.STONE,
                "oxidized copper did not resolve the stone material");
        require(SurfaceMaterialPolicy.forBlock(Blocks.COPPER_BLOCK.weathering().weathered().defaultBlockState())
                        == SurfaceMaterialPolicy.STONE,
                "weathered copper did not resolve the stone material");
        require(SurfaceMaterialPolicy.forBlock(Blocks.OAK_SAPLING.defaultBlockState())
                        == SurfaceMaterialPolicy.POROUS,
                "oak sapling did not resolve the porous material");
        require(SurfaceMaterialPolicy.forBlock(Blocks.MOSS_BLOCK.defaultBlockState())
                        == SurfaceMaterialPolicy.POROUS,
                "moss block did not resolve the porous material");
        require(SurfaceMaterialPolicy.forBlock(Blocks.GLASS.defaultBlockState())
                        == SurfaceMaterialPolicy.GLASS,
                "glass block did not resolve the transmissive CPU policy");
        require(SodiumHdrSemantic.terrainGlassKind(Blocks.GLASS.defaultBlockState())
                        == SodiumHdrSemantic.GLASS_KIND_CLEAR
                        && SodiumHdrSemantic.terrainGlassKind(Blocks.GLASS_PANE.defaultBlockState())
                        == SodiumHdrSemantic.GLASS_KIND_CLEAR
                        && SodiumHdrSemantic.terrainGlassKind(
                        Blocks.STAINED_GLASS.red().defaultBlockState())
                        == SodiumHdrSemantic.GLASS_KIND_STAINED
                        && SodiumHdrSemantic.terrainGlassKind(
                        Blocks.STAINED_GLASS_PANE.blue().defaultBlockState())
                        == SodiumHdrSemantic.GLASS_KIND_STAINED
                        && SodiumHdrSemantic.terrainGlassKind(Blocks.TINTED_GLASS.defaultBlockState())
                        == SodiumHdrSemantic.GLASS_KIND_TINTED,
                "vanilla glass block/pane categories did not map to compact optical tags");
        require(close(SurfaceMaterialPolicy.WATER.transmission(), 0.30f)
                        && close(SurfaceMaterialPolicy.GLASS.transmission(), 0.92f)
                        && SurfaceMaterialPolicy.WATER.transmission()
                        < SurfaceMaterialPolicy.GLASS.transmission(),
                "water lost its vanilla-first diffuse/transmission balance");
        require(SurfaceMaterialPolicy.forTerrain(
                        Blocks.OAK_LEAVES.defaultBlockState(), false)
                        == SurfaceMaterialPolicy.POROUS
                        && SurfaceMaterialPolicy.forTerrain(
                        Blocks.GRASS_BLOCK.defaultBlockState(), false)
                        == SurfaceMaterialPolicy.DIELECTRIC,
                "cutout foliage or grass entered the wrong material profile");
        require(SurfaceMaterialPolicy.forTerrain(
                        Blocks.SLIME_BLOCK.defaultBlockState(), true)
                        == SurfaceMaterialPolicy.GLASS,
                "genuine translucent terrain lost its conservative glass fallback");
        require(SurfaceMaterialPolicy.forTerrain(
                        Blocks.WATER.defaultBlockState(), true)
                        == SurfaceMaterialPolicy.WATER,
                "water terrain fell through to the generic translucent material path");
        require(SodiumHdrSemantic.terrainSurfaceClass(
                        SurfaceMaterialPolicy.Kind.WATER, true, false)
                        == SodiumHdrSemantic.SURFACE_CLASS_WATER,
                "water terrain was not forwarded to the compact water surface class");
        require(SodiumHdrSemantic.SURFACE_CLASS_METAL
                        != SodiumHdrSemantic.SURFACE_CLASS_SMOOTH_DIELECTRIC
                        && SodiumHdrSemantic.SURFACE_CLASS_WATER
                        != SodiumHdrSemantic.SURFACE_CLASS_METAL
                        && SodiumHdrSemantic.SURFACE_CLASS_GLASS
                        != SodiumHdrSemantic.SURFACE_CLASS_WATER
                        && SodiumHdrSemantic.SURFACE_CLASS_STONE
                        != SodiumHdrSemantic.SURFACE_CLASS_WOOD
                        && SodiumHdrSemantic.SURFACE_CLASS_WOOD
                        != SodiumHdrSemantic.SURFACE_CLASS_POROUS,
                "compact L8 surface classes are not distinct");
    }

    private static void testCompactSemanticCoexistence() {
        int metal = SodiumHdrShaderPatcher.packMaterialBits(
                2, SodiumHdrShaderPatcher.HDR_VERTEX_EXACT_BIT);
        int smooth = SodiumHdrShaderPatcher.packMaterialBits(
                4, SodiumHdrShaderPatcher.HDR_VERTEX_EXACT_BIT);
        int water = SodiumHdrShaderPatcher.packMaterialBits(
                3, SodiumHdrShaderPatcher.HDR_VERTEX_EXACT_BIT);
        int glass = SodiumHdrShaderPatcher.packMaterialBits(
                6, SodiumHdrShaderPatcher.HDR_VERTEX_EXACT_BIT);
        int stone = SodiumHdrShaderPatcher.packMaterialBits(
                1, SodiumHdrShaderPatcher.HDR_VERTEX_EXACT_BIT);
        int wood = SodiumHdrShaderPatcher.packMaterialBits(
                5, SodiumHdrShaderPatcher.HDR_VERTEX_EXACT_BIT);
        int porous = SodiumHdrShaderPatcher.packMaterialBits(
                7, SodiumHdrShaderPatcher.HDR_VERTEX_EXACT_BIT);
        require(metal == 130 && smooth == 132 && water == 131 && glass == 134
                        && stone == 129 && wood == 133 && porous == 135,
                "non-emissive L8 classes changed their compact material encoding");
        require(((metal >> 3) & 15) == 0 && ((metal >> 7) & 1) == 1
                        && ((smooth >> 3) & 15) == 0 && ((smooth >> 7) & 1) == 1
                        && ((water >> 3) & 15) == 0 && ((water >> 7) & 1) == 1
                        && ((glass >> 3) & 15) == 0 && ((glass >> 7) & 1) == 1,
                "L8 surface class aliases a non-zero emission strength");
        require(SodiumHdrSemantic.materialBaseForSurfaceClass(
                        1, SodiumHdrSemantic.SURFACE_CLASS_WATER) == 3
                        && SodiumHdrSemantic.materialBaseForSurfaceClass(
                        5, SodiumHdrSemantic.SURFACE_CLASS_METAL) == 2
                        && SodiumHdrSemantic.materialBaseForSurfaceClass(
                        3, SodiumHdrSemantic.SURFACE_CLASS_SMOOTH_DIELECTRIC) == 4
                        && SodiumHdrSemantic.materialBaseForSurfaceClass(
                        1, SodiumHdrSemantic.SURFACE_CLASS_GLASS) == 6
                        && SodiumHdrSemantic.materialBaseForSurfaceClass(
                        0, SodiumHdrSemantic.SURFACE_CLASS_STONE) == 1
                        && SodiumHdrSemantic.materialBaseForSurfaceClass(
                        0, SodiumHdrSemantic.SURFACE_CLASS_WOOD) == 5
                        && SodiumHdrSemantic.materialBaseForSurfaceClass(
                        0, SodiumHdrSemantic.SURFACE_CLASS_POROUS) == 7,
                "remesh-time L8 surface classes did not override arbitrary Sodium bases");
        require(SodiumHdrSemantic.materialBaseForSurfaceClass(
                        5, SodiumHdrSemantic.SURFACE_CLASS_DIELECTRIC) == 0,
                "rain-facing dielectric did not receive the reserved compact base");

        int exactEmission = SodiumHdrShaderPatcher.packMaterialBits(
                5, SodiumHdrShaderPatcher.encodeVertexSemantic(15, true));
        require(exactEmission == 253 && ((exactEmission >> 3) & 15) == 15,
                "L8 compact material policy changed exact HDR emission");

        for (int glassKind = SodiumHdrSemantic.GLASS_KIND_CLEAR;
             glassKind <= SodiumHdrSemantic.GLASS_KIND_TINTED; glassKind++) {
            ChunkVertexEncoder.Vertex[] vertices = testQuad(0xff6a92c4, 0x00f000a0);
            SodiumHdrSemantic.tagQuad(vertices, 0, false, SodiumHdrSemantic.SURFACE_CLASS_GLASS,
                    false, 0, 0, 0, glassKind);
            int packed = SodiumHdrSemantic.packMaterialBits(0, vertices);
            int expected = switch (glassKind) {
                case SodiumHdrSemantic.GLASS_KIND_CLEAR -> 0x86;
                case SodiumHdrSemantic.GLASS_KIND_STAINED -> 0xc6;
                case SodiumHdrSemantic.GLASS_KIND_TINTED -> 0xe6;
                default -> throw new AssertionError("Unexpected glass kind " + glassKind);
            };
            require(packed == expected
                            && SodiumHdrSemantic.glassKindFromPackedMaterial(packed) == glassKind
                            && ((packed >>> 7) & 1) == 1,
                    "glass subtype collided with the base/HDR material bits: " + glassKind);
            for (ChunkVertexEncoder.Vertex vertex : vertices) {
                require(vertex.color == 0xff6a92c4,
                        "glass metadata modified authored texture tint/color");
            }
        }
    }

    private static void testIceMaterials() {
        var ice = SurfaceMaterialPolicy.forTerrain(Blocks.ICE.defaultBlockState(), true);
        var packedIce = SurfaceMaterialPolicy.forTerrain(Blocks.PACKED_ICE.defaultBlockState(), false);
        require(ice.kind() == SurfaceMaterialPolicy.Kind.ICE
                        && packedIce.kind() == SurfaceMaterialPolicy.Kind.PACKED_ICE
                        && ice.roughness() < packedIce.roughness(),
                "ordinary and packed ice lost their distinct optical profiles");
        for (var material : new SurfaceMaterialPolicy.Descriptor[]{ice, packedIce}) {
            int surfaceClass = SodiumHdrSemantic.terrainSurfaceClass(material.kind(), false, false);
            var vertices = testQuad(0xff6a92c4, 0x00f000a0);
            SodiumHdrSemantic.tagQuad(vertices, 0, false, surfaceClass);
            int packed = SodiumHdrSemantic.packMaterialBits(0, vertices);
            int expected = material == ice ? 0x8e : 0x96;
            require(packed == expected
                            && SodiumHdrSemantic.glassKindFromPackedMaterial(packed) == SodiumHdrSemantic.GLASS_KIND_NONE,
                    "ice carrier collided with glass or was lost on a dry side face");
        }
    }

    private static void testGiSharedVoxelReflectionPolicy() {
        require(SurfaceMaterialPolicy.voxelReflectionMode(SurfaceMaterialPolicy.WATER)
                        == SurfaceMaterialPolicy.VoxelReflectionMode.INTRINSIC
                        && SurfaceMaterialPolicy.voxelReflectionMode(SurfaceMaterialPolicy.METAL)
                        == SurfaceMaterialPolicy.VoxelReflectionMode.INTRINSIC
                        && SurfaceMaterialPolicy.voxelReflectionMode(SurfaceMaterialPolicy.SMOOTH_DIELECTRIC)
                        == SurfaceMaterialPolicy.VoxelReflectionMode.INTRINSIC,
                "intrinsic glossy receiver families are incomplete");
        require(SurfaceMaterialPolicy.voxelReflectionMode(SurfaceMaterialPolicy.STONE)
                        == SurfaceMaterialPolicy.VoxelReflectionMode.WET_ONLY
                        && SurfaceMaterialPolicy.voxelReflectionMode(SurfaceMaterialPolicy.WOOD)
                        == SurfaceMaterialPolicy.VoxelReflectionMode.WET_ONLY
                        && SurfaceMaterialPolicy.voxelReflectionMode(SurfaceMaterialPolicy.DIELECTRIC)
                        == SurfaceMaterialPolicy.VoxelReflectionMode.WET_ONLY,
                "wet-only receiver families are incomplete");
        require(SurfaceMaterialPolicy.voxelReflectionMode(SurfaceMaterialPolicy.GLASS)
                        == SurfaceMaterialPolicy.VoxelReflectionMode.NONE
                        && SurfaceMaterialPolicy.voxelReflectionMode(SurfaceMaterialPolicy.POROUS)
                        == SurfaceMaterialPolicy.VoxelReflectionMode.NONE,
                "unsupported transparent or high-roughness receiver entered R2");
        for (SurfaceMaterialPolicy.Descriptor descriptor : new SurfaceMaterialPolicy.Descriptor[]{
                SurfaceMaterialPolicy.DIELECTRIC, SurfaceMaterialPolicy.STONE,
                SurfaceMaterialPolicy.WOOD, SurfaceMaterialPolicy.POROUS,
                SurfaceMaterialPolicy.SMOOTH_DIELECTRIC, SurfaceMaterialPolicy.METAL,
                SurfaceMaterialPolicy.GLASS, SurfaceMaterialPolicy.WATER
        }) {
            require(GiSemanticMaterial.from(descriptor).voxelReflectionMode()
                            == SurfaceMaterialPolicy.voxelReflectionMode(descriptor),
                    "G2 material semantics diverged from the L8 reflection receiver policy");
        }
        require(SodiumHdrSemantic.terrainSurfaceClass(
                        SurfaceMaterialPolicy.Kind.METAL, true, false)
                        == SodiumHdrSemantic.SURFACE_CLASS_METAL
                        && SodiumHdrSemantic.terrainSurfaceClass(
                        SurfaceMaterialPolicy.Kind.SMOOTH_DIELECTRIC, true, false)
                        == SodiumHdrSemantic.SURFACE_CLASS_SMOOTH_DIELECTRIC,
                "sheltered glossy top faces lost their intrinsic material semantic");
    }

    private static void testReflectionFaceCarrier() {
        require(VoxelReflectionFace.NEG_X == GiSemanticPacking.FACE_NEG_X
                        && VoxelReflectionFace.POS_X == GiSemanticPacking.FACE_POS_X
                        && VoxelReflectionFace.NEG_Y == GiSemanticPacking.FACE_NEG_Y
                        && VoxelReflectionFace.POS_Y == GiSemanticPacking.FACE_POS_Y
                        && VoxelReflectionFace.NEG_Z == GiSemanticPacking.FACE_NEG_Z
                        && VoxelReflectionFace.POS_Z == GiSemanticPacking.FACE_POS_Z,
                "reflection receiver face order must remain identical to the G2 semantic ABI");
        require(VoxelReflectionFace.forNormal(-0.8F, 0.2F, 0.1F)
                        == GiSemanticPacking.faceForNormal(-0.8F, 0.2F, 0.1F)
                        && VoxelReflectionFace.forNormal(0.1F, 0.2F, 0.8F)
                        == GiSemanticPacking.faceForNormal(0.1F, 0.2F, 0.8F),
                "reflection receiver dominant-face selection must match G2 semantics");
        require(VoxelReflectionFace.forAxisAlignedUnitNormal(-1.0F, 0.0F, 0.0F)
                        == VoxelReflectionFace.NEG_X
                        && VoxelReflectionFace.forAxisAlignedUnitNormal(0.0F, 1.0F, 0.0F)
                        == VoxelReflectionFace.POS_Y
                        && VoxelReflectionFace.forAxisAlignedUnitNormal(0.0F, 0.0F, 1.0F)
                        == VoxelReflectionFace.POS_Z
                        && VoxelReflectionFace.forAxisAlignedUnitNormal(0.8F, 0.0F, 0.0F) == 0
                        && VoxelReflectionFace.forAxisAlignedUnitNormal(0.7071F, 0.7071F, 0.0F) == 0,
                "G5 accepted a diagonal/crossed-plant or non-unit normal as an exact axis face");
        require(SodiumHdrSemantic.reflectionFaceCode(GiSemanticPacking.FACE_NEG_X) == 1
                        && SodiumHdrSemantic.reflectionFaceCode(GiSemanticPacking.FACE_POS_X) == 2
                        && SodiumHdrSemantic.reflectionFaceCode(GiSemanticPacking.FACE_NEG_Y) == 3
                        && SodiumHdrSemantic.reflectionFaceCode(GiSemanticPacking.FACE_POS_Y) == 4
                        && SodiumHdrSemantic.reflectionFaceCode(GiSemanticPacking.FACE_POS_Z) == 6,
                "G2 face order diverged from the compact reflection carrier");

        String runtimeKey = VertexReflectionExperiment.RUNTIME_PROPERTY;
        String previousRuntime = System.getProperty(runtimeKey);
        try {
            GiReceiverCompatibility.setTestOverride(true);
            CompactPositionCarrierSafety.resetForTests();
            VertexReflectionExperiment.setOverride(true);
            System.setProperty(runtimeKey, "true");
            int[] faces = {
                    VoxelReflectionFace.NEG_X, VoxelReflectionFace.POS_X,
                    VoxelReflectionFace.NEG_Y, VoxelReflectionFace.POS_Y,
                    VoxelReflectionFace.NEG_Z, VoxelReflectionFace.POS_Z
            };
            for (int face : faces) {
                int authoredColor = 0x9180a0c0;
                int authoredLight = 0x00e500a1;
                ChunkVertexEncoder.Vertex[] glossyQuad = testQuad(authoredColor, authoredLight);
                SodiumHdrSemantic.tagQuad(
                        glossyQuad,
                        0,
                        false,
                        SodiumHdrSemantic.SURFACE_CLASS_METAL,
                        false,
                        0,
                        face,
                        face
                );
                int packedMaterial = SodiumHdrSemantic.packMaterialBits(0, glossyQuad);
                require((packedMaterial & SodiumHdrShaderPatcher.SODIUM_MATERIAL_BASE_MASK) == 2
                                && ((packedMaterial >> 7) & 1) == 1,
                        "iron quad lost its compact metal material tag");
                int faceCode = SodiumHdrSemantic.reflectionFaceCode(face);
                require(SodiumHdrSemantic.compactPositionCarrierCode(glossyQuad) == faceCode,
                        "L8 face did not enter the compact position sideband");
                for (ChunkVertexEncoder.Vertex vertex : glossyQuad) {
                    require(vertex.color == authoredColor && vertex.light == authoredLight,
                            "position carrier changed authored color or foreign light bytes");
                }
            }

            ChunkVertexEncoder.Vertex[] diagonalReflection = testQuad(
                    0x7f80a0c0, 0x00ff00ff
            );
            SodiumHdrSemantic.tagQuad(
                    diagonalReflection,
                    0,
                    false,
                    SodiumHdrSemantic.SURFACE_CLASS_METAL,
                    false,
                    0,
                    VoxelReflectionFace.POS_X,
                    0
            );
            SodiumHdrSemantic.packMaterialBits(0, diagonalReflection);
            require(SodiumHdrSemantic.compactPositionCarrierCode(diagonalReflection)
                            == SodiumHdrSemantic.reflectionFaceCode(VoxelReflectionFace.POS_X),
                    "dominant-only L8 face lost its non-G5 sideband class");
            for (ChunkVertexEncoder.Vertex vertex : diagonalReflection) {
                require(vertex.color == 0x7f80a0c0 && vertex.light == 0x00ff00ff,
                        "dominant-only position carrier changed authored vertex attributes");
            }

            ChunkVertexEncoder.Vertex[] untagged = testQuad(0xff80a0c0, 0x00f000a0);
            int untaggedMaterial = SodiumHdrSemantic.packMaterialBits(0, untagged);
            long pointer = MemoryUtil.nmemCalloc(
                    1,
                    SodiumHdrSemantic.COMPACT_VERTEX_STRIDE
                            * SodiumHdrSemantic.COMPACT_QUAD_VERTEX_COUNT
            );
            try {
                long end = new CompactChunkVertex().getEncoder().write(
                        pointer, untaggedMaterial, untagged, 0
                );
                MemoryIntrinsics.putInt(
                        pointer,
                        MemoryIntrinsics.getInt(pointer) | 0x4000_0000
                );
                require(!SodiumHdrSemantic.writeCompactPositionCarrier(pointer, end, 0)
                                && !CompactPositionCarrierSafety.isSafe()
                                && VertexReflectionExperiment.isLayoutEnabled()
                                && !VertexReflectionExperiment.isRuntimeEnabled(),
                        "L8-only pre-owned code 1 changed layout or remained contributive");
            } finally {
                MemoryUtil.nmemFree(pointer);
            }
        } finally {
            CompactPositionCarrierSafety.resetForTests();
            GiReceiverCompatibility.setTestOverride(null);
            VertexReflectionExperiment.setOverride(null);
            if (previousRuntime == null) {
                System.clearProperty(runtimeKey);
            } else {
                System.setProperty(runtimeKey, previousRuntime);
            }
        }
    }

    private static ChunkVertexEncoder.Vertex[] testQuad(final int color, final int light) {
        ChunkVertexEncoder.Vertex[] vertices = new ChunkVertexEncoder.Vertex[4];
        for (int index = 0; index < vertices.length; index++) {
            TestVertex vertex = new TestVertex();
            vertex.color = color;
            vertex.light = light;
            vertices[index] = vertex;
        }
        return vertices;
    }

    private static final class TestVertex extends ChunkVertexEncoder.Vertex
            implements HdrEmissionVertex {
        private int hdrSemantic;

        @Override
        public int metallum$getHdrSemantic() {
            return this.hdrSemantic;
        }

        @Override
        public void metallum$setHdrSemantic(final int semantic) {
            this.hdrSemantic = semantic;
        }
    }

    private static void testWaterSurfaceDoesNotBecomeACausticReceiver() {
        ChunkVertexEncoder.Vertex[] vertices = new ChunkVertexEncoder.Vertex[4];
        int[] vanillaLight = {0x00F000A0, 0x00D00080, 0x00900050, 0x00300020};
        for (int index = 0; index < vertices.length; index++) {
            vertices[index] = new ChunkVertexEncoder.Vertex();
            vertices[index].color = 0xFF80A0C0;
            vertices[index].light = vanillaLight[index];
        }

        SodiumHdrSemantic.tagQuad(
                vertices,
                0,
                false,
                SodiumHdrSemantic.SURFACE_CLASS_WATER,
                true,
                5
        );
        for (int index = 0; index < vertices.length; index++) {
            ChunkVertexEncoder.Vertex vertex = vertices[index];
            int alpha = (vertex.color >>> 24) & 0xFF;
            require(alpha == 255,
                    "water surface was encoded as a submerged caustic receiver");
            require(vertex.light == vanillaLight[index],
                    "water surface tagging replaced propagated vanilla skylight");
        }
    }

    private static void testFresnelAndGgx() {
        float normalFresnel = SurfaceMaterialPolicy.schlickFresnel(0.04f, 1.0f);
        float middleFresnel = SurfaceMaterialPolicy.schlickFresnel(0.04f, 0.5f);
        float grazingFresnel = SurfaceMaterialPolicy.schlickFresnel(0.04f, 0.0f);
        require(close(normalFresnel, 0.04f)
                        && middleFresnel > normalFresnel
                        && grazingFresnel > middleFresnel
                        && close(grazingFresnel, 1.0f),
                "Schlick Fresnel is not monotonic from normal to grazing angles");

        float smoothPeak = SurfaceMaterialPolicy.ggxDistribution(1.0f, 0.10f);
        float roughPeak = SurfaceMaterialPolicy.ggxDistribution(1.0f, 0.70f);
        require(Float.isFinite(smoothPeak) && Float.isFinite(roughPeak)
                        && smoothPeak > roughPeak && roughPeak >= 0.0f,
                "GGX peak is non-finite, negative, or ignores roughness");
    }

    private static void testWetnessAndAbsorption() {
        float verticalExposure = SurfaceMaterialPolicy.rainExposure(0.0f);
        float nearVerticalExposure = SurfaceMaterialPolicy.rainExposure(0.55f);
        float roofExposure = SurfaceMaterialPolicy.rainExposure(0.70f);
        float topExposure = SurfaceMaterialPolicy.rainExposure(1.0f);
        require(close(verticalExposure, 0.0f)
                        && close(nearVerticalExposure, 0.0f)
                        && roofExposure > 0.0f && roofExposure < 1.0f
                        && close(topExposure, 1.0f),
                "rain-facing contract allows vertical walls or rejects upward roofs");
        float firstWetFrame = SurfaceMaterialPolicy.smoothRainWetness(0.0f, 1.0f, 0.1f);
        float afterRainStops = SurfaceMaterialPolicy.smoothRainWetness(1.0f, 0.0f, 0.1f);
        float wetAfterThreeSeconds = 0.0f;
        for (int frame = 0; frame < 30; frame++) {
            wetAfterThreeSeconds = SurfaceMaterialPolicy.smoothRainWetness(
                    wetAfterThreeSeconds, 1.0f, 0.1f);
        }
        float driedAfterTwelveSeconds = 1.0f;
        for (int frame = 0; frame < 120; frame++) {
            driedAfterTwelveSeconds = SurfaceMaterialPolicy.smoothRainWetness(
                    driedAfterTwelveSeconds, 0.0f, 0.1f);
        }
        float driedAfterOneMinute = 1.0f;
        for (int frame = 0; frame < 600; frame++) {
            driedAfterOneMinute = SurfaceMaterialPolicy.smoothRainWetness(
                    driedAfterOneMinute, 0.0f, 0.1f);
        }
        require(firstWetFrame > 0.07f && firstWetFrame < 0.09f
                        && wetAfterThreeSeconds > 0.90f
                        && afterRainStops > 0.9f
                        && driedAfterTwelveSeconds < 0.06f
                        && close(driedAfterOneMinute, 0.0f),
                "rain film does not wet smoothly or finish its bounded drying tail");
        require(firstWetFrame < 0.10f
                        && firstWetFrame * 0.62f < 0.05f,
                "the first wet frame can still switch on a full-strength optic response");
        require(close(SurfaceMaterialPolicy.rainWetnessTarget(0.0f), 0.0f)
                        && close(SurfaceMaterialPolicy.rainWetnessTarget(0.25f), 0.85f)
                        && close(SurfaceMaterialPolicy.rainWetnessTarget(0.75f), 0.95f)
                        && close(SurfaceMaterialPolicy.rainWetnessTarget(1.0f), 1.0f),
                "L8 rain target is not a mild monotonic mapping of getRainLevel()");

        float dryStone = SurfaceMaterialPolicy.wetRoughness(
                SurfaceMaterialPolicy.STONE, 0.0f, 0.5f);
        float wetStone = SurfaceMaterialPolicy.wetRoughness(
                SurfaceMaterialPolicy.STONE, 1.0f, 0.5f);
        float wetWood = SurfaceMaterialPolicy.wetRoughness(
                SurfaceMaterialPolicy.WOOD, 1.0f, 0.5f);
        float wetSoil = SurfaceMaterialPolicy.wetRoughness(
                SurfaceMaterialPolicy.DIELECTRIC, 1.0f, 0.5f);
        float wetPorous = SurfaceMaterialPolicy.wetRoughness(
                SurfaceMaterialPolicy.POROUS, 1.0f, 0.5f);
        require(close(dryStone, 0.70f)
                        && close(wetStone, 0.28f)
                        && close(wetWood, 0.42f)
                        && close(wetSoil, 0.50f)
                        && close(wetPorous, 0.72f)
                        && wetStone < wetWood && wetWood < wetSoil && wetSoil < wetPorous,
                "rain roughness profiles no longer distinguish stone, wood, soil, and porous blocks");
        float darkStone = SurfaceMaterialPolicy.wetRoughness(
                SurfaceMaterialPolicy.STONE, 1.0f, 0.0f);
        float brightStone = SurfaceMaterialPolicy.wetRoughness(
                SurfaceMaterialPolicy.STONE, 1.0f, 1.0f);
        require(brightStone < wetStone && wetStone < darkStone
                        && darkStone - brightStone <= 0.10001f,
                "albedo-derived micro-roughness is missing or unbounded");
        require(close(SurfaceMaterialPolicy.wetSpecularScale(
                        SurfaceMaterialPolicy.STONE, 1.0f), 0.78f)
                        && close(SurfaceMaterialPolicy.wetSpecularScale(
                        SurfaceMaterialPolicy.POROUS, 1.0f), 0.10f),
                "wet specular energy no longer suppresses porous glazing");
        require(close(SurfaceMaterialPolicy.wetAlbedoScale(
                        SurfaceMaterialPolicy.STONE, 0.0f), 1.0f)
                        && close(SurfaceMaterialPolicy.wetAlbedoScale(
                        SurfaceMaterialPolicy.WOOD, 1.0f), 0.82f)
                        && close(SurfaceMaterialPolicy.wetAlbedoScale(
                        SurfaceMaterialPolicy.POROUS, 1.0f), 0.92f),
                "material-aware wet albedo darkening changed");
        require(close(SurfaceMaterialPolicy.wetDielectricF0(0.04f, 0.0f), 0.04f)
                        && close(SurfaceMaterialPolicy.wetDielectricF0(0.04f, 1.0f), 0.025f),
                "wet dielectric F0 no longer follows the conservative water-film target");

        float shallow = SurfaceMaterialPolicy.beerLambert(
                SurfaceMaterialPolicy.WATER.absorptionRed(), 0.5f);
        float deep = SurfaceMaterialPolicy.beerLambert(
                SurfaceMaterialPolicy.WATER.absorptionRed(), 5.0f);
        require(shallow <= 1.0f && shallow > deep && deep >= 0.0f,
                "Beer-Lambert absorption is not energy-conserving and depth-monotonic");

        float darkRefraction = waterRefractionScale(0.40f, 0.0f);
        float neutralRefraction = waterRefractionScale(0.40f, 0.40f);
        float brightRefraction = waterRefractionScale(0.40f, 4.0f);
        float vanillaRed = 0.08f;
        float vanillaGreen = 0.24f;
        require(close(darkRefraction, 0.972f)
                        && close(neutralRefraction, 1.0f)
                        && close(brightRefraction, 1.028f)
                        && close(
                        vanillaRed * brightRefraction / (vanillaGreen * brightRefraction),
                        vanillaRed / vanillaGreen),
                "bounded water refraction no longer preserves vanilla biome-tint chromaticity");
    }

    private static float waterRefractionScale(
            final float vanillaLuminance,
            final float refractedLuminance
    ) {
        float relativeGain = Math.clamp(
                refractedLuminance / Math.max(vanillaLuminance, 0.02f),
                0.90f,
                1.10f
        );
        return 1.0f + (relativeGain - 1.0f) * 0.28f;
    }

    private static void testRainExposureSnapshot() {
        int[] heights = new int[SodiumRainExposureSnapshot.AREA];
        boolean[] rainfallColumns = new boolean[SodiumRainExposureSnapshot.AREA];
        heights[(3 << 4) | 2] = 71;
        rainfallColumns[(3 << 4) | 2] = true;
        heights[(4 << 4) | 4] = 63;
        SodiumRainExposureSnapshot snapshot = new SodiumRainExposureSnapshot(
                32, -16, heights, rainfallColumns);
        require(snapshot.canRainReach(34, 71, -13)
                        && !snapshot.canRainReach(34, 70, -13)
                        && !snapshot.canRainReach(33, 256, -13)
                        && !snapshot.canRainReach(31, 100, -13)
                        && !snapshot.canRainReach(34, 100, 0),
                "rain exposure snapshot accepts a dry-biome, sheltered, or foreign column");
    }


    private static void testWeatherIndependentRainCarrier() {
        // A clear-time mesh in a rainy biome retains the exposed semantic even at zero rain.
        // Weather changes only its live shader wetness, not this immutable column classification.
        int[] heights = new int[SodiumRainExposureSnapshot.AREA];
        boolean[] rainBiome = new boolean[SodiumRainExposureSnapshot.AREA];
        heights[0] = 251; rainBiome[0] = true;
        heights[1] = 251; // snow column: no rain
        heights[2] = 251; // desert column: no rain
        SodiumRainExposureSnapshot clearBuilt = new SodiumRainExposureSnapshot(128, 112, heights, rainBiome);
        boolean exposed = clearBuilt.canRainReach(128, 251, 112);
        int carrier = SodiumHdrSemantic.terrainSurfaceClass(SurfaceMaterialPolicy.Kind.STONE, true, exposed);
        require(carrier == SodiumHdrSemantic.SURFACE_CLASS_STONE,
                "clear-built rain-biome top face lost its weather-independent stone carrier");
        float clearFilm = SurfaceMaterialPolicy.rainWetnessTarget(0.0f);
        float rainyFilm = SurfaceMaterialPolicy.rainWetnessTarget(1.0f);
        require(clearFilm == 0.0f && rainyFilm > 0.0f
                        && clearBuilt.canRainReach(128, 251, 112)
                        && carrier == SodiumHdrSemantic.terrainSurfaceClass(
                                SurfaceMaterialPolicy.Kind.STONE, true, exposed),
                "weather transition required replacing the rain eligibility snapshot");
        require(!clearBuilt.canRainReach(129, 251, 112)
                        && !clearBuilt.canRainReach(130, 251, 112)
                        && !clearBuilt.canRainReach(128, 250, 112)
                        && SodiumHdrSemantic.terrainSurfaceClass(
                                SurfaceMaterialPolicy.Kind.STONE, false, false)
                                == SodiumHdrSemantic.SURFACE_CLASS_NONE,
                "snow/desert/sheltered/downward face gained the wet terrain carrier");
        require(SurfaceMaterialPolicy.rainExposure(0.0f) == 0.0f
                        && SurfaceMaterialPolicy.rainExposure(0.55f) == 0.0f,
                "vertical/low-upward normal gained live rain-film exposure");
        // Bind the independent transition oracle to the actual capture route, not a test-only helper.
        // A call to Level.precipitationAt is specifically forbidden: its MC26.2 implementation
        // gates on isRaining before asking the biome (recorded in rain-carrier-review proof).
        try {
            String capture = java.nio.file.Files.readString(java.nio.file.Path.of(
                    "src/main/java/com/metallum/client/compat/sodium/mixin/LevelSliceRainExposureMixin.java"));
            String renderer = java.nio.file.Files.readString(java.nio.file.Path.of(
                    "src/main/java/com/metallum/client/compat/sodium/mixin/BlockRendererHdrMixin.java"));
            require(renderer.contains("boolean rainExposed = upwardFace && this.metallum$blockRainExposed;")
                            && renderer.contains("canRainReach(pos.getX(), pos.getY() + 1, pos.getZ())"),
                    "block carrier lost upward-face or surface-height guard");
            require(capture.contains("level.getBiome(precipitationPosition).value()")
                            && capture.contains(".getPrecipitationAt(precipitationPosition, level.getSeaLevel())")
                            && !capture.contains("level.precipitationAt(")
                            && capture.contains("Heightmap.Types.MOTION_BLOCKING"),
                    "mesh-time rain eligibility depends on current weather or lost shelter height");
        } catch (java.io.IOException error) {
            throw new AssertionError("cannot inspect the production rain eligibility capture", error);
        }
    }

    private static void testComprehensiveBlockClassifications() {
        // Copper block collections via .weathering() and .waxed()
        require(SurfaceMaterialPolicy.forBlock(Blocks.COPPER_BLOCK.weathering().unaffected().defaultBlockState()) == SurfaceMaterialPolicy.METAL,
                "unaffected copper block did not resolve METAL");
        require(SurfaceMaterialPolicy.forBlock(Blocks.COPPER_BLOCK.weathering().exposed().defaultBlockState()) == SurfaceMaterialPolicy.STONE,
                "exposed copper block did not resolve STONE");
        require(SurfaceMaterialPolicy.forBlock(Blocks.COPPER_BLOCK.weathering().weathered().defaultBlockState()) == SurfaceMaterialPolicy.STONE,
                "weathered copper block did not resolve STONE");
        require(SurfaceMaterialPolicy.forBlock(Blocks.COPPER_BLOCK.weathering().oxidized().defaultBlockState()) == SurfaceMaterialPolicy.STONE,
                "oxidized copper block did not resolve STONE");

        require(SurfaceMaterialPolicy.forBlock(Blocks.COPPER_BLOCK.waxed().unaffected().defaultBlockState()) == SurfaceMaterialPolicy.METAL,
                "waxed unaffected copper block did not resolve METAL");
        require(SurfaceMaterialPolicy.forBlock(Blocks.COPPER_BLOCK.waxed().exposed().defaultBlockState()) == SurfaceMaterialPolicy.STONE,
                "waxed exposed copper block did not resolve STONE");
        require(SurfaceMaterialPolicy.forBlock(Blocks.COPPER_BLOCK.waxed().weathered().defaultBlockState()) == SurfaceMaterialPolicy.STONE,
                "waxed weathered copper block did not resolve STONE");
        require(SurfaceMaterialPolicy.forBlock(Blocks.COPPER_BLOCK.waxed().oxidized().defaultBlockState()) == SurfaceMaterialPolicy.STONE,
                "waxed oxidized copper block did not resolve STONE");

        // Cut copper collection
        require(SurfaceMaterialPolicy.forBlock(Blocks.CUT_COPPER.weathering().unaffected().defaultBlockState()) == SurfaceMaterialPolicy.METAL,
                "unaffected cut copper did not resolve METAL");
        require(SurfaceMaterialPolicy.forBlock(Blocks.CUT_COPPER.weathering().exposed().defaultBlockState()) == SurfaceMaterialPolicy.STONE,
                "exposed cut copper did not resolve STONE");
        require(SurfaceMaterialPolicy.forBlock(Blocks.CUT_COPPER.weathering().weathered().defaultBlockState()) == SurfaceMaterialPolicy.STONE,
                "weathered cut copper did not resolve STONE");
        require(SurfaceMaterialPolicy.forBlock(Blocks.CUT_COPPER.weathering().oxidized().defaultBlockState()) == SurfaceMaterialPolicy.STONE,
                "oxidized cut copper did not resolve STONE");

        // Foliage, Moss, Snow
        require(SurfaceMaterialPolicy.forBlock(Blocks.SPRUCE_LEAVES.defaultBlockState()) == SurfaceMaterialPolicy.POROUS,
                "spruce leaves did not resolve POROUS");
        require(SurfaceMaterialPolicy.forBlock(Blocks.BIRCH_LEAVES.defaultBlockState()) == SurfaceMaterialPolicy.POROUS,
                "birch leaves did not resolve POROUS");
        require(SurfaceMaterialPolicy.forBlock(Blocks.JUNGLE_LEAVES.defaultBlockState()) == SurfaceMaterialPolicy.POROUS,
                "jungle leaves did not resolve POROUS");
        require(SurfaceMaterialPolicy.forBlock(Blocks.ACACIA_LEAVES.defaultBlockState()) == SurfaceMaterialPolicy.POROUS,
                "acacia leaves did not resolve POROUS");
        require(SurfaceMaterialPolicy.forBlock(Blocks.DARK_OAK_LEAVES.defaultBlockState()) == SurfaceMaterialPolicy.POROUS,
                "dark oak leaves did not resolve POROUS");
        require(SurfaceMaterialPolicy.forBlock(Blocks.AZALEA_LEAVES.defaultBlockState()) == SurfaceMaterialPolicy.POROUS,
                "azalea leaves did not resolve POROUS");
        require(SurfaceMaterialPolicy.forBlock(Blocks.FLOWERING_AZALEA_LEAVES.defaultBlockState()) == SurfaceMaterialPolicy.POROUS,
                "flowering azalea leaves did not resolve POROUS");
        require(SurfaceMaterialPolicy.forBlock(Blocks.MOSS_CARPET.defaultBlockState()) == SurfaceMaterialPolicy.POROUS,
                "moss carpet did not resolve POROUS");
        require(SurfaceMaterialPolicy.forBlock(Blocks.SNOW.defaultBlockState()) == SurfaceMaterialPolicy.POROUS,
                "snow layer did not resolve POROUS");
        require(SurfaceMaterialPolicy.forBlock(Blocks.POWDER_SNOW.defaultBlockState()) == SurfaceMaterialPolicy.POROUS,
                "powder snow did not resolve POROUS");

        // Assertions for Copper Grates, Bulbs, Doors
        require(SurfaceMaterialPolicy.forBlock(Blocks.COPPER_GRATE.weathering().unaffected().defaultBlockState()) == SurfaceMaterialPolicy.METAL,
                "unaffected copper grate did not resolve METAL");
        require(SurfaceMaterialPolicy.forBlock(Blocks.COPPER_GRATE.weathering().exposed().defaultBlockState()) == SurfaceMaterialPolicy.STONE,
                "exposed copper grate did not resolve STONE");
        require(SurfaceMaterialPolicy.forBlock(Blocks.COPPER_BULB.weathering().unaffected().defaultBlockState()) == SurfaceMaterialPolicy.METAL,
                "unaffected copper bulb did not resolve METAL");
        require(SurfaceMaterialPolicy.forBlock(Blocks.COPPER_BULB.weathering().exposed().defaultBlockState()) == SurfaceMaterialPolicy.STONE,
                "exposed copper bulb did not resolve STONE");
        require(SurfaceMaterialPolicy.forBlock(Blocks.COPPER_DOOR.weathering().unaffected().defaultBlockState()) == SurfaceMaterialPolicy.METAL,
                "unaffected copper door did not resolve METAL");
        require(SurfaceMaterialPolicy.forBlock(Blocks.COPPER_DOOR.weathering().exposed().defaultBlockState()) == SurfaceMaterialPolicy.STONE,
                "exposed copper door did not resolve STONE");
    }

    private static void testWetSurfaceRoughnessBounds() {
        // Validate material descriptors wet vs dry properties
        require(SurfaceMaterialPolicy.STONE.wetRoughnessTarget() == 0.28f, "stone wet roughness target mismatch");
        require(SurfaceMaterialPolicy.POROUS.wetRoughnessTarget() == 0.72f, "porous wet roughness target mismatch");
        require(SurfaceMaterialPolicy.WOOD.wetRoughnessTarget() == 0.42f, "wood wet roughness target mismatch");
        require(SurfaceMaterialPolicy.METAL.wetRoughnessTarget() == 0.14f, "metal wet roughness target mismatch");

        // Verify wetness bounds
        float dry = SurfaceMaterialPolicy.wetRoughness(SurfaceMaterialPolicy.STONE, 0.0f, 0.5f);
        float wet = SurfaceMaterialPolicy.wetRoughness(SurfaceMaterialPolicy.STONE, 1.0f, 0.5f);
        require(dry == 0.70f && wet == 0.28f, "wet roughness calculation error");
    }

    private static boolean close(final float actual, final float expected) {
        return Math.abs(actual - expected) <= 0.00001f;
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
