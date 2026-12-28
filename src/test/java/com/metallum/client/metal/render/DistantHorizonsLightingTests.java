package com.metallum.client.metal.render;

import com.metallum.client.lighting.EnvironmentDescriptor;
import com.metallum.client.lighting.cloud.CloudShadowFrameState;
import com.metallum.client.lighting.cloud.CloudShadowSource;
import com.metallum.client.renderer.style.AtmosphereStylePolicy;
import com.metallum.client.renderer.style.LinearColor;
import com.metallum.client.renderer.style.WaterStyleProfile;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.renderer.fog.FogData;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static com.metallum.client.metal.render.MetalDevice.HdrSceneColorState.*;

final class DistantHorizonsLightingTests {
    private enum FadeMode { NONE, SINGLE_PASS, DOUBLE_PASS }

    private static final String DH = "distanthorizons";
    private static final String INPUT = """
            vertex Mesh test(Vertex in [[stage_in]]) {
                int3 relOffset = _155.uModelOffset - _81.uCorseCameraPos;
                float vertexYPos = vPosition.y + _81.uWorldYOffset;
                uint meta = in.vPositionAndMeta.w;
                out.vNormalIndex = in.materialNormalTile.y;
                float skyLight = 1.0f;
                float blockLight = 0.0f;
                if (!uIsWhiteWorld) {
                    out.vertexColor = float4(uLightMap.sample(s, uv).xyz, 1.0);
                    out.vertexColor *= in.vColor;
                }
                out.gl_Position = _81.uCombinedMatrix * float4(out.vertexWorldPos, 1.0);
            }
            """;

    static void run() {
        cloudOcclusion();
        cloudShadows();
        heightWindow();
        waterOptics();
        waterJitter();
        waterReceiver();
        mistPacket();
        nightWater();
        endLighting();
        for (String path : new String[]{"opaque_terrain", "transparent_terrain"}) {
            String quad = INPUT.replace("Vertex in [[stage_in]]", "uint gl_VertexIndex [[vertex_id]]")
                    .replace("uint meta = in.vPositionAndMeta.w;", """
                            DhVertex vertex0 = dh_decodeVertex(param);
                            float3 vPosition = vertex0.position;
                            uint meta = vertex0.meta;
                            vertex0.material = lastWords.z >> 24u;
                            """)
                    .replace("in.materialNormalTile.y", "vertex0.normalIndex")
                    .replace("in.vColor", "vertex0.color");
            String decoded = DistantHorizonsLighting.adapt(DH, path, 1, quad);
            String modelUv = "uint vUsesModelUv [[user(locn8)]];";
            String vertex = modelUv + "out.vTextureTileId = vertex0.textureTileId;" + decoded;
            String fragment = modelUv + "out.fragColor = in.vertexColor; out.fragColor.w = tile.w;";
            require(DistantHorizonsLighting.supportsWaterOpacity(path, vertex, fragment)
                    == path.equals("transparent_terrain"));
            require(!DistantHorizonsLighting.supportsWaterOpacity(path, vertex, fragment + "[[user(locn9)]]"));
            require(!DistantHorizonsLighting.supportsWaterOpacity(path, vertex, fragment.replace("tile.w", "unknown")));
            require(!DistantHorizonsLighting.supportsWaterOpacity(path, decoded, fragment));
            String tagged = DistantHorizonsLighting.waterVertex(vertex);
            require(tagged.contains("out.maclumaWater = 0u;") && tagged.contains("out.maclumaWater = 1u;")
                    && tagged.indexOf("vertex0.material == 12u") < tagged.indexOf("out.maclumaWater = 1u;"));
            require(!DistantHorizonsLighting.supportsWaterOpacity(path, tagged, fragment));
            require(DistantHorizonsLighting.waterFragment(fragment).contains("if (in.maclumaWater == 0u) out.fragColor.w = tile.w;"));
            require(DistantHorizonsLighting.isPatched(decoded) && !decoded.contains("in.v") && !decoded.contains("in.materialNormalTile")
                    && decoded.contains("vertex0.material == 12u") && decoded.contains("float(meta & 15u)")
                    && decoded.contains("float4 tintColor = vertex0.color;"));
            require(DistantHorizonsLighting.adapt(DH, path, 1, decoded).equals(decoded));
            for (String field : new String[]{"vertex0.material", "vertex0.normalIndex", "vertex0.meta",
                    "vertex0.position", "vertex0.color", "dh_decodeVertex", "vertex_id"}) {
                String unknown = quad.replace(field, "unknown");
                require(DistantHorizonsLighting.adapt(DH, path, 1, unknown).equals(unknown));
            }
            String patched = DistantHorizonsLighting.adapt(DH, path, 1, INPUT);
            require(DistantHorizonsLighting.isPatched(patched));
            require(patched.contains("if (lodFace.w >= 0.0f)"));
            require(patched.contains("uLightMap.sample(s, float2(blockUv, 0.5f / 16.0f))"));
            require(!patched.contains("LIGHTMAP_SAMPLER"));
            require(patched.indexOf("mix(out.vertexColor") < patched.indexOf("out.vertexColor *="));
            require(patched.contains("float sky = float(in.vPositionAndMeta.w & 15u)"));
            require(patched.contains("float block = float((in.vPositionAndMeta.w >> 4u) & 15u)"));
            require(patched.contains("in.materialNormalTile.x == 12u"));
            require(patched.contains("faceIndex == 1u && maclumaLodFaces[30].x > 0.0f")
                    && patched.contains("out.vertexColor *= tintColor;"));
            require(patched.contains("lodSun.sample_compare") && patched.contains("_81.uCombinedMatrix[0].w"));
            require(patched.contains("lodClouds [[texture(14)]]") && patched.contains("lodClouds.sample(periodic,")
                    && patched.contains("vertexYPos < clouds.y") && patched.contains("float4 clouds = maclumaLodFaces[25]"));
            require(patched.contains("lodHeights [[buffer(29)]]") && patched.contains("maclumaLodFaces[19]"));
            require(patched.contains("uint casterHeight = (h & 32768u) == 0u ? (h & 16383u) : 0u;"));
            require(patched.contains("relOffset.xz + _81.uCorseCameraPos.xz - origin"));
            require(patched.contains("maclumaLodFaces[17].w") && !patched.contains("SHARED"));
            require(patched.contains("maclumaLodFaces[18]") && patched.contains("sign(horizon.w)"));
            require(patched.contains("shadowWeight = max(") && patched.contains("in.materialNormalTile.x == 1u"));
            require(patched.contains("saturate(in.vColor.a)") && patched.contains("1.0f - localLight"));
            require(DistantHorizonsLighting.adapt(DH, path, 1, patched).equals(patched));
            require(DistantHorizonsLighting.adapt("other", path, 1, INPUT).equals(INPUT));
            require(DistantHorizonsLighting.adapt(DH, path, 30, INPUT).equals(INPUT));
            for (String changed : new String[]{INPUT.replace("skyLight", "changed"), INPUT + INPUT,
                    INPUT + "[[buffer(29)]]", INPUT.replace("uCorseCameraPos", "other"),
                    INPUT + "[[texture(15)]]", INPUT + "[[texture(14)]]", INPUT.replace("uCombinedMatrix", "changed"),
                    INPUT + "[[buffer(30)]]", INPUT.replace("materialNormalTile", "other")}) {
                require(DistantHorizonsLighting.adapt(DH, path, 1, changed).equals(changed));
            }
        }
        require(DistantHorizonsLighting.adapt(DH, "copy", 1, INPUT).equals(INPUT));

        var none = MetalDevice.LodColorTarget.NONE;
        require(MetalDevice.lodColorTarget(null, true, true, 1, 1) == none);
        require(MetalDevice.lodColorTarget("dh_taa_depth_texture", true, true, 1, 1) == none);
        java.util.Map.of(
                "DhColorTexture", MetalDevice.LodColorTarget.SCENE,
                "DhVanillaFadeColorTexture", MetalDevice.LodColorTarget.FADE,
                "dh_taa_color_a", MetalDevice.LodColorTarget.TAA_HISTORY,
                "dh_taa_color_b", MetalDevice.LodColorTarget.TAA_HISTORY
        ).forEach((label, expected) -> {
            require(MetalDevice.lodColorTarget(label, true, true, 1, 1) == expected);
            require(MetalDevice.lodColorTarget(label, false, true, 1, 1) == none);
            require(MetalDevice.lodColorTarget(label, true, false, 1, 1) == none);
            require(MetalDevice.lodColorTarget(label, true, true, 2, 1) == none);
            require(MetalDevice.lodColorTarget(label, true, true, 1, 2) == none);
            require(MetalDevice.lodColorTarget(label + "Copy", true, true, 1, 1) == none);
        });

        var light = EnvironmentDescriptor.celestial(EnvironmentDescriptor.Medium.AIR,
                0, 1, 1, 1, 1, 0.04f, 0.04f, 0.04f, 0, 0, 1);
        int offset = DistantHorizonsResources.STRIDE;
        var buffer = ByteBuffer.allocate(3 * offset).order(ByteOrder.nativeOrder());
        buffer.putFloat(offset + DistantHorizonsResources.CONTROL, 160);
        DistantHorizonsResources.writeLighting(buffer, offset, light, null);
        require(buffer.getFloat(offset + DistantHorizonsResources.CONTROL) == 0);
        require(buffer.getFloat(offset + 16) > buffer.getFloat(offset));
        require(buffer.getFloat(offset + 16) > buffer.getFloat(offset + 112));
        require(buffer.getFloat(offset + 16 + 12) == 1);
        require(buffer.getFloat(offset + 112 + 12) > 0.99f);
        require(DistantHorizonsFade.doublePass(FadeMode.DOUBLE_PASS));
        require(!DistantHorizonsFade.doublePass(FadeMode.SINGLE_PASS));
        require(!DistantHorizonsFade.doublePass(FadeMode.NONE));
        require(!DistantHorizonsFade.doublePass(null));
        require(!DistantHorizonsFade.smoothOverlap());
        DistantHorizonsResources.writeSky(buffer, offset, light, CloudShadowFrameState.DISABLED, 0, true, 1.0f);
        int horizon = offset + DistantHorizonsResources.HORIZON;
        require(buffer.getFloat(horizon + 12) == 0);
        // A warm horizon still contributes with reflections off. The moon
        // taking over must not flip the sunset to the opposite bank.
        var dusk = CloudShadowFrameState.extract(null, 192, 0, 0xff5771bb, 0xc0ff8731, 8, 0, 0, light, null);
        for (float angle : new float[]{1.45f, 1.70f, -1.45f, -1.70f}) {
            var low = celestial(angle, 0);
            DistantHorizonsResources.writeSky(buffer, offset, low, dusk, 0, true, 1.0f);
            float gain = 1.0f - 0.72f * dusk.waterNightWeight(low);
            require(buffer.getFloat(horizon + 4) == dusk.horizonGreen() * gain);
            require(buffer.getFloat(offset + DistantHorizonsResources.SKY) == WaterSkyRadiance.resolve(dusk, low).red() * gain);
            require(buffer.getFloat(horizon) > buffer.getFloat(horizon + 4));
            require(buffer.getFloat(horizon + 4) > buffer.getFloat(horizon + 8));
            require(Math.abs(buffer.getFloat(horizon + 12) * Math.signum(angle) + dusk.waterHorizonWeight()) < 1.0e-6f);
            require(buffer.getFloat(offset + DistantHorizonsResources.SKY + 12) == 0);
        }
        DistantHorizonsResources.writeSky(buffer, offset, celestial(1.45f, 1), dusk, 0.65f, true, 0.93f);
        require(buffer.getFloat(horizon + 12) == 0);
        require(buffer.getFloat(offset + DistantHorizonsResources.SKY + 12) == 0.65f * 0.93f);
        DistantHorizonsResources.writeSky(buffer, offset, celestial(1.45f, 0), dusk, 0, false, 1.0f);
        require(buffer.getFloat(horizon + 12) == 0);
        require(buffer.getFloat(offset + DistantHorizonsResources.SKY + 12) == 0);
        for (int i = offset + DistantHorizonsResources.SKY; i < horizon + 16; i += 4) {
            require(buffer.getFloat(i) == 0);
        }
        require(buffer.getFloat(offset - 4) == 0 && buffer.getFloat(offset * 2) == 0);

        // Reload temporarily drops HDR routing, even though Temporal still seeded the GUI.
        for (var state : new MetalDevice.HdrSceneColorState[]{DIRECT_SAFE, PENDING_REDIRECT, NONE}) {
            require(MetalDevice.acceptsUiSeed(false, true, 5, 5, state));
            require(!MetalDevice.acceptsUiSeed(false, true, 4, 5, state));
            require(!MetalDevice.acceptsUiSeed(false, false, 5, 5, state));
        }
        require(!MetalDevice.acceptsUiSeed(true, true, 5, 5, SNAPSHOT));
        require(MetalDevice.acceptsUiSeed(true, false, 4, 5, PENDING_REDIRECT));
        require(!MetalDevice.acceptsUiSeed(true, false, 4, 5, NONE));
    }

    private static void cloudShadows() {
        int stride = DistantHorizonsResources.STRIDE;
        require(DistantHorizonsResources.CLOUD == 25 * 16 && DistantHorizonsResources.CLOUD_FILL == 28 * 16);
        require(DistantHorizonsResources.CLOUD >= DistantHorizonsResources.MIST + 32
                && DistantHorizonsResources.CLOUD_FILL + 32 <= stride);
        ByteBuffer packet = ByteBuffer.allocate(3 * stride).order(ByteOrder.nativeOrder());
        int base = stride + DistantHorizonsResources.CLOUD;
        var light = celestial(0.5f, 0);
        var source = CloudShadowSource.createSynthetic(4, 4, new boolean[4][4], 1L);
        DistantHorizonsResources.writeLighting(packet, stride, light, null);
        int fill = stride + DistantHorizonsResources.CLOUD_FILL;
        require(packet.getFloat(fill + 16) < packet.getFloat(stride + 16));
        require(packet.getFloat(fill + 16) > packet.getFloat(stride + 112));
        for (var mode : new CloudStatus[]{CloudStatus.FAST, CloudStatus.FANCY}) {
            var sky = CloudShadowFrameState.extract(mode, 192, 0xffffffff, 0, 0, 8, 800, 0, light, source);
            DistantHorizonsResources.writeClouds(packet, stride, sky);
            require(packet.getFloat(base + 12) == 1 && packet.getFloat(base) == sky.cloudHeight());
            require(packet.getFloat(base + 4) == sky.cloudHeight() + sky.cloudThickness());
            require(packet.getFloat(base + 8) == sky.cloudHeight() + (mode == CloudStatus.FANCY ? sky.cloudThickness() * 0.5f : 0));
            require(packet.getFloat(base + 16) == sky.cloudOffsetX() && packet.getFloat(base + 20) == sky.cloudOffsetZ());
            require(packet.getFloat(base + 24) == 1.0f / sky.gridWidth() && packet.getFloat(base + 28) == 1.0f / sky.gridHeight());
            require(packet.getFloat(base + 32) == light.toLightX() / light.toLightY());
            require(packet.getFloat(base + 36) == light.toLightZ() / light.toLightY());
        }
        DistantHorizonsResources.writeClouds(packet, stride, CloudShadowFrameState.DISABLED);
        require(packet.getFloat(base + 12) == 0 && packet.getInt(2 * stride) == 0);
    }

    private static void cloudOcclusion() {
        String shader = """
                fragment main0_out main0(main0_in in [[stage_in]], texture2d<float> metallumCloudTerrainDepth [[texture(7)]],
                    float4 gl_FragCoord [[position]]) { float d = in.vertexDistance; }
                """;
        String patched = DistantCloudDepth.adapt(shader);
        require(DistantCloudDepth.patched(patched) && patched.equals(DistantCloudDepth.adapt(patched)));
        require(patched.contains("== 88") && patched.contains("cloudProjection.reverseZ")
                && patched.contains("cloudProjection.zeroToOne"));
        require(patched.indexOf("get_width() > 1u") < patched.indexOf("maclumaCloudDepth.read"));
        require(patched.contains("dot(pos.xyz, pos.xyz) < radius * radius") && patched.contains("discard_fragment()"));
        for (String changed : new String[]{shader.replace("vertexDistance", "distance"),
                shader.replace("gl_FragCoord", "position"), shader.replace("texture(7)", "texture(5)"),
                shader + "[[texture(6)]]", shader + "[[buffer(6)]]", shader + shader}) {
            require(changed.equals(DistantCloudDepth.adapt(changed)));
        }
    }

    private static void waterOptics() {
        var absorption = new LinearColor(0.18f, 0.055f, 0.022f);
        var enhanced = new WaterStyleProfile(true, false, 1, 0, 1, 1, 1, 0, 0, 0.34f, 1.15f, absorption);
        var legacy = new WaterStyleProfile(true, true, 1, 0, 1, 1, 1, 0, 0, 0.34f, 1.15f, absorption);
        require(DistantHorizonsResources.waterExtinction(legacy) == 0);
        require(Math.abs(DistantHorizonsResources.waterExtinction(enhanced)
                - absorption.luminance() * 1.15f * 1.4f) < 0.00001f);
        require(DistantHorizonsResources.WATER_GRID + 12 <= DistantHorizonsResources.STRIDE);
        require(DistantTerrainHeights.WATER_CELL == 6);
    }

    private static void nightWater() {
        int slot = DistantHorizonsResources.STRIDE;
        int sky = slot + DistantHorizonsResources.SKY;
        int darkness = slot + DistantHorizonsResources.WATER_DARKNESS;
        var bytes = ByteBuffer.allocate(slot * 2).order(ByteOrder.nativeOrder());
        var moon = celestial((float) Math.PI, 0);
        var sun = celestial(0, 0);
        // Sampled black sky disc and transparent red sunrise fan at time 17800.
        var midnight = CloudShadowFrameState.extract(null, 192, 0, 0xff000000, 0x00b23333, 8, 0, 0, moon, null);
        require(midnight.horizonRed() > 0.4f && midnight.horizonStrength() == 0);
        require(midnight.waterSkyFloor(moon) > 0 && midnight.waterSkyFloor(sun) == 0);
        DistantHorizonsResources.writeSky(bytes, slot, moon, midnight, 1, true, 1.0f);
        require(bytes.getFloat(sky) > 0 && bytes.getFloat(sky + 8) >= bytes.getFloat(sky));
        require(bytes.getFloat(slot + DistantHorizonsResources.HORIZON + 12) == 0);
        require(bytes.getFloat(darkness) == 1);
        var bright = CloudShadowFrameState.extract(null, 192, 0, 0xff6080ef, 0, 8, 0, 0, moon, null);
        require(bright.waterSkyFloor(moon) == 0);
        DistantHorizonsResources.writeSky(bytes, slot, moon, midnight, 0, false, 1.0f);
        require(bytes.getFloat(darkness) == 0 && bytes.getFloat(sky) == 0);
        DistantHorizonsResources.writeSky(bytes, slot, sun, bright, 1, true, 1.0f);
        var noon = WaterSkyRadiance.resolve(bright, sun);
        require(bytes.getFloat(darkness) == 0 && bytes.getFloat(sky + 8) == noon.blue());
        require(noon.red() > 0 && noon.blue() > noon.green() && noon.green() > noon.red());
        require(noon.blue() < bright.skyBlue() && noon.blue() / bright.skyBlue() < noon.red() / bright.skyRed());
        var dim = EnvironmentDescriptor.celestial(EnvironmentDescriptor.Medium.AIR,
                0, 1, 1, 1, 0.25f, 0.04f, 0.04f, 0.04f, 0, 0, 1);
        require(WaterSkyRadiance.resolve(bright, dim).blue() < noon.blue());

        // Simulate a fading fan with constant red RGB, including the last
        // nonzero alpha byte. The near and DH packets must fade together.
        float previous = -1;
        var low = celestial(1.70f, 0);
        for (int alpha : new int[]{0, 1, 16, 64, 128, 192, 255}) {
            var sunset = CloudShadowFrameState.extract(null, 192, 0, 0xff000000,
                    (alpha << 24) | 0xff3920, 8, 0, 0, low, null);
            float weight = sunset.waterHorizonWeight();
            require(weight > previous && weight <= sunset.horizonStrength());
            if (alpha <= 16) require(weight < 0.005f);
            if (alpha == 255) require(weight == 1);
            DistantHorizonsResources.writeSky(bytes, slot, low, sunset, 1, true, 1);
            require(Math.abs(bytes.getFloat(slot + DistantHorizonsResources.HORIZON + 12)) == weight);
            previous = weight;
        }
    }

    private static void mistPacket() {
        class Frame extends FogData implements AtmosphereStylePolicy.MistState {
            boolean active;
            public boolean metallum$hasMist() { return active; }
            public void metallum$setMist(boolean enabled) { active = enabled; }
        }
        Frame frame = new Frame();
        frame.environmentalStart = 8;
        frame.environmentalEnd = 108;
        frame.color = new org.joml.Vector4f(1, 0.5f, 0, 1);
        int slot = DistantHorizonsResources.STRIDE;
        int mist = slot + DistantHorizonsResources.MIST;
        var bytes = ByteBuffer.allocate(slot * 2);
        frame.metallum$setMist(true);
        DistantHorizonsResources.writeMist(bytes, slot, frame);
        require(bytes.getFloat(mist) == 1 && Math.abs(bytes.getFloat(mist + 4) - 0.214f) < 0.001f
                && bytes.getFloat(mist + 12) == 0.01f && bytes.getFloat(mist + 16) == 8);
        DistantHorizonsResources.writeMist(bytes, slot, new FogData());
        require(bytes.getFloat(mist + 12) == 0);
    }

    private static void waterJitter() {
        ByteBuffer packet = ByteBuffer.allocate(DistantHorizonsResources.STRIDE).order(ByteOrder.nativeOrder());
        int offset = DistantHorizonsResources.WATER + 24;
        packet.putInt(offset - 4, 123);
        packet.putInt(offset + 8, 456);
        for (int phase = 0; phase < 8; phase++) {
            DistantWaterComposite.recordJitter(9, phase);
            DistantWaterComposite.writeJitter(packet, offset, 9);
            require(Math.abs(packet.getFloat(offset)) <= 0.875f);
            require(Math.abs(packet.getFloat(offset + 4)) <= 0.875f);
            require(packet.getFloat(offset + 4) != 0f);
        }
        require(packet.getFloat(offset) == 0.875f && packet.getFloat(offset + 4) == 0.875f);
        DistantWaterComposite.writeJitter(packet, offset, 10);
        require(packet.getLong(offset) == 0);
        for (int phase : new int[]{-1, 8}) {
            DistantWaterComposite.recordJitter(10, phase);
            DistantWaterComposite.writeJitter(packet, offset, 10);
            require(packet.getLong(offset) == 0);
        }
        require(packet.getInt(offset - 4) == 123 && packet.getInt(offset + 8) == 456);
    }

    private static void waterReceiver() {
        require(DistantHorizonsResources.MIST == DistantHorizonsResources.WATER + 32);
        require(DistantHorizonsResources.MIST + 32 <= DistantHorizonsResources.STRIDE);
        String prefix = """
                float4x4 uDhInvMvmProj;
                uint uDepthIsZeroToPositiveOne;
                float2 texCoord;
                float4 maclumaLodLinear(float4 encoded);
                fragment main0_out main0(main0_in in [[stage_in]], constant fragUniformBlock& _36 [[buffer(0)]],
                    texture2d<float> uDhDepthTexture [[texture(3)]], texture2d<float> uDhColorTexture [[texture(2)]]) {
                """;
        for (String path : new String[]{"mc_composite_reverse_z", "vanilla_fade"}) {
            boolean fade = path.equals("vanilla_fade");
            String input = prefix + (fade ? """
                    float dhFragmentDepth = d;
                    float weight = smoothstep(beginLod, endLod, distance);
                    float3 color = mix(combinedMcDhColor.xyz, maclumaLodLinear(param_5).xyz, float3(weight));
                    """ : """
                    float dhDepth = d;
                    float4 dhColor = maclumaLodLinear(param);
                    float coverage;
                    """) + "}";
            String result = DistantWaterShader.adapt(path, input);
            require(DistantWaterShader.patched(result));
            require(result.contains(fade ? "maclumaShore(maclumaLodLinear(param_5), in.texCoord, dhFragmentDepth"
                    : "dhColor = maclumaShore(dhColor, in.texCoord, dhDepth"));
            require(result.contains("lodFog [[texture(" + DistantWaterShader.FOG_SLOT + ")]]"));
            require(result.contains("fog.sample(resolved, hitUv") && result.contains("fog.sample(resolved, uv"));
            String occupied = input + "[[texture(" + DistantWaterShader.FOG_SLOT + ")]]";
            require(occupied.equals(DistantWaterShader.adapt(path, occupied)));
            require(result.contains("maclumaRestoreShafts(maclumaShore(") == fade);
            require(result.contains("rays.get_width() > 1u") == fade);
            require(result.contains("overlapRays [[texture(" + DistantWaterShader.RAYS_SLOT + ")]]") == fade);
            if (fade) {
                String conflict = input + "[[texture(" + DistantWaterShader.RAYS_SLOT + ")]]";
                require(conflict.equals(DistantWaterShader.adapt(path, conflict)));
            }
            require(result.contains("float4 mist = params[2];")
                    && result.indexOf("base.rgb = mix(base.rgb, mist.rgb, veil)") < result.indexOf("float columnTop")
                    && result.contains("max(veil, reflectedVeil)"));
            require(result.contains("float columnTop = float(column & 16383u) - 8192.0f - water.z;"));
            require(result.indexOf("columnTop * h.w") < result.indexOf("reflect(h.xyz"));
            require(result.contains("q.y > (p.y + 0.24f) * q.w"));
            require(result.contains("float2 jitter = params[1].zw / extent;")
                    && result.contains("float4 raster = h - inv[0] * jitter.x - inv[1] * jitter.y;")
                    && result.contains("float2 rasterUv = (st + jitter) * 0.5f + 0.5f;")
                    && result.contains("colors.sample(resolved, hitUv, level(0.0f))")
                    && !result.contains("colors.read(hit)"));
            require(result.equals(DistantWaterShader.adapt(path, result)));
            require(input.equals(DistantWaterShader.adapt("copy", input)));
            for (String changed : new String[]{input + "[[buffer(29)]]", input + "[[buffer(30)]]",
                    input.replace("uDhDepthTexture", "unknown"), input.replace("uDhInvMvmProj", "other")}) {
                require(changed.equals(DistantWaterShader.adapt(path, changed)));
            }
        }
    }

    private static void heightWindow() {
        long top = (130L << 20) | (126L << 8);
        require(DistantTerrainHeights.pack(top, -64) == 8192 + 66);
        require(DistantTerrainHeights.pack(top | (1L << 60), -64) == 16384 + 8192 + 66);
        for (int worldY : new int[]{-32, 63, 142, 315}) {
            int water = Short.toUnsignedInt(DistantTerrainHeights.pack(top | (12L << 60), worldY - 130));
            require(water == (32768 | (8192 + worldY)));
        }
        require(DistantTerrainHeights.pack(12L << 60, -64) == 0);
        require(DistantTerrainHeights.pack(0, -64) == 0);

        var world = new DistantTerrainHeights.World();
        var window = new DistantTerrainHeights.Window();
        var data = java.nio.ShortBuffer.allocate(DistantTerrainHeights.WINDOW_SHORTS + 1);
        data.put(0, (short) -1);
        short[] coarse = new short[4096];
        coarse[63 * 64 + 32] = 12;
        int page = DistantTerrainHeights.WATER_PAGE;
        short[] water = new short[4 * page];
        short sea = (short) (32768 | (8192 + 63));
        DistantTerrainHeights.addWater(water, 1, 64, 126, sea, (0x2b529fL << 32) | (127L << 20) | (125L << 8));
        DistantTerrainHeights.addWater(water, 1, 66, 124, sea, (0x3078a8L << 32) | (127L << 20) | (60L << 8));
        DistantTerrainHeights.addWater(water, 1, 72, 126, sea, 0);
        DistantTerrainHeights.addWater(water, 1, 72, 124, (short) (sea + 1), 0);
        world.publish(new DistantTerrainHeights.Tile(-2, -2, 1, coarse, water));
        window.update(world, -8, -8, data, 1);
        int index = 1 + 255 * 4096 + 63 * 64;
        require(data.get(0) == -1 && data.get(index) == 12 && data.get(index + 1) == 12);
        int color = 1 + DistantTerrainHeights.SAMPLES + 255 * page + 7 * 8 * DistantTerrainHeights.WATER_CELL;
        require(data.get(color) == 8192 + 63 && data.get(color + 1) == 8);
        require(data.get(color + 2) == 4 * (43 + 48) && data.get(color + 3) == 4 * (82 + 120)
                && data.get(color + 4) == 4 * (159 + 168));
        require(data.get(color + 5) == 4 * (2 + 28));
        require(data.get(color + DistantTerrainHeights.WATER_CELL) == -1);
        short[] fine = new short[4096];
        fine[63 * 64] = 25;
        world.publish(new DistantTerrainHeights.Tile(-1, -1, 0, fine, null));
        window.update(world, -8, -8, data, 1);
        require(data.get(index) == 25 && data.get(index + 1) == 0);
        require(data.get(color) == 0 && data.get(color + 1) == 0);
        window.update(world, 8, 8, data, 1);
        require(data.get(index) == 0);
        window.update(world, -8, -8, data, 1);
        require(data.get(index) == 25);
        window.update(new DistantTerrainHeights.World(), -8, -8, data, 1);
        require(data.get(index) == 0 && world.find(31, 31) == null);
    }

    private static void endLighting() {
        int stride = DistantHorizonsResources.STRIDE;
        var bytes = ByteBuffer.allocate(3 * stride).order(ByteOrder.nativeOrder());
        for (int i = stride; i < 2 * stride; i += 4) bytes.putFloat(i, 9.0f);
        bytes.putInt(stride - 4, 123);
        bytes.putInt(2 * stride, 456);
        var end = EnvironmentDescriptor.ambientOnly(EnvironmentDescriptor.Profile.END,
                EnvironmentDescriptor.Medium.AIR, 0.1975f, 0.1375f, 0.2725f);
        DistantHorizonsResources.writeEndLighting(bytes, stride, end);
        for (int face = 0; face < 6; face++) {
            int row = stride + face * 16;
            require(Math.abs(bytes.getFloat(row) - 0.1975f / (float) Math.PI) < 1.0e-6f);
            require(Math.abs(bytes.getFloat(row + 4) - 0.1375f / (float) Math.PI) < 1.0e-6f);
            require(Math.abs(bytes.getFloat(row + 8) - 0.2725f / (float) Math.PI) < 1.0e-6f);
            require(bytes.getFloat(row + 12) == DistantHorizonsResources.END_LIGHT_MODE);
        }
        for (int i = stride + 6 * 16; i < 2 * stride; i += 4) {
            require(bytes.getFloat(i) == 0.0f);
        }
        require(bytes.getInt(stride - 4) == 123 && bytes.getInt(2 * stride) == 456);
    }

    private static EnvironmentDescriptor celestial(float angle, float rain) {
        return EnvironmentDescriptor.celestial(EnvironmentDescriptor.Medium.AIR,
                angle, 1, 1, 1, 1, 0.04f, 0.04f, 0.04f, rain, 0, 1);
    }

    private static void require(boolean value) {
        if (!value) throw new AssertionError("Distant Horizons / MetalFX reload");
    }
}
