package com.metallum.client.compat.vanilla;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.metallum.client.gi.capture.GiSemanticCaptureScope;
import com.metallum.client.gi.capture.GiSemanticPaletteFactory;
import com.metallum.client.gi.capture.GiSemanticQuadSample;
import com.metallum.client.gi.capture.GiSemanticSpriteColorAtlas;
import com.metallum.client.gi.semantic.GiSemanticMaterial;
import com.metallum.client.gi.semantic.GiSemanticMedium;
import com.metallum.client.gi.semantic.GiSemanticPacking;
import com.metallum.client.gi.semantic.GiSemanticProvenance;
import com.metallum.client.lighting.SurfaceMaterialPolicy;
import com.metallum.client.hdr.EmissiveTextureRegistry;
import com.metallum.client.lighting.AdvancedLightingRuntime;
import com.metallum.client.material.labpbr.LabPbrAtlasRegistry;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadView;
import net.fabricmc.fabric.api.client.renderer.v1.sprite.FabricTextureAtlas;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.util.ARGB;
import org.joml.Vector3f;
import com.metallum.client.lighting.reflection.VoxelReflectionFace;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

/** Metadata in the high bytes of UV2. The original two light coordinates remain in the low bytes. */
public final class VanillaTerrainVertexMetadata implements BlockQuadOutput {
    private static final int LIGHT_MASK = 0x00ff00ff;
    private static final ThreadLocal<VanillaTerrainVertexMetadata> WORKER =
            ThreadLocal.withInitial(VanillaTerrainVertexMetadata::new);

    private BlockQuadOutput output;
    private BlockState state;
    private BlockPos position;
    private BlockAndTintGetter region;
    private final QuadInstance overlayInstance = new QuadInstance();
    private int tag;
    private int campfireLogBaseEmission;
    private boolean campfireFlame;
    private final Vector3f edge1 = new Vector3f();
    private final Vector3f edge2 = new Vector3f();
    private final Vector3f edge3 = new Vector3f();
    private final Vector3f normal1 = new Vector3f();
    private final Vector3f normal2 = new Vector3f();
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

    private VanillaTerrainVertexMetadata() {}

    public static VanillaTerrainVertexMetadata worker() {
        return WORKER.get();
    }

    public int pack(final int light) {
        return tag == 0 ? light : (light & LIGHT_MASK) | tag;
    }

    public int packVertex(int light, float sectionY) {
        int carrier = tag >>> 28;
        boolean plant = carrier == SurfaceMaterialPolicy.FLOWER || carrier == SurfaceMaterialPolicy.GRASS
                || carrier == SurfaceMaterialPolicy.UPPER_PLANT;
        return pack(light) | (plant && position != null && sectionY > (position.getY() & 15) + 0.5f ? 1 << 24 : 0);
    }

    public void beginBlock(BlockQuadOutput output, BlockState state, BlockAndTintGetter region, BlockPos position) {
        this.output = output;
        this.state = state;
        this.region = region;
        this.position = position;
    }

    public void endBlock() {
        output = null;
        state = null;
        region = null;
        position = null;
    }

    public boolean collectingBlock() {
        return output != null;
    }

    public void bufferFabricQuad(QuadView quad, int overlayCoords, VertexConsumer consumer, Operation<Void> original) {
        int previous = tag;
        var atlas = Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
        var base = atlas instanceof FabricTextureAtlas fabricAtlas ? fabricAtlas.spriteFinder().find(quad) : null;
        int light = state.getLightEmission();
        boolean authored = hasAuthoredEmission(base);
        var overlay = authored ? null : EmissiveTextureRegistry.overlayFor(base, light);
        boolean exact = quad.emissive();
        int emission = resolveBlockEmission(base, light, exact);
        var direction = quad.lightFace();
        int axis = direction.getAxis().ordinal();
        float plane = quad.posByIndex(0, axis);
        boolean axisAligned = onPlane(quad.posByIndex(1, axis), plane) && onPlane(quad.posByIndex(2, axis), plane)
                && onPlane(quad.posByIndex(3, axis), plane);
        try {
            int face = annotateBlockQuad(direction, axisAligned, quad.chunkLayer(), emission, exact, authored, base, overlay);
            original.call(overlayCoords, consumer);
            boolean captureGi = GiSemanticCaptureScope.isActive();
            if (captureGi || overlay != null) {
                var baked = quad.toBakedQuad(base);
                for (int vertex = 0; vertex < 4; vertex++) overlayInstance.setColor(vertex, quad.color(vertex));
                if (captureGi) captureGi(baked, overlayInstance, emission);
                if (overlay != null) emitOverlay(0, 0, 0, baked, overlay, overlayCoords, light, face);
            }
        } finally {
            restore(previous);
        }
    }

    @Override
    public void put(float x, float y, float z, BakedQuad quad, QuadInstance instance) {
        int previous = tag;
        var info = quad.materialInfo();
        var base = info.sprite();
        int light = state.getLightEmission();
        boolean authored = hasAuthoredEmission(base);
        var overlay = authored ? null : EmissiveTextureRegistry.overlayFor(base, light);
        boolean exact = info.lightEmission() >= 15;
        int emission = resolveBlockEmission(base, Math.max(info.lightEmission(), light), exact);
        var direction = quad.direction();
        int axis = direction.getAxis().ordinal();
        float plane = quad.position0().get(axis);
        boolean axisAligned = onPlane(quad.position1().get(axis), plane) && onPlane(quad.position2().get(axis), plane)
                && onPlane(quad.position3().get(axis), plane);
        try {
            int face = annotateBlockQuad(direction, axisAligned, info.layer(), emission, exact, authored, base, overlay);
            if (GiSemanticCaptureScope.isActive()) captureGi(quad, instance, emission);
            output.put(x, y, z, quad, instance);
            if (overlay != null) emitOverlay(x, y, z, quad, overlay, instance.overlayCoords(), light, face);
        } finally {
            restore(previous);
        }
    }

    private int resolveBlockEmission(TextureAtlasSprite base, int light, boolean exact) {
        campfireFlame = EmissiveTextureRegistry.isCampfireFlame(base);
        boolean campfireBase = !hasAuthoredEmission(base) && !exact
                && EmissiveTextureRegistry.isCampfireLogSprite(base);
        campfireLogBaseEmission = campfireBase ? EmissiveTextureRegistry.campfireLogBaseEmission(light) : 0;
        return campfireBase ? campfireLogBaseEmission : blockEmission(light, exact);
    }

    private static boolean hasAuthoredEmission(TextureAtlasSprite sprite) {
        return sprite != null && AdvancedLightingRuntime.isActive()
                && LabPbrAtlasRegistry.hasAuthoredEmission(sprite.contents().name());
    }

    private int blockEmission(int light, boolean exact) {
        if (exact) return 15;
        if (state.is(Blocks.SMALL_AMETHYST_BUD) || state.is(Blocks.MEDIUM_AMETHYST_BUD)
                || state.is(Blocks.LARGE_AMETHYST_BUD) || state.is(Blocks.AMETHYST_CLUSTER)) {
            return Math.min(light, 2);
        }
        return light;
    }

    private void emitOverlay(float x, float y, float z, BakedQuad quad, TextureAtlasSprite overlay,
                             int overlayCoords, int light, int face) {
        int overlayEmission = light > 0 ? EmissiveTextureRegistry.partialOverlayEmissionStrength(light) : 15;
        setMetadata(overlayMaterial(overlay, overlayEmission), face);
        overlayInstance.setOverlayCoords(overlayCoords);
        overlayInstance.setLightCoords(LightCoordsUtil.FULL_BRIGHT);
        int tint = -1;
        if (quad.materialInfo().isTinted()) {
            var colors = Minecraft.getInstance().getBlockColors();
            var source = colors.getTintSource(state, quad.materialInfo().tintIndex());
            if (source != null) tint = source.colorInWorld(state, region, position);
        }
        overlayInstance.setColor(tint);
        output.put(x, y, z, emissionQuad(quad, overlay), overlayInstance);
    }

    private void captureGi(BakedQuad quad, QuadInstance instance, int emission) {
        try {
            observeGiQuad(quad, instance, emission);
        } catch (RuntimeException invalidSample) {
            GiSemanticCaptureScope.failClosed();
        }
    }

    private static boolean onPlane(float coordinate, float plane) {
        return Math.abs(coordinate - plane) < 0.00001f;
    }

    private static BakedQuad emissionQuad(BakedQuad quad, TextureAtlasSprite overlay) {
        var info = quad.materialInfo();
        var base = info.sprite();
        var layer = info.layer() == ChunkSectionLayer.SOLID ? ChunkSectionLayer.CUTOUT : info.layer();
        var material = new BakedQuad.MaterialInfo(overlay, layer, info.itemRenderType(), info.tintIndex(), false, 15);
        return new BakedQuad(quad.position0(), quad.position1(), quad.position2(), quad.position3(),
                overlayUv(quad.packedUV0(), base, overlay), overlayUv(quad.packedUV1(), base, overlay),
                overlayUv(quad.packedUV2(), base, overlay), overlayUv(quad.packedUV3(), base, overlay),
                quad.direction(), material);
    }

    private static long overlayUv(long uv, TextureAtlasSprite base, TextureAtlasSprite overlay) {
        return UVPair.pack(
                EmissiveTextureRegistry.remapCoordinate(UVPair.unpackU(uv), base.getU0(), base.getU1(), overlay.getU0(), overlay.getU1()),
                EmissiveTextureRegistry.remapCoordinate(UVPair.unpackV(uv), base.getV0(), base.getV1(), overlay.getV0(), overlay.getV1()));
    }

    private int overlayMaterial(TextureAtlasSprite overlay, int emission) {
        return EmissiveTextureRegistry.isGlowBerryOverlay(overlay, state)
                ? SurfaceMaterialPolicy.GLOW_BERRY_CARRIER : 0x80 | (emission << 3);
    }

    private int annotateBlockQuad(Direction direction, boolean axisAligned, ChunkSectionLayer layer,
                                  int emission, boolean exact, boolean authored, TextureAtlasSprite base,
                                  TextureAtlasSprite overlay) {
        if (authored || overlay != null) emission = 0;
        boolean flame = !authored && overlay == null && layer == ChunkSectionLayer.CUTOUT
                && (SurfaceMaterialPolicy.isTerrainFlame(state) || campfireFlame);
        if (flame) {
            emission = SurfaceMaterialPolicy.flameEmission(state.getLightEmission());
            exact = false;
        }
        if (campfireLogBaseEmission > 0 && emission == 0) {
            emission = campfireLogBaseEmission;
            exact = false;
        }
        var kind = SurfaceMaterialPolicy.forTerrain(state, layer == ChunkSectionLayer.TRANSLUCENT).kind();
        int material = emission > 0 ? (emission << 3) | (exact ? 0x80 : 0) : material(kind);
        if (flame && emission > 0) material = SurfaceMaterialPolicy.flameCarrier(emission);
        if (layer == ChunkSectionLayer.CUTOUT && emission == 0
                && EmissiveTextureRegistry.isCaveVineSurface(base, overlay, state, authored)) {
            material = SurfaceMaterialPolicy.CAVE_VINE_CARRIER;
        }
        int depth = kind != SurfaceMaterialPolicy.Kind.WATER && emission == 0 ? submergedDepth(direction) : 0;
        // The reserved low nibble marks depth and leaves room for its two upper bits.
        if (depth != 0) material = 0x8f | ((depth >>> 4) << 4) | ((depth & 15) << 8);

        var normal = direction.getUnitVec3f();
        int face = axisAligned ? VoxelReflectionFace.forAxisAlignedUnitNormal(normal.x(), normal.y(), normal.z()) : 0;
        int carrier = face == 0
                ? (emission == 0 && layer != ChunkSectionLayer.TRANSLUCENT
                        ? SurfaceMaterialPolicy.plantCarrier(state) : 0)
                : 8 | face;
        setMetadata(material, carrier);
        return carrier;
    }

    private void observeGiQuad(final BakedQuad quad, final QuadInstance instance, final int emission) {
        int localIndex = GiSemanticCaptureScope.localIndex(position);
        if (localIndex < 0) return;

        edge1.set(quad.position1()).sub(quad.position0());
        edge2.set(quad.position2()).sub(quad.position0());
        edge3.set(quad.position3()).sub(quad.position0());
        edge1.cross(edge2, normal1);
        edge2.cross(edge3, normal2);
        float area = Math.clamp(0.5f * (normal1.length() + normal2.length()), 1.0f / 65535.0f, 1.0f);
        normal1.add(normal2);
        if (!(normal1.lengthSquared() > 1.0e-14f)) return;
        normal1.normalize();

        var info = quad.materialInfo();
        boolean translucent = info.layer() == ChunkSectionLayer.TRANSLUCENT;
        var descriptor = SurfaceMaterialPolicy.forTerrain(state, translucent);
        var medium = state.getFluidState().is(FluidTags.WATER) ? GiSemanticMedium.WATER
                : translucent ? GiSemanticMedium.TRANSLUCENT
                : info.layer() == ChunkSectionLayer.CUTOUT ? GiSemanticMedium.CUTOUT : GiSemanticMedium.OPAQUE;
        var sprite = info.sprite();
        var albedo = GiSemanticSpriteColorAtlas.color(sprite == null ? null : sprite.contents().name());
        int provenance = GiSemanticProvenance.RESOURCE_DERIVED | GiSemanticProvenance.MATERIAL_DERIVED;
        if (albedo == null) {
            albedo = GiSemanticPaletteFactory.fallbackAlbedo(state);
            provenance |= GiSemanticProvenance.MODDED_FALLBACK;
        }
        float r = 0.0f, g = 0.0f, b = 0.0f;
        for (int vertex = 0; vertex < 4; vertex++) {
            int tint = instance.getColor(vertex);
            r += GiSemanticPacking.srgbToLinear(ARGB.red(tint));
            g += GiSemanticPacking.srgbToLinear(ARGB.green(tint));
            b += GiSemanticPacking.srgbToLinear(ARGB.blue(tint));
        }
        var sample = new GiSemanticQuadSample(localIndex,
                GiSemanticPaletteFactory.canonicalKey(state, descriptor, medium),
                GiSemanticMaterial.from(descriptor), medium, normal1.x, normal1.y, normal1.z, area,
                r * albedo.red() * 0.25f, g * albedo.green() * 0.25f, b * albedo.blue() * 0.25f,
                info.isTinted() ? provenance | GiSemanticProvenance.BIOME_TINTED : provenance);
        for (var observation : sample.observations(sample.red(), sample.green(), sample.blue(), emission)) {
            observation.submit();
        }
    }

    public int setFluid(final FluidState fluid) {
        int previous = tag;
        int emission = fluid.createLegacyBlock().getLightEmission();
        int material = fluid.is(FluidTags.WATER) ? 0x83 : emission == 0 ? 0 : 0x80 | (emission << 3);
        setMetadata(material, 0);
        return previous;
    }

    public void restore(final int previous) {
        tag = previous;
        campfireLogBaseEmission = 0;
    }

    private void setMetadata(final int material, final int face) {
        tag = ((material & 255) << 8) | ((material >>> 8 & 15) << 24) | ((face & 15) << 28);
    }

    private int material(final SurfaceMaterialPolicy.Kind kind) {
        return switch (kind) {
            case METAL -> 0x82;
            case SMOOTH_DIELECTRIC -> 0x84;
            case WATER -> 0x83;
            case ICE -> SurfaceMaterialPolicy.ICE_MATERIAL_CARRIER;
            case PACKED_ICE -> SurfaceMaterialPolicy.PACKED_ICE_MATERIAL_CARRIER;
            case GLASS -> {
                String path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
                yield path.endsWith("tinted_glass") ? 0xe6 : path.contains("stained_glass") ? 0xc6 : 0x86;
            }
            case STONE -> 0x81;
            case WOOD -> 0x85;
            case POROUS -> 0x87;
            case DIELECTRIC -> 0x80;
        };
    }

    private int submergedDepth(Direction face) {
        if (region == null || position == null) return 0;
        if (!region.getFluidState(cursor.set(position).move(0, 1, 0)).is(FluidTags.WATER)
                && !region.getFluidState(cursor.set(position)).is(FluidTags.WATER)
                && !region.getFluidState(cursor.move(face)).is(FluidTags.WATER)) {
            return 0;
        }
        int depth = cursor.getY() - position.getY() + 1;
        // RenderSectionRegion snapshots the section and one neighboring section in each direction.
        int top = SectionPos.sectionToBlockCoord(SectionPos.blockToSectionCoord(position.getY()) + 2) - 1;
        while (depth < 63 && cursor.getY() < top) {
            cursor.move(0, 1, 0);
            if (!region.getFluidState(cursor).is(FluidTags.WATER)) break;
            depth++;
        }
        return Math.max(1, depth);
    }
}
