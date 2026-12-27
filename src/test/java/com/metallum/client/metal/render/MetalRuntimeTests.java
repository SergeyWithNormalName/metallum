package com.metallum.client.metal.render;

import com.metallum.client.compat.sodium.SodiumIndexedIndirectBatcher;

import com.metallum.client.renderer.DisplayOutputMode;
import com.metallum.client.renderer.RenderContractMode;
import com.metallum.client.renderer.RendererGenerationPlanner;
import com.metallum.client.hdr.HdrOutputMode;
import com.metallum.client.hdr.HdrPipelinePolicy;
import com.metallum.client.hdr.HdrShaderFlavor;
import com.metallum.client.hdr.HdrSourceEncoding;
import com.metallum.client.hdr.MetallumMaterialState;
import com.metallum.client.hdr.SceneLinearClearColor;
import com.metallum.client.lighting.AdvancedLightingRuntime;
import com.metallum.client.lighting.AdvancedLight;
import com.metallum.client.lighting.LightSourceKind;
import com.metallum.client.lighting.MinecraftLightPolicy;
import com.metallum.client.lighting.SurfaceMaterialPolicy;
import com.metallum.client.lighting.ShadowEmitterFootprint;
import com.metallum.client.renderer.AdvancedLightingLayout;
import com.metallum.client.renderer.LightingModel;
import com.metallum.client.renderer.LightingPreset;
import com.metallum.client.renderer.LocalVoxelShadowAtlasLayout;
import com.metallum.client.renderer.LocalVoxelShadowLayout;
import com.metallum.client.renderer.MetalCapabilities;
import com.metallum.client.renderer.MetalExecutorKind;
import com.metallum.client.renderer.RendererFeatureMask;
import com.metallum.client.renderer.RendererGenerationConfig;
import com.metallum.client.renderer.temporal.FrameState;
import com.metallum.client.metal.render.mtl.MTLHazardTrackingMode;
import com.metallum.client.metal.render.mtl.MTLResourceOptions;
import com.metallum.client.metal.render.mtl.MTLStorageMode;
import com.metallum.client.metal.render.mtl.MTLPixelFormat;
import com.mojang.blaze3d.GpuOutOfMemoryException;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.platform.BlendFactor;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vulkan.VulkanBindGroupLayout;
import com.mojang.blaze3d.vulkan.VulkanBindGroupLayout.VulkanBindGroupEntryType;
import com.metallum.client.lighting.EntityShadowProxy;
import com.metallum.client.lighting.EntityShadowProxySnapshot;
import com.metallum.client.lighting.LightWorldToken;
import com.metallum.client.lighting.shader.AdvancedDirectLightingShaderPatcher;
import com.metallum.client.lighting.shader.CloudShadowBindingAbi;
import com.metallum.client.lighting.shader.VoxelShadowBindingAbi;
import com.metallum.client.voxel.VoxelClipmapSnapshot;
import com.metallum.client.voxel.VoxelWorldToken;
import net.minecraft.client.renderer.RenderPipelines;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;

public final class MetalRuntimeTests {
    private MetalRuntimeTests() {
    }

    private static void testLavaLightResponse() {
        AdvancedLight fluid = new AdvancedLight(1, 1, LightSourceKind.BLOCK,
                0, 32, 0, 18, 1, 0.08f, 0.004f, 100, 240, true);
        AdvancedLight fire = new AdvancedLight(2, 1, LightSourceKind.BLOCK,
                0, 32, 0, 12.75f, 1, 0.08f, 0.004f, 3.15f, 240);
        AdvancedLight custom = new AdvancedLight(3, 1, LightSourceKind.BLOCK,
                0, 32, 0, 18, 1, 1, 1, 100, 240, true);
        require(MinecraftLightPolicy.isLavaEmitter(fluid)
                        && !MinecraftLightPolicy.isLavaEmitter(fire)
                        && !MinecraftLightPolicy.isLavaEmitter(custom),
                "Only lava should receive the fluid light curve");
        require(AdvancedLightingGpuResources.directRadius(18, true, true) == 14
                        && AdvancedLightingGpuResources.directRadius(12, true, true) == 12
                        && AdvancedLightingGpuResources.directRadius(18, true, false) == 18
                        && AdvancedLightingGpuResources.directRadius(18, false, true) == 18,
                "Only oversized Nether lava sources should lose range");
        for (boolean nether : new boolean[]{false, true}) {
            require(AdvancedLightingGpuResources.lavaIntensity(3.15f, nether) == 3.15f,
                    "A single lava cell must retain its intensity");
            float previous = 0;
            for (int i = 1; i <= 512; i++) {
                float value = AdvancedLightingGpuResources.lavaIntensity(i, nether);
                require(value > previous && value <= i && value < 28, "Invalid dense lava roll-off");
                previous = value;
            }
        }
        require(AdvancedLightingGpuResources.lavaIntensity(100, false)
                        > AdvancedLightingGpuResources.lavaIntensity(100, true),
                "Ordinary caves should retain stronger localized lava light");
    }

    private static void testHalfDiffuseDynamicLightTail() {
        int stride = LocalVoxelShadowLayout.PROXY_SLOT_BYTES;
        int base = LocalVoxelShadowLayout.PROXY_PACKET_BYTES;
        int tailBytes = LocalVoxelShadowLayout.HALF_DIFFUSE_PROXY_BYTES;
        int max = LocalVoxelShadowLayout.HALF_DIFFUSE_PROXY_MAX_LIGHTS;
        long frame = 0x123456778899aabbL;
        ByteBuffer ring = ByteBuffer.allocate(stride * 3).order(ByteOrder.nativeOrder());
        int following = 0xfedcba98;
        ring.putInt(stride * 2, following);
        ByteBuffer tail = ring.slice(stride + base, tailBytes).order(ByteOrder.nativeOrder());
        FrameState.CameraPosition camera = new FrameState.CameraPosition(12.0, 64.0, -16.0);
        require(HalfDiffuseDynamicLights.pack(tail, frame, List.of(), camera) == 0
                        && tail.getInt(0) == LocalVoxelShadowLayout.HALF_DIFFUSE_PROXY_MAGIC
                        && tail.getInt(4) == 0 && tail.getInt(8) == 0
                        && tail.getInt(12) == (int) frame && tail.getInt(16) == (int) (frame >>> 32),
                "empty half diffuse record and frame stamp");

        List<AdvancedLight> mixed = List.of(
                new AdvancedLight(1, 1, LightSourceKind.BLOCK, 12, 64, -16, 4, 1, 1, 1, 1, 1),
                new AdvancedLight(2, 1, LightSourceKind.ENTITY, 41, 64, -16, 4, 1, 1, 1, 1, 1),
                new AdvancedLight(3, 1, LightSourceKind.ENTITY, 40.5, 64, -16, 4, 1, 1, 1, 1, 1),
                new AdvancedLight(4, 1, LightSourceKind.ENTITY, 13, 64, -16, 4, 1, 1, 1, 1, 1));
        require(HalfDiffuseDynamicLights.pack(tail, frame + 1, mixed, camera) == 2
                        && tail.getInt(4) == mixed.size() && tail.getInt(8) == 2
                        && tail.getInt(20) == 2 && tail.getInt(24) == 3,
                "half diffuse record keeps sorted in-range upload indices");

        List<AdvancedLight> overflow = new ArrayList<>();
        for (int i = 0; i <= max; i++) {
            overflow.add(new AdvancedLight(i + 1L, 1, LightSourceKind.ENTITY,
                    12, 64, -16, 4, 1, 1, 1, 1, 1));
        }
        int end = (LocalVoxelShadowLayout.HALF_DIFFUSE_PROXY_HEADER_WORDS + max) * Integer.BYTES;
        tail.putInt(end, following);
        require(HalfDiffuseDynamicLights.pack(tail, frame + 2, overflow, camera) == max + 1
                        && tail.getInt(8) == max + 1 && tail.getInt(end - 4) == max - 1
                        && tail.getInt(end) == following && ring.getInt(stride * 2) == following,
                "half diffuse overflow neither wraps the count nor overwrites another slot");
    }

    private static void testPreflightArchiveRetention() {
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] jar = {1}, library = {2};
            String basic = SodiumNativePreflight.archiveKey(digest, jar, library, false);
            String authored = SodiumNativePreflight.archiveKey(digest, jar, library, true);
            require(!basic.equals(authored)
                            && basic.equals(SodiumNativePreflight.archiveKey(digest, jar, library, false))
                            && !basic.equals(SodiumNativePreflight.archiveKey(digest, new byte[]{3}, library, false))
                            && !basic.equals(SodiumNativePreflight.archiveKey(digest, jar, new byte[]{3}, false)),
                    "Preflight archive must track the JAR, shader library and LabPBR specialization");
            var dir = java.nio.file.Files.createTempDirectory("macluma-pso-");
            var archives = new ArrayList<java.nio.file.Path>();
            for (int i = 0; i < 10; i++) {
                var file = dir.resolve("pso-v2-arm64-Test-" + "%064x".formatted(i) + "-AppleM1Pro-123-27.2.0.metallib");
                java.nio.file.Files.createFile(file);
                java.nio.file.Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(1000L * i));
                archives.add(file);
            }
            var foreign = java.nio.file.Files.createFile(dir.resolve("pso-v2-arm64-unrelated.metallib"));
            SodiumNativePreflight.trimArchives(dir, "f".repeat(64));
            require(archives.stream().allMatch(java.nio.file.Files::exists), "missing active archive removed backups");
            SodiumNativePreflight.trimArchives(dir, "0".repeat(64));
            for (int i = 0; i < archives.size(); i++) {
                require(java.nio.file.Files.exists(archives.get(i)) == (i == 0 || i >= 3), "wrong rollback archive retained");
            }
            String stem = archives.getFirst().getFileName().toString().replace(".metallib", "");
            var firstPart = java.nio.file.Files.createFile(dir.resolve(stem + "-part1.metallib"));
            var secondPart = java.nio.file.Files.createFile(dir.resolve(stem + "-part2.metallib"));
            var unrelated = java.nio.file.Files.createFile(dir.resolve(stem + "-part3.metallib"));
            for (var path : List.of(firstPart, secondPart, unrelated)) {
                java.nio.file.Files.setLastModifiedTime(path, java.nio.file.attribute.FileTime.fromMillis(0));
            }
            SodiumNativePreflight.trimArchives(dir, "0".repeat(64));
            for (int i = 0; i < archives.size(); i++) {
                require(java.nio.file.Files.exists(archives.get(i)) == (i == 0 || i >= 5),
                        "supplemental archives exceeded the eight-file cache limit");
                java.nio.file.Files.deleteIfExists(archives.get(i));
            }
            java.nio.file.Files.delete(firstPart);
            java.nio.file.Files.delete(secondPart);
            java.nio.file.Files.delete(unrelated);
            java.nio.file.Files.delete(foreign);
            java.nio.file.Files.delete(dir);
        } catch (java.io.IOException | java.security.NoSuchAlgorithmException failure) {
            throw new AssertionError(failure);
        }
    }

    public static void main(final String[] args) {
        testPreflightArchiveRetention();
        SourcePresentationAdmissionTests.main(args);
        DistantHorizonsLightingTests.run();
        testLavaLightResponse();
        testDestructionQueueDefersReentrantAdds();
        testDestructionQueueToleratesReentrantRotation();
        testDestructionQueueSpreadsBurst();
        testDestructionQueueClose();
        testTextureAllocationFailure();
        testResourceRanges();
        testMultiDrawRanges();
        testClosedBufferRetainsHandleUntilDeferredRelease();
        testCpuVisibleSodiumIndirectResizeSlice();
        testTexelViewCacheReuseAndInvalidation();
        testTextureBindingHolderUpdatesInPlace();
        testDynamicBackingPoolBoundsAndReuse();
        testPrivateGeometryHeapRouting();
        testGeometryBuffersUseTrackedHazards();
        testPartialDynamicWritePreservation();
        testFenceTimeoutRounding();
        testEdrRefreshThrottle();
        testWaterMaterialClockIsMonotonic();
        testGpuTimingDetailGate();
        testDynamicShadowShapeTableStaging();
        testLocalShadowLightReuse();
        testLocalShadowResidentAtlasContracts();
        testHalfDiffuseDynamicLightTail();
        testJavaWorkloadTelemetryGateAndReset();
        testJavaWorkloadTelemetryDoesNotInferMappedWrites();
        testGpuTimingStageAbi();
        testFrameInterpolationTicketCommitBoundary();
        testResourceBindingPacketReuseAndValidation();
        testResourceBindingBatchSelector();
        testSodiumLightLegacyPatchPacketAndFacadeValidation();
        testCanonicalShaderResourceLayout();
        testVoxelShadowTraversalMslLoopContract();
        testReflectionVertexParamsBindingMask();
        testPipelineLocalBindingRemap();
        testPendingUiSeedConsumeOnceLifecycle();
        testTrackedUiTextureAllocationScope();
        testWorldSceneCaptureGate();
        testMaterialWorldPassGate();
        testAdvancedLightingAdmissionLimits();
        testAdvancedLightingWorkDeclaration();
        testVoxelFailureIsolationPolicy();
        testVoxelDebugChecksumScheduling();
        testAdvancedLightingPerSubmitLatch();
        testMojangLogoFp16BlendCompatibility();
        testSignedMetalLinesCoverageContract();
        testHdrSceneColorRouting();
        testL2GenerationResourceRouting();
        testL2AtomicMaterialFallback();
        testAutomaticMaterialContractAndCompatibilityOverride();
        testLocalShadowIndependentEntityProxyContract();
    }

    private static void testVoxelShadowTraversalMslLoopContract() {
        String loop = "    for (uint hardStep = 0u; hardStep < maxSteps; hardStep++) {\n"
                + "        visibility *= 0.5f;\n"
                + "    }\n";
        String patched = MetalCrossShaderCompiler.preserveVoxelShadowTraversalLoop(loop);
        require(patched.contains("#pragma clang loop unroll(disable)\n" + loop),
                "L6 MSL traversal lost its no-unroll loop contract");
        expectIllegalState(() -> MetalCrossShaderCompiler.preserveVoxelShadowTraversalLoop(
                loop + loop));
        String cachedOnly = "static float cachedVisibility() { return 1.0; }";
        require(MetalCrossShaderCompiler.preserveVoxelShadowTraversalLoop(cachedOnly)
                        .equals(cachedOnly),
                "cached L6 MSL unexpectedly required a dead DDA traversal loop");
    }

    private static void testReflectionVertexParamsBindingMask() {
        require(LocalVoxelShadowGpuResources.vertexFieldParamsStageMask(false)
                        == MetalCompiledRenderPipeline.STAGE_FRAGMENT,
                "ordinary L6 params must remain fragment-only");
        require(LocalVoxelShadowGpuResources.vertexFieldParamsStageMask(true)
                        == (MetalCompiledRenderPipeline.STAGE_FRAGMENT
                        | MetalCompiledRenderPipeline.STAGE_VERTEX),
                "vertex field consumers must bind current camera params to both stages");
    }

    private static void testDynamicShadowShapeTableStaging() {
        var staging = new DynamicVoxelShadowGpuResources.ShapeTableStaging();
        int limit = com.metallum.client.voxel.VoxelShapeRegistry.MAX_GPU_PAYLOAD_BYTES;
        try (Arena arena = Arena.ofConfined()) {
            long first = staging.stage(arena, new byte[24]).address();
            require(first % Long.BYTES == 0, "shape upload must be aligned");
            require(staging.stage(arena, new byte[1024]).address() == first, "initial staging reuse");
            long grown = staging.stage(arena, new byte[1032]).address();
            byte[] payload = new byte[1040];
            payload[1039] = 77;
            MemorySegment actual = staging.stage(arena, payload);
            require(grown != first && actual.address() == grown && actual.byteSize() == payload.length
                            && actual.mismatch(MemorySegment.ofArray(payload)) == -1L,
                    "growing shape tables should reuse storage and expose only the valid bytes");
            MemorySegment largest = staging.stage(arena, new byte[limit]);
            require(largest.byteSize() == limit && largest.address() % Long.BYTES == 0,
                    "maximum shape table must fit the upload");
            require(staging.stage(arena, new byte[24]).byteSize() == 24, "discard previous upload tail");
            expectIllegalArgument(() -> staging.stage(arena, new byte[16]));
            expectIllegalArgument(() -> staging.stage(arena, new byte[25]));
            expectIllegalArgument(() -> staging.stage(arena, new byte[limit + 8]));
        }
    }

    private static void testLocalShadowLightReuse() {
        var cells = List.of(new ShadowEmitterFootprint.Block(3, 64, 0), new ShadowEmitterFootprint.Block(4, 64, 0));
        var light = new AdvancedLight(8L, 1L, LightSourceKind.BLOCK, 4.0, 64.0, 0.0,
                12.0f, 1.0f, 0.8f, 0.5f, 1.0f, 10, true, ShadowEmitterFootprint.of(cells));
        var key = LocalVoxelShadowGpuResources.CacheLightKey.of(light);
        for (int mask = 0; mask < 64; mask++) {
            var candidate = new AdvancedLight((mask & 1) == 0 ? 8L : 9L, 2L, LightSourceKind.BLOCK,
                    (mask & 2) == 0 ? 4.0 : Math.nextUp(4.0),
                    (mask & 4) == 0 ? 64.0 : Math.nextDown(64.0),
                    (mask & 8) == 0 ? 0.0 : -0.0,
                    (mask & 16) == 0 ? 12.0f : Math.nextUp(12.0f),
                    0.2f, 0.4f, 0.7f, 0.5f, 11, true,
                    (mask & 32) == 0 ? ShadowEmitterFootprint.of(cells) : ShadowEmitterFootprint.empty());
            require(key.matches(candidate) == key.equals(LocalVoxelShadowGpuResources.CacheLightKey.of(candidate))
                            && key.matches(candidate) == (mask == 0),
                    "reused shadow key changed the exact source identity");
        }
        var clipmap = new VoxelClipmapSnapshot(new VoxelWorldToken(1L, "minecraft:overworld"),
                1L, List.of(new VoxelClipmapSnapshot.Level(0, 1, 32, 0L, 0L, 0L, 1)));
        var base = new LocalVoxelShadowGpuResources.FrameLight(7, light, key, 16, 12.5,
                96, 0, true, clipmap, true, DynamicShadowAdmission.Phase.STATIC, -1, false, true);
        for (var phase : DynamicShadowAdmission.Phase.values()) {
            for (boolean allowed : new boolean[]{false, true}) {
                for (int slot = -1; slot < 4; slot++) {
                    var actual = base.withAdmission(allowed, phase, slot);
                    var expected = new LocalVoxelShadowGpuResources.FrameLight(7, light, key, 16, 12.5,
                            96, 0, true, clipmap, allowed, phase, slot, false, true);
                    require(actual.equals(expected) && (actual == base) == expected.equals(base)
                                    && actual.withAdmission(allowed, phase, slot) == actual,
                            "L6 admission changed frame data or allocated an identical record");
                }
            }
        }
    }

    private static void testLocalShadowResidentAtlasContracts() {
        ByteBuffer staging = ByteBuffer.allocateDirect(8);
        staging.position(2);
        LocalVoxelShadowGpuResources.copyPagePayload(
                staging, new byte[]{11, 22, 33, 44}
        );
        require(staging.position() == 6
                        && staging.get(2) == 11 && staging.get(3) == 22
                        && staging.get(4) == 33 && staging.get(5) == 44,
                "L6 heap page payload was not copied safely into mapped staging");
        expectIllegalArgument(() -> LocalVoxelShadowGpuResources.copyPagePayload(
                ByteBuffer.allocateDirect(3), new byte[4]
        ));
        expectIllegalArgument(() -> LocalVoxelShadowGpuResources.copyPagePayload(
                ByteBuffer.allocateDirect(4).asReadOnlyBuffer(), new byte[4]
        ));

        int lightCount = 594;
        int descriptorCapacity = 640;
        ByteBuffer descriptors = ByteBuffer.allocate(
                descriptorCapacity * LocalVoxelShadowAtlasLayout.DESCRIPTOR_STRIDE_BYTES
        ).order(ByteOrder.nativeOrder());
        LocalVoxelShadowGpuResources.initializeDescriptorRange(
                descriptors, lightCount
        );
        require(LocalVoxelShadowGpuResources.descriptorCoverage(
                        descriptors, lightCount
                ).failClosed() == lightCount
                        && descriptors.getInt(
                        lightCount * LocalVoxelShadowAtlasLayout.DESCRIPTOR_STRIDE_BYTES
                                + LocalVoxelShadowAtlasLayout.DESCRIPTOR_STATE_OFFSET
                ) == LocalVoxelShadowAtlasLayout.DESCRIPTOR_STATE_APPROXIMATE_DIRECT,
                "L6 active descriptor range was not initialized fail-closed");
        for (int index = 0; index < lightCount; index++) {
            int state = LocalVoxelShadowGpuResources.uncachedDescriptorState(
                    true, false, false
            );
            LocalVoxelShadowGpuResources.packDescriptor(
                    descriptors, index, state, 0L, 0
            );
        }
        LocalVoxelShadowGpuResources.DescriptorCoverage coverage =
                LocalVoxelShadowGpuResources.descriptorCoverage(descriptors, lightCount);
        require(coverage.total() == lightCount
                        && coverage.approximateDirect() == lightCount
                        && coverage.building() == 0
                        && coverage.ready() == 0 && coverage.stale() == 0
                        && coverage.failClosed() == 0,
                "dense L6 upload lights disappeared while resident pages were unavailable");
        for (int offset = lightCount * LocalVoxelShadowAtlasLayout.DESCRIPTOR_STRIDE_BYTES;
             offset < descriptors.capacity(); offset++) {
            require(descriptors.get(offset) == 0,
                    "unused L6 descriptor tail was not zeroed");
        }

        require(LocalVoxelShadowGpuResources.uncachedDescriptorState(
                        true, false, false
                ) == LocalVoxelShadowAtlasLayout.DESCRIPTOR_STATE_APPROXIMATE_DIRECT,
                "cache-eligible emitter stopped contributing during page bootstrap");
        require(LocalVoxelShadowGpuResources.uncachedDescriptorState(
                        false, false, true
                ) == LocalVoxelShadowAtlasLayout.DESCRIPTOR_STATE_APPROXIMATE_DIRECT
                        && LocalVoxelShadowGpuResources.uncachedDescriptorState(
                        true, false, true
                ) == LocalVoxelShadowAtlasLayout.DESCRIPTOR_STATE_APPROXIMATE_DIRECT,
                "page retry state blacked out a valid direct source");
        require(LocalVoxelShadowGpuResources.uncachedDescriptorState(
                        true, true, false
                ) == LocalVoxelShadowAtlasLayout.DESCRIPTOR_STATE_APPROXIMATE_DIRECT
                        && LocalVoxelShadowGpuResources.uncachedDescriptorState(
                        false, true, false
                ) == LocalVoxelShadowAtlasLayout.DESCRIPTOR_STATE_APPROXIMATE_DIRECT,
                "atlas capacity pressure blacked out a valid direct source");

        require(LocalVoxelShadowGpuResources.uploadBudget(LightingPreset.PERFORMANCE)
                        .equals(new LocalVoxelShadowGpuResources.UploadBudget(4, 1L << 20))
                        && LocalVoxelShadowGpuResources.uploadBudget(LightingPreset.BALANCED)
                        .equals(new LocalVoxelShadowGpuResources.UploadBudget(8, 2L << 20))
                        && LocalVoxelShadowGpuResources.uploadBudget(LightingPreset.ULTRA)
                        .equals(new LocalVoxelShadowGpuResources.UploadBudget(12, 4L << 20))
                        && LocalVoxelShadowGpuResources.pendingPayloadBudget(
                        LightingPreset.PERFORMANCE) == 8L << 20
                        && LocalVoxelShadowGpuResources.pendingPayloadBudget(
                        LightingPreset.BALANCED) == 16L << 20
                        && LocalVoxelShadowGpuResources.pendingPayloadBudget(
                        LightingPreset.ULTRA) == 32L << 20
                        && LocalVoxelShadowGpuResources.cacheWorkerCount(
                        LightingPreset.PERFORMANCE) == 2
                        && LocalVoxelShadowGpuResources.cacheWorkerCount(
                        LightingPreset.BALANCED) == 2
                        && LocalVoxelShadowGpuResources.cacheWorkerCount(
                        LightingPreset.ULTRA) == 3
                        && LocalVoxelShadowGpuResources.cacheRefreshWorkerCount(
                        LightingPreset.PERFORMANCE) == 1
                        && LocalVoxelShadowGpuResources.cacheRefreshWorkerCount(
                        LightingPreset.BALANCED) == 2
                        && LocalVoxelShadowGpuResources.cacheRefreshPendingBuildLimit(
                        LightingPreset.BALANCED) == 4
                        && LocalVoxelShadowGpuResources.backgroundPendingBuildLimit(
                        LightingPreset.BALANCED) == 4
                        && LocalVoxelShadowGpuResources.effectiveMaxSteps(
                        LightingPreset.BALANCED, 64, 96) == 96
                        && LocalVoxelShadowGpuResources.effectiveMaxSteps(
                        LightingPreset.BALANCED, 16, 96) == 64
                        && LocalVoxelShadowGpuResources.effectiveMaxSteps(
                        LightingPreset.PERFORMANCE, 64, 32) == 32
                        && LocalVoxelShadowGpuResources.atlasCapacityAllows(
                        LocalVoxelShadowGpuResources.REPLACEMENT_RESERVE_BYTES * 2L,
                        0L,
                        LocalVoxelShadowGpuResources.REPLACEMENT_RESERVE_BYTES,
                        true)
                        && !LocalVoxelShadowGpuResources.atlasCapacityAllows(
                        LocalVoxelShadowGpuResources.REPLACEMENT_RESERVE_BYTES,
                        0L,
                        LocalVoxelShadowGpuResources.REPLACEMENT_RESERVE_BYTES,
                        true)
                        && LocalVoxelShadowGpuResources.atlasCapacityAllows(
                        LocalVoxelShadowGpuResources.REPLACEMENT_RESERVE_BYTES,
                        0L,
                        LocalVoxelShadowGpuResources.REPLACEMENT_RESERVE_BYTES,
                        false)
                        && LocalVoxelShadowGpuResources.capacityRecoveryEvictionAllowed(0L, 0)
                        && !LocalVoxelShadowGpuResources.capacityRecoveryEvictionAllowed(1L, 0)
                        && !LocalVoxelShadowGpuResources.capacityRecoveryEvictionAllowed(0L, 1),
                "L6 pending/upload work lost its per-frame and retained byte caps");
        require(!LocalVoxelShadowGpuResources.descriptorRepackRequired(0, false)
                        && LocalVoxelShadowGpuResources.descriptorRepackRequired(1, false)
                        && LocalVoxelShadowGpuResources.descriptorRepackRequired(0, true),
                "L6 descriptors are not repacked exactly when atlas or dynamic state changes");
        expectIllegalArgument(() ->
                LocalVoxelShadowGpuResources.descriptorRepackRequired(-1, false));
        require(LocalVoxelShadowGpuResources.capacityWaitStateStable(
                        true, true, true, true, true, 0, 1)
                        && !LocalVoxelShadowGpuResources.capacityWaitStateStable(
                        false, true, true, true, true, 0, 1)
                        && !LocalVoxelShadowGpuResources.capacityWaitStateStable(
                        true, true, true, false, true, 0, 1)
                        && !LocalVoxelShadowGpuResources.capacityWaitStateStable(
                        true, true, true, true, true, 1, 1)
                        && !LocalVoxelShadowGpuResources.capacityWaitStateStable(
                        true, true, true, true, true, 0, 0),
                "L6 capacity wait can skip work without an exact blocked steady state");
        expectIllegalArgument(() -> LocalVoxelShadowGpuResources.capacityWaitStateStable(
                true, true, true, true, true, -1, 1));
        require(LocalVoxelShadowGpuResources.nextBuildEdge(0, 64, false) == 64
                        && LocalVoxelShadowGpuResources.nextBuildEdge(
                        64, 64, false) == 64
                        && LocalVoxelShadowGpuResources.nextBuildEdge(
                        8, 64, true) == 64
                        && LocalVoxelShadowGpuResources.nextBuildEdge(
                        64, 64, true) == 0
                        && LocalVoxelShadowGpuResources.nextBuildEdge(
                        64, 16, true) == 16
                        && LocalVoxelShadowGpuResources.residentDescriptorState(
                        false, 64, 64)
                        == LocalVoxelShadowAtlasLayout.DESCRIPTOR_STATE_STALE_RETAINED
                        && LocalVoxelShadowGpuResources.residentDescriptorState(
                        true, 8, 64)
                        == LocalVoxelShadowAtlasLayout.DESCRIPTOR_STATE_STALE_RETAINED
                        && LocalVoxelShadowGpuResources.residentDescriptorState(
                        true, 64, 64)
                        == LocalVoxelShadowAtlasLayout.DESCRIPTOR_STATE_READY
                        && LocalVoxelShadowGpuResources.residentQualityUsable(
                        8, 64, 0, 0)
                        && LocalVoxelShadowGpuResources.residentQualityUsable(
                        64, 64, 1, 0)
                        && LocalVoxelShadowGpuResources.residentQualityUsable(
                        64, 16, 0, 0)
                        && LocalVoxelShadowGpuResources.residentQualityUsable(
                        64, 64, 0, 1)
                        && LocalVoxelShadowGpuResources.replacementTargetStillUseful(
                        64, 32, 12.0f, 28.64)
                        && !LocalVoxelShadowGpuResources.replacementTargetStillUseful(
                        64, 32, 12.0f, 49.1)
                        && LocalVoxelShadowGpuResources.replacementTargetStillUseful(
                        64, 64, 12.0f, 200.0)
                        && !LocalVoxelShadowGpuResources.replacementTargetStillUseful(
                        32, 64, 12.0f, 20.0)
                        && LocalVoxelShadowGpuResources.retryDelaySubmits(1) == 1
                        && LocalVoxelShadowGpuResources.retryDelaySubmits(2) == 2
                        && LocalVoxelShadowGpuResources.retryDelaySubmits(6) == 32
                        && LocalVoxelShadowGpuResources.retryDelaySubmits(20) == 32,
                "L6 distance-transition continuity, upgrade latching, or retry policy regressed");
        List<LocalVoxelShadowGpuResources.CapacityRecoveryCandidate> recoveryCandidates =
                List.of(
                        new LocalVoxelShadowGpuResources.CapacityRecoveryCandidate(
                                0, 1L, 0, 64, 12.0, 8, 4096L
                        ),
                        new LocalVoxelShadowGpuResources.CapacityRecoveryCandidate(
                                1, 2L, -1, 64, 1.0, 99, 4096L
                        ),
                        new LocalVoxelShadowGpuResources.CapacityRecoveryCandidate(
                                2, 3L, 0, 32, 100.0, 1, 4096L
                        ),
                        new LocalVoxelShadowGpuResources.CapacityRecoveryCandidate(
                                3, 4L, 0, 32, 100.0, 0, 4096L
                        ),
                        new LocalVoxelShadowGpuResources.CapacityRecoveryCandidate(
                                4, -1L, 0, 32, 100.0, 0, 4096L
                        ),
                        new LocalVoxelShadowGpuResources.CapacityRecoveryCandidate(
                                5, 5L, 0, 16, 200.0, 0, 1024L
                        ),
                        new LocalVoxelShadowGpuResources.CapacityRecoveryCandidate(
                                6, 6L, 0, 32, 200.0, Integer.MAX_VALUE, 4096L
                        )
                );
        List<Long> orderedRecoveryIds = LocalVoxelShadowGpuResources
                .orderedCapacityRecoveryCandidates(recoveryCandidates, 4096L)
                .stream()
                .map(LocalVoxelShadowGpuResources.CapacityRecoveryCandidate::stableId)
                .toList();
        require(orderedRecoveryIds.equals(List.of(2L, 6L, -1L, 4L, 3L, 1L))
                        && LocalVoxelShadowGpuResources
                        .orderedCapacityRecoveryCandidates(recoveryCandidates, 8192L)
                        .isEmpty(),
                "L6 capacity-recovery cache changed the exact eviction priority or size filter");
        long oldOffset = 0x00000002_00000100L;
        LocalVoxelShadowGpuResources.packDescriptor(
                descriptors, 0,
                LocalVoxelShadowAtlasLayout.DESCRIPTOR_STATE_STALE_RETAINED,
                oldOffset, 16
        );
        require(descriptors.getInt(
                        LocalVoxelShadowAtlasLayout.DESCRIPTOR_STATE_OFFSET)
                        == LocalVoxelShadowAtlasLayout.DESCRIPTOR_STATE_STALE_RETAINED
                        && descriptors.getInt(
                        LocalVoxelShadowAtlasLayout.DESCRIPTOR_ATLAS_OFFSET_LO_OFFSET
                ) == 0x100
                        && descriptors.getInt(
                        LocalVoxelShadowAtlasLayout.DESCRIPTOR_ATLAS_OFFSET_HI_OFFSET
                ) == 2
                        && descriptors.getInt(
                        LocalVoxelShadowAtlasLayout.DESCRIPTOR_PAGE_EDGE_OFFSET
                ) == 16,
                "resolution replacement stopped retaining the old 64-bit atlas reference");

        AdvancedLight stable = new AdvancedLight(
                8L, 1L, LightSourceKind.BLOCK,
                4.0, 64.0, 0.0, 12.0f,
                1.0f, 0.8f, 0.5f, 1.0f, 10, true,
                ShadowEmitterFootprint.of(List.of(
                        new ShadowEmitterFootprint.Block(3, 64, 0),
                        new ShadowEmitterFootprint.Block(4, 64, 0)
                ))
        );
        require(LocalVoxelShadowGpuResources.CacheLightKey.of(stable).equals(
                        LocalVoxelShadowGpuResources.CacheLightKey.of(stable))
                        && LocalVoxelShadowGpuResources.desiredEdge(12.0f, 80.0, 16) == 16
                        && LocalVoxelShadowGpuResources.desiredEdge(12.0f, 77.0, 16) == 16
                        && LocalVoxelShadowGpuResources.desiredEdge(
                        12.0f, 28.5, 32) == 64
                        && LocalVoxelShadowGpuResources.desiredEdge(
                        12.0f, 28.64, 32) == 32
                        && LocalVoxelShadowGpuResources.replacementTargetStillUseful(
                        64, 32, 12.0f, 28.64)
                        && LocalVoxelShadowGpuResources.desiredEdge(
                        12.0f, 28.64, 64) == 64
                        && LocalVoxelShadowGpuResources.desiredEdge(
                        12.0f, 49.1, 64) == 32,
                "stable-id source or distance-transition guard band churned a resident page");
        LocalVoxelShadowGpuResources.CacheLightKey stableKey =
                LocalVoxelShadowGpuResources.CacheLightKey.of(stable);
        List<LocalVoxelShadowGpuResources.CacheLevelKey> retryLevels = List.of(
                new LocalVoxelShadowGpuResources.CacheLevelKey(0, 4, 64, 8)
        );
        LocalVoxelShadowGpuResources.BuildRequest failedRequest =
                new LocalVoxelShadowGpuResources.BuildRequest(
                        stableKey, 1L, 1L, 7L, 8, 64, 0, false, retryLevels
                );
        LocalVoxelShadowGpuResources.BuildRequest unrelatedMirrorRevision =
                new LocalVoxelShadowGpuResources.BuildRequest(
                        stableKey, 1L, 1L, 8L, 8, 64, 0, true, retryLevels
                );
        LocalVoxelShadowGpuResources.BuildRequest differentWork =
                new LocalVoxelShadowGpuResources.BuildRequest(
                        stableKey, 1L, 1L, 8L, 16, 64, 0, true, retryLevels
                );
        require(failedRequest.sameSemanticWork(unrelatedMirrorRevision)
                        && !failedRequest.sameSemanticWork(differentWork),
                "unrelated mirror revisions bypassed bounded L6 retry backoff");
        require(LocalVoxelShadowGpuResources.checkedFraction(0.0) == 0.0f
                        && LocalVoxelShadowGpuResources.checkedFraction(
                        Math.nextDown(1.0)) == Math.nextDown(1.0f),
                "valid near-boundary L6 coordinates were rejected by float quantization");
        expectIllegalArgument(() -> LocalVoxelShadowGpuResources.checkedFraction(1.0));

        LocalVoxelShadowGpuResources.PreparedFrame prepared =
                new LocalVoxelShadowGpuResources.PreparedFrame(
                        true, 5, 3, 41L,
                        15, 2, 3, 1, 4, 5,
                        10, 5, 10, 8, 3, 16384L, 1, 2, 2, 8192L,
                        3, 2, 1, true, 1, 12_288, 2, 0, 0, 1, 1, 0, 393_216L
                );
        require(prepared.descriptorLights() == 15
                        && prepared.readyLights() == 2
                        && prepared.staleLights() == 3
                        && prepared.approximateDirectLights() == 1
                        && prepared.buildingLights() == 4
                        && prepared.failClosedLights() == 5
                        && prepared.cacheCoveredLights() == 10
                        && prepared.coverageLimitedLights() == 5
                        && prepared.pendingBuilds() == 8
                        && prepared.pendingUploads() == 3
                        && prepared.pendingPayloadBytes() == 16384L
                        && prepared.capacityBlockedLights() == 1
                        && prepared.retryBackoffLights() == 2
                        && prepared.cacheUploads() == 2
                        && prepared.cacheUploadBytes() == 8192L
                        && prepared.dynamicCandidates() == 3
                        && prepared.dynamicSelected() == 2
                        && prepared.dynamicDropped() == 1
                        && prepared.heldAdmitted()
                        && prepared.dynamicDispatches() == 1
                        && prepared.dynamicReady() == 2
                        && prepared.dynamicFallback() == 0,
                "L6 prepared-frame telemetry lost a descriptor state");
        expectIllegalArgument(() -> new LocalVoxelShadowGpuResources.PreparedFrame(
                true, 5, 3, 41L,
                14, 2, 3, 1, 4, 5,
                10, 4, 10, 8, 3, 16384L, 1, 2, 2, 8192L,
                0, 0, 0, false, 0, 0, 0, 0, 0, 0, 0, 0, 0L
        ));
        expectIllegalArgument(() -> new LocalVoxelShadowGpuResources.PreparedFrame(
                true, 2, 3, 41L,
                15, 2, 3, 1, 4, 5,
                10, 5, 10, 8, 3, 16384L, 1, 2, 2, 8192L,
                0, 0, 0, false, 0, 0, 0, 0, 0, 0, 0, 0, 0L
        ));
        expectIllegalArgument(() -> new LocalVoxelShadowGpuResources.PreparedFrame(
                true, 5, 3, 41L,
                15, 2, 3, 1, 4, 5,
                10, 5, 10, 8, 3, 16384L, 1, 2, 2, -1L,
                0, 0, 0, false, 0, 0, 0, 0, 0, 0, 0, 0, 0L
        ));
        expectIllegalArgument(() -> new LocalVoxelShadowGpuResources.PreparedFrame(
                true, 5, 3, 41L,
                15, 2, 3, 1, 4, 5,
                10, 5, 10, 8, 3, 16384L, 1, 2, 2, 8192L,
                3, 2, 1, true, 1, 12_288, 2, 1, 0, 1, 1, 0, 393_216L
        ));
    }

    private static void testLocalShadowIndependentEntityProxyContract() {
        ByteBuffer params = ByteBuffer.allocateDirect(LocalVoxelShadowLayout.PARAMS_BYTES)
                .order(ByteOrder.nativeOrder());
        int proxySlotBytes = LocalVoxelShadowLayout.PROXY_PACKET_BYTES;
        ByteBuffer proxies = ByteBuffer.allocateDirect(proxySlotBytes)
                .order(ByteOrder.nativeOrder());
        ByteBuffer descriptors = ByteBuffer.allocateDirect(16 * 64)
                .order(ByteOrder.nativeOrder());

        LightWorldToken tokenA = new LightWorldToken(1L, "minecraft:overworld");
        LightWorldToken tokenB = new LightWorldToken(2L, "minecraft:the_nether");

        EntityShadowProxy proxy1 = new EntityShadowProxy(101L, 0.0, 1.0, 0.0, 0.5f, 1.0f, 0.5f);
        EntityShadowProxy proxy2 = new EntityShadowProxy(102L, 2.0, 1.0, 0.0, 0.5f, 1.0f, 0.5f);
        EntityShadowProxySnapshot proxySnapshot2 = new EntityShadowProxySnapshot(
                EntityShadowProxySnapshot.CURRENT_VERSION,
                tokenA,
                1L,
                List.of(proxy1, proxy2),
                2
        );
        EntityShadowProxySnapshot emptySnapshot = new EntityShadowProxySnapshot(
                EntityShadowProxySnapshot.CURRENT_VERSION,
                tokenA,
                1L,
                List.of(),
                0
        );
        EntityShadowProxySnapshot mismatchSnapshot = new EntityShadowProxySnapshot(
                EntityShadowProxySnapshot.CURRENT_VERSION,
                tokenB,
                1L,
                List.of(proxy1),
                1
        );

        FrameState frame = new FrameState(
                com.metallum.client.renderer.temporal.FrameContract.temporalProductionV1(),
                0L, 1L, 0L, 1L, 1L, 1L,
                RenderContractMode.METALLUM,
                LightingModel.ADVANCED,
                DisplayOutputMode.SDR,
                LightingPreset.BALANCED,
                RendererFeatureMask.NONE,
                MetalExecutorKind.METAL3,
                RendererGenerationConfig.CURRENT_FRAME_RESOURCE_CONTRACT_VERSION,
                FrameState.ResourceBytes.NONE,
                FrameState.AdvancedLightingWork.NONE,
                FrameState.Transforms.identity(),
                FrameState.Transforms.identity(),
                new FrameState.Extent(256, 144),
                new FrameState.Extent(256, 144),
                1.0, 1.0,
                FrameState.JitterOffset.ZERO,
                java.util.Set.of(),
                41L, 0,
                0.016, 0.1, 1000.0,
                new FrameState.CameraPosition(0.0, 64.0, 0.0),
                new FrameState.CameraPosition(0.0, 64.0, 0.0),
                0L, 0L,
                1.0, 1.0
        );
        LocalVoxelShadowGpuResources.CameraParts camera =
                LocalVoxelShadowGpuResources.cameraParts(frame.currentCameraPosition());

        List<AdvancedLight> maskLights = List.of(
                new AdvancedLight(
                        201L, 1L, LightSourceKind.BLOCK,
                        0.0, 1.0, 0.0, 4.0f,
                        1.0f, 1.0f, 1.0f, 1.0f, 1),
                new AdvancedLight(
                        101L, 1L, LightSourceKind.ENTITY,
                        0.0, 1.0, 0.0, 4.0f,
                        1.0f, 1.0f, 1.0f, 1.0f, 1),
                new AdvancedLight(
                        202L, 1L, LightSourceKind.BLOCK,
                        100.0, 1.0, 0.0, 2.0f,
                        1.0f, 1.0f, 1.0f, 1.0f, 1),
                new AdvancedLight(
                        203L, 1L, LightSourceKind.BLOCK,
                        3.5, 1.0, 0.0, 1.0f,
                        1.0f, 1.0f, 1.0f, 1.0f, 1)
        );
        LocalVoxelShadowGpuResources.packProxyMasks(
                proxies, maskLights, proxySnapshot2, 2,
                frame.currentCameraPosition()
        );
        int maskOffset = LocalVoxelShadowLayout.PROXY_MASKS_OFFSET_BYTES;
        require(proxies.getInt(maskOffset) == 0b11,
                "A nearby light must retain every intersecting proxy");
        require(proxies.getInt(maskOffset + 4) == 0b10,
                "A carried light must exclude all proxy primitives with its stable ID");
        require(proxies.getInt(maskOffset + 8) == 0,
                "A proxy outside the light sphere must be rejected conservatively");
        require(proxies.getInt(maskOffset + 12) == 0b10,
                "A sphere tangent to a proxy must remain a shadow candidate");
        expectIllegalArgument(() -> LocalVoxelShadowGpuResources.packProxyMasks(
                ByteBuffer.allocateDirect(LocalVoxelShadowLayout.PROXY_PACKET_BYTES - 1),
                maskLights, proxySnapshot2, 2, frame.currentCameraPosition()
        ));

        EntityShadowProxy distantProxy = new EntityShadowProxy(
                104L, 100.0, 1.0, 0.0, 0.5f, 1.0f, 0.5f);
        EntityShadowProxySnapshot distantSnapshot = new EntityShadowProxySnapshot(
                EntityShadowProxySnapshot.CURRENT_VERSION, tokenA, 2L, List.of(distantProxy), 1);
        LocalVoxelShadowGpuResources.packProxyMasks(
                proxies, List.of(maskLights.getFirst()), distantSnapshot, 1,
                frame.currentCameraPosition());
        require(proxies.getInt(maskOffset) == 0,
                "A new pack must use this snapshot's bounds, not retained scratch");

        EntityShadowProxy invalidProxy = new EntityShadowProxy(
                105L, Double.MAX_VALUE, 1.0, 0.0, 0.5f, 1.0f, 0.5f);
        EntityShadowProxySnapshot invalidSnapshot = new EntityShadowProxySnapshot(
                EntityShadowProxySnapshot.CURRENT_VERSION, tokenA, 3L, List.of(invalidProxy), 1);
        AdvancedLight ownInvalidLight = new AdvancedLight(
                105L, 1L, LightSourceKind.ENTITY, Double.MAX_VALUE, 1.0, 0.0, 4.0f,
                1.0f, 1.0f, 1.0f, 1.0f, 1);
        proxies.putInt(maskOffset, -1);
        proxies.putInt(maskOffset + 4, -1);
        expectIllegalArgument(() -> LocalVoxelShadowGpuResources.packProxyMasks(
                proxies, List.of(ownInvalidLight, maskLights.getFirst()), invalidSnapshot, 1,
                frame.currentCameraPosition()));
        require(proxies.getInt(maskOffset) == 0 && proxies.getInt(maskOffset + 4) == -1,
                "Owner exclusion must precede bounds validation and retain prior mask writes");

        VoxelWorldToken voxelWorldA = new VoxelWorldToken(1L, "minecraft:overworld");
        VoxelClipmapSnapshot.Level level0 = new VoxelClipmapSnapshot.Level(0, 1, 32, 0L, 0L, 0L, 1);
        VoxelClipmapSnapshot voxelSnapshot = new VoxelClipmapSnapshot(
                voxelWorldA,
                1L,
                List.of(level0)
        );

        // CASE A: voxelActive = true, proxySnapshot = 2 -> GPU params proxyCount = 2
        params.clear(); proxies.clear(); descriptors.clear();
        int countA = LocalVoxelShadowGpuResources.packFrameParameters(
                params, proxies, descriptors, frame, camera, tokenA, proxySnapshot2,
                true, voxelSnapshot, 4, 512, 32, 32, false
        );
        require(countA == 2, "CASE A packed count must be 2");
        require(params.getInt(VoxelShadowBindingAbi.PROXY_COUNT_OFFSET) == 2,
                "CASE A params proxyCount must be 2");
        require(params.getInt(VoxelShadowBindingAbi.ACTIVE_OFFSET) == 1,
                "CASE A params active must be 1");
        // CASE B: voxelActive = false, proxySnapshot = 2 -> GPU params proxyCount MUST STILL = 2
        params.clear(); proxies.clear(); descriptors.clear();
        int countB = LocalVoxelShadowGpuResources.packFrameParameters(
                params, proxies, descriptors, frame, camera, tokenA, proxySnapshot2,
                false, voxelSnapshot, 4, 512, 32, 32, false
        );
        require(countB == 2, "CASE B packed count must be 2");
        require(params.getInt(VoxelShadowBindingAbi.PROXY_COUNT_OFFSET) == 2,
                "CASE B params proxyCount must be 2 even when voxelActive is false");
        require(params.getInt(VoxelShadowBindingAbi.ACTIVE_OFFSET) == 1,
                "CASE B params active must be 1 to enable entity shadow evaluation");

        // CASE C: voxelActive = false, proxySnapshot empty -> proxyCount = 0
        params.clear(); proxies.clear(); descriptors.clear();
        int countC = LocalVoxelShadowGpuResources.packFrameParameters(
                params, proxies, descriptors, frame, camera, tokenA, emptySnapshot,
                false, voxelSnapshot, 4, 512, 32, 32, false
        );
        require(countC == 0, "CASE C packed count must be 0");
        require(params.getInt(VoxelShadowBindingAbi.PROXY_COUNT_OFFSET) == 0,
                "CASE C params proxyCount must be 0");

        // CASE D: voxelActive transition true -> false -> true -> entity proxy count stable
        int countD1 = LocalVoxelShadowGpuResources.packFrameParameters(
                params, proxies, descriptors, frame, camera, tokenA, proxySnapshot2,
                true, voxelSnapshot, 4, 512, 32, 32, false
        );
        require(countD1 == 2 && params.getInt(VoxelShadowBindingAbi.PROXY_COUNT_OFFSET) == 2,
                "CASE D1 failed");
        int countD2 = LocalVoxelShadowGpuResources.packFrameParameters(
                params, proxies, descriptors, frame, camera, tokenA, proxySnapshot2,
                false, voxelSnapshot, 4, 512, 32, 32, false
        );
        require(countD2 == 2 && params.getInt(VoxelShadowBindingAbi.PROXY_COUNT_OFFSET) == 2,
                "CASE D2 failed");
        int countD3 = LocalVoxelShadowGpuResources.packFrameParameters(
                params, proxies, descriptors, frame, camera, tokenA, proxySnapshot2,
                true, voxelSnapshot, 4, 512, 32, 32, false
        );
        require(countD3 == 2 && params.getInt(VoxelShadowBindingAbi.PROXY_COUNT_OFFSET) == 2,
                "CASE D3 failed");

        // CASE E: world token mismatch -> proxyCount = 0
        params.clear(); proxies.clear(); descriptors.clear();
        int countE = LocalVoxelShadowGpuResources.packFrameParameters(
                params, proxies, descriptors, frame, camera, tokenA, mismatchSnapshot,
                false, voxelSnapshot, 4, 512, 32, 32, false
        );
        require(countE == 0, "CASE E packed count must be 0 on world token mismatch");
        require(params.getInt(VoxelShadowBindingAbi.PROXY_COUNT_OFFSET) == 0,
                "CASE E params proxyCount must be 0 on world token mismatch");

        // CASE F: world unload (world = null) -> proxyCount = 0
        params.clear(); proxies.clear(); descriptors.clear();
        int countF = LocalVoxelShadowGpuResources.packFrameParameters(
                params, proxies, descriptors, frame, camera, null, proxySnapshot2,
                false, null, 4, 512, 32, 32, false
        );
        require(countF == 0, "CASE F packed count must be 0 on world unload");
        require(params.getInt(VoxelShadowBindingAbi.PROXY_COUNT_OFFSET) == 0,
                "CASE F params proxyCount must be 0 on world unload");
        require(params.getInt(VoxelShadowBindingAbi.ACTIVE_OFFSET) == 0,
                "CASE F params active must be 0 on world unload");
    }

    private static void testCanonicalShaderResourceLayout() {
        VulkanBindGroupLayout.Entry projection = new VulkanBindGroupLayout.Entry(
                VulkanBindGroupEntryType.UNIFORM_BUFFER, "Projection", null);
        VulkanBindGroupLayout.Entry transforms = new VulkanBindGroupLayout.Entry(
                VulkanBindGroupEntryType.UNIFORM_BUFFER, "DynamicTransforms", null);
        VulkanBindGroupLayout.Entry sampler = new VulkanBindGroupLayout.Entry(
                VulkanBindGroupEntryType.SAMPLED_IMAGE, "Sampler0", null);
        List<VulkanBindGroupLayout.Entry> legacy = new ArrayList<>(List.of(
                projection, transforms, sampler));
        List<VulkanBindGroupLayout.Entry> patched = new ArrayList<>(List.of(
                transforms, sampler, projection));

        MetalCrossShaderCompiler.canonicalizeLayoutEntries(legacy);
        MetalCrossShaderCompiler.canonicalizeLayoutEntries(patched);

        require(legacy.equals(patched),
                "shader variants retained reflection-order-dependent resource indices");
        require(legacy.equals(List.of(transforms, projection, sampler)),
                "canonical shader resource ordering changed");
        require(AdvancedDirectLightingShaderPatcher.isExternalShadowSampler("metallumSunShadow0")
                        && AdvancedDirectLightingShaderPatcher.isExternalShadowSampler("metallumSunShadow1")
                        && AdvancedDirectLightingShaderPatcher.isExternalShadowSampler("metallumSunShadow2")
                        && AdvancedDirectLightingShaderPatcher.isExternalShadowSampler("metallumCloudShadow")
                        && AdvancedDirectLightingShaderPatcher.isExternalShadowSampler("metallumPlanarReflection")
                        && AdvancedDirectLightingShaderPatcher.externalShadowSamplerCount() == 5,
                "external shadow/cloud/planar samplers not recognized");
        require(AdvancedDirectLightingShaderPatcher.externalShadowSamplerSlot("metallumCloudShadow")
                        == CloudShadowBindingAbi.TEXTURE_SLOT,
                "cloud shadow sampler slot mismatch");
        require(AdvancedDirectLightingShaderPatcher.externalShadowSamplerSlot("metallumPlanarReflection")
                        == com.metallum.client.lighting.shader.PlanarReflectionBindingAbi.TEXTURE_SLOT,
                "planar reflection sampler slot mismatch");
        require(!AdvancedDirectLightingShaderPatcher.isExternalShadowSampler("Sampler0")
                        && !AdvancedDirectLightingShaderPatcher.isExternalShadowSampler("DiffuseSampler"),
                "vanilla samplers must not be classified as external shadow samplers");
    }

    private static void testAdvancedLightingPerSubmitLatch() {
        MetalCapabilities capabilities = MetalCapabilities.of(
                MetalCapabilities.Feature.METAL3_BASE,
                MetalCapabilities.Feature.METALLUM_MATERIAL_CONTRACT,
                MetalCapabilities.Feature.ADVANCED_LIGHTING
        );
        RendererGenerationConfig advancedGeneration = new RendererGenerationConfig(
                RenderContractMode.METALLUM,
                LightingModel.ADVANCED,
                DisplayOutputMode.SDR,
                MetalExecutorKind.METAL3,
                capabilities,
                RendererGenerationConfig.CURRENT_FRAME_RESOURCE_CONTRACT_VERSION
        );
        long submitIndex = 41L;

        AdvancedLightingRuntime.reset();
        AdvancedLightingRuntime.configureRequested(true);
        AdvancedLightingRuntime.reportNativeAdmission(true, "");
        AdvancedLightingRuntime.reportShaderAdmission(true, "");
        AdvancedLightingRuntime.admitGeneration(true);
        boolean beforeFailure = MetalDevice.isAdvancedLightingWorldPassActive(
                advancedGeneration,
                true,
                true,
                submitIndex,
                submitIndex
        );
        HdrShaderFlavor firstFlavor = MetalCompiledRenderPipeline.selectMaterialWorldFlavor(
                beforeFailure,
                true
        );

        AdvancedLightingRuntime.reportRegistryAdmission(false, "synthetic mid-submit failure");
        require(!AdvancedLightingRuntime.isActive(),
                "synthetic mid-submit failure did not reject future Advanced frames");
        boolean afterFailure = MetalDevice.isAdvancedLightingWorldPassActive(
                advancedGeneration,
                true,
                true,
                submitIndex,
                submitIndex
        );
        HdrShaderFlavor secondFlavor = MetalCompiledRenderPipeline.selectMaterialWorldFlavor(
                afterFailure,
                true
        );
        HdrShaderFlavor reactiveFlavor = MetalCompiledRenderPipeline.selectMaterialWorldFlavor(
                afterFailure,
                true,
                true,
                true
        );

        require(beforeFailure && afterFailure
                        && firstFlavor == HdrShaderFlavor.METALLUM_ADVANCED
                        && secondFlavor == HdrShaderFlavor.METALLUM_ADVANCED
                        && reactiveFlavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE,
                "failClosed changed the Advanced shader flavor inside one submit");
        require(MetalCompiledRenderPipeline.selectMaterialWorldFlavor(
                        true, true, true, false
                ) == HdrShaderFlavor.METALLUM_ADVANCED
                        && MetalCompiledRenderPipeline.selectMaterialWorldFlavor(
                        true, true, false, true
                ) == HdrShaderFlavor.METALLUM_ADVANCED,
                "reactive flavor escaped its Temporal/variant availability gate");
        require(MetalCompiledRenderPipeline.selectMaterialWorldFlavor(
                        true, true, true, true, false, false, false
                ) == HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY,
                "ambient specialization did not select METALLUM_ADVANCED_AMBIENT_ONLY");
        require(MetalCompiledRenderPipeline.selectMaterialWorldFlavor(
                        true, true, true, true, true, true, true
                ) == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY,
                "ambient specialization did not select METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY");
        require(MetalCompiledRenderPipeline.selectMaterialWorldFlavor(
                        true, true, true, false, false, false, false
                ) == HdrShaderFlavor.METALLUM_ADVANCED,
                "missing ambient variant did not fail open to METALLUM_ADVANCED");
        require(MetalCompiledRenderPipeline.selectMaterialWorldFlavor(
                        true, true, false, true, false, false, false
                ) == HdrShaderFlavor.METALLUM_ADVANCED,
                "inactive ambient profile selected ambient-only flavor");
        require(!MetalDevice.isAdvancedLightingWorldPassActive(
                        advancedGeneration,
                        true,
                        true,
                        submitIndex,
                        submitIndex + 1L
                )
                        && MetalCompiledRenderPipeline.selectMaterialWorldFlavor(false, true)
                        == HdrShaderFlavor.METALLUM,
                "expired Advanced frame latch leaked into the next submit");
        AdvancedLightingRuntime.reset();
    }

    private static void testAdvancedLightingAdmissionLimits() {
        require(MetalDevice.advancedLightingAdmissionLimit(LightingPreset.PERFORMANCE)
                        == AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS
                        && MetalDevice.advancedLightingAdmissionLimit(LightingPreset.BALANCED)
                        == AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS
                        && MetalDevice.advancedLightingAdmissionLimit(LightingPreset.ULTRA)
                        == AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS,
                "Java retained candidate pool drifted from the preset/ABI contract");
        for (LightingPreset preset : LightingPreset.values()) {
            AdvancedLightingLayout.Budget budget = AdvancedLightingLayout.forGeneration(
                    preset,
                    1,
                    1
            );
            int expectedClusterCap = AdvancedLightingLayout.MAX_LIGHTS_PER_CLUSTER;
            require(budget.maxLights() == AdvancedLightingLayout.maxLightsForPreset(preset)
                            && budget.maxLights() == MetalDevice.advancedLightingAdmissionLimit(preset)
                            && budget.maxLightsPerCluster() == expectedClusterCap,
                    "Total candidate/per-cluster limits drifted for " + preset);
        }
    }

    private static void testAdvancedLightingWorkDeclaration() {
        FrameState.AdvancedLightingWork empty = MetalDevice.advancedLightingWork(0);
        require(empty.lightCount() == 0
                        && empty.passCount() == 3
                        && empty.encoderCount() == 2
                        && empty.psoCount() == 9
                        && empty.workQueueCount() == 2
                        && empty.dispatchCount() == 1
                        && empty.uploadBytes() == AdvancedLightingLayout.UPLOAD_HEADER_BYTES,
                "Empty Advanced frame does not describe upload, prepare and direct work");

        FrameState.AdvancedLightingWork populated = MetalDevice.advancedLightingWork(2);
        require(populated.lightCount() == 2
                        && populated.passCount() == 4
                        && populated.encoderCount() == 2
                        && populated.psoCount() == 9
                        && populated.workQueueCount() == 2
                        && populated.dispatchCount() == 6
                        && populated.uploadBytes() == AdvancedLightingLayout.UPLOAD_HEADER_BYTES
                        + 2L * AdvancedLightingLayout.GPU_LIGHT_STRIDE,
                "Populated Advanced frame does not describe the compact cluster pipeline");
        FrameState.AdvancedLightingWork shadowed = MetalDevice.advancedLightingWork(2, 3, true);
        require(shadowed.lightCount() == 2
                        && shadowed.passCount() == 7
                        && shadowed.encoderCount() == 11
                        && shadowed.psoCount() == 11
                        && shadowed.workQueueCount() == 2
                        && shadowed.dispatchCount() == 6
                        && shadowed.uploadBytes() == AdvancedLightingLayout.UPLOAD_HEADER_BYTES
                        + 2L * AdvancedLightingLayout.GPU_LIGHT_STRIDE
                        + com.metallum.client.renderer.SunShadowLayout.PARAMS_BYTES,
                "L6 frame does not declare static refresh/copy/dynamic shadow work");
        com.metallum.client.renderer.LocalVoxelShadowLayout.Budget localBudget =
                com.metallum.client.renderer.LocalVoxelShadowLayout.forPreset(
                        LightingPreset.BALANCED);
        FrameState.AdvancedLightingWork localShadowed = MetalDevice.advancedLightingWork(
                2, 3, true, localBudget);
        require(localShadowed.passCount() == shadowed.passCount() + 2
                        && localShadowed.encoderCount() == shadowed.encoderCount() + 2
                        && localShadowed.psoCount() == shadowed.psoCount() + 1
                        && localShadowed.workQueueCount() == 5
                        && localShadowed.dispatchCount() == shadowed.dispatchCount() + 1
                        && localShadowed.uploadBytes() == shadowed.uploadBytes()
                        + com.metallum.client.renderer.LocalVoxelShadowLayout.PARAMS_BYTES
                        + com.metallum.client.renderer.LocalVoxelShadowLayout.PROXY_SLOT_BYTES
                        + localBudget.shadowReferenceRingBytes()
                        / LocalVoxelShadowAtlasLayout.DESCRIPTOR_RING_SLOTS,
                "L6 local-shadow packet/proxy/reference work is not explicitly bounded");
        FrameState.AdvancedLightingWork voxel = MetalDevice.withVoxelWork(populated, 3, 4096L);
        require(voxel.lightCount() == 2
                        && voxel.passCount() == 6
                        && voxel.encoderCount() == 4
                        && voxel.psoCount() == 11
                        && voxel.workQueueCount() == 4
                        && voxel.dispatchCount() == 9
                        && voxel.uploadBytes() == populated.uploadBytes() + 4096L,
                "L5 frame does not describe its bounded upload and update work");
        expectIllegalArgument(() -> MetalDevice.advancedLightingWork(-1));
        expectIllegalArgument(() -> MetalDevice.advancedLightingWork(0, 1, true));
        expectIllegalArgument(() -> MetalDevice.withVoxelWork(populated, 0, 4096L));
    }

    private static void testVoxelFailureIsolationPolicy() {
        AdvancedLightingRuntime.reset();
        AdvancedLightingRuntime.configureRequested(true);
        AdvancedLightingRuntime.reportNativeAdmission(true, "");
        AdvancedLightingRuntime.reportShaderAdmission(true, "");
        AdvancedLightingRuntime.admitGeneration(true);

        require(MetalDevice.retainsL3L4AfterVoxelFailure(true, true)
                        && AdvancedLightingRuntime.isActive(),
                "An L5-only failure revoked the established L3/L4 admission");
        require(!MetalDevice.retainsL3L4AfterVoxelFailure(false, true)
                        && !MetalDevice.retainsL3L4AfterVoxelFailure(true, false),
                "L5 isolation masked a missing L3 or L4 native resource");
        require(!MetalDevice.hasUnacknowledgedVoxelNativeRejection(8L, 8L)
                        && MetalDevice.hasUnacknowledgedVoxelNativeRejection(8L, 9L),
                "A successful L5 queue rejected-delta was mistaken for an async GPU failure");
        expectIllegalArgument(() -> MetalDevice.hasUnacknowledgedVoxelNativeRejection(-1L, 0L));
        require(MetalDevice.isVoxelRetrySuppressed(12L, 4L, 12L, 4L)
                        && !MetalDevice.isVoxelRetrySuppressed(12L, 4L, 13L, 4L)
                        && !MetalDevice.isVoxelRetrySuppressed(12L, 4L, 12L, 5L)
                        && !MetalDevice.isVoxelRetrySuppressed(
                        Long.MIN_VALUE, Long.MIN_VALUE, 12L, 4L),
                "L5 retry latch was not scoped to exactly one renderer/lighting generation");
        AdvancedLightingRuntime.reset();
    }

    private static void testVoxelDebugChecksumScheduling() {
        long cadence = MetalDevice.VOXEL_DEBUG_CHECKSUM_CADENCE_FRAMES;
        require(MetalDevice.shouldScheduleVoxelDebugChecksum(
                        true, LightingModel.ADVANCED, true, true, false, false,
                        0L, Long.MIN_VALUE),
                "enabled L5 diagnostics did not schedule their first idle checksum");
        require(!MetalDevice.shouldScheduleVoxelDebugChecksum(
                        false, LightingModel.ADVANCED, true, true, false, false,
                        cadence, Long.MIN_VALUE)
                        && !MetalDevice.shouldScheduleVoxelDebugChecksum(
                        true, LightingModel.VANILLA, true, true, false, false,
                        cadence, Long.MIN_VALUE)
                        && !MetalDevice.shouldScheduleVoxelDebugChecksum(
                        true, LightingModel.ADVANCED, false, true, false, false,
                        cadence, Long.MIN_VALUE)
                        && !MetalDevice.shouldScheduleVoxelDebugChecksum(
                        true, LightingModel.ADVANCED, true, false, false, false,
                        cadence, Long.MIN_VALUE)
                        && !MetalDevice.shouldScheduleVoxelDebugChecksum(
                        true, LightingModel.ADVANCED, true, true, true, false,
                        cadence, Long.MIN_VALUE)
                        && !MetalDevice.shouldScheduleVoxelDebugChecksum(
                        true, LightingModel.ADVANCED, true, true, false, true,
                        cadence, Long.MIN_VALUE),
                "L5 diagnostics escaped their Advanced/healthy/idle isolation gate");
        require(!MetalDevice.shouldScheduleVoxelDebugChecksum(
                        true, LightingModel.ADVANCED, true, true, false, false,
                        cadence - 1L, 0L)
                        && MetalDevice.shouldScheduleVoxelDebugChecksum(
                        true, LightingModel.ADVANCED, true, true, false, false,
                        cadence, 0L),
                "L5 diagnostic checksum cadence is off by one frame");
        expectIllegalArgument(() -> MetalDevice.shouldScheduleVoxelDebugChecksum(
                true, LightingModel.ADVANCED, true, true, false, false,
                -1L, Long.MIN_VALUE
        ));
    }

    private static void testAutomaticMaterialContractAndCompatibilityOverride() {
        String key = "metallum.renderer.contract";
        String previous = System.getProperty(key);
        try {
            System.clearProperty(key);
            require(MetalDevice.requestedRenderContract() == RenderContractMode.METALLUM,
                    "normal startup did not automatically request the METALLUM contract");
            System.setProperty(key, "legacy");
            require(MetalDevice.requestedRenderContract() == RenderContractMode.LEGACY,
                    "hidden compatibility override did not force Legacy");
            System.setProperty(key, "unknown");
            require(MetalDevice.requestedRenderContract() == RenderContractMode.METALLUM,
                    "unknown compatibility override did not fail to the automatic contract");
        } finally {
            if (previous == null) {
                System.clearProperty(key);
            } else {
                System.setProperty(key, previous);
            }
        }
    }

    private static void testDestructionQueueDefersReentrantAdds() {
        MetalDestructionQueue queue = new MetalDestructionQueue(3);
        int[] executions = new int[2];
        queue.add(() -> {
            executions[0]++;
            queue.add(() -> executions[1]++);
        });

        queue.rotate();
        queue.rotate();
        require(executions[0] == 0, "destroy action ran before three rotations");
        queue.rotate();
        require(executions[0] == 1, "destroy action did not run after three rotations");
        require(executions[1] == 0, "reentrant destroy action ran in the same rotation");

        queue.rotate();
        queue.rotate();
        require(executions[1] == 0, "reentrant destroy action ran before its own delay");
        queue.rotate();
        require(executions[1] == 1, "reentrant destroy action did not preserve the queue delay");
        queue.close();
        require(executions[0] == 1 && executions[1] == 1, "destroy actions ran more than once");
    }

    private static void testDestructionQueueToleratesReentrantRotation() {
        MetalDestructionQueue queue = new MetalDestructionQueue(3);
        int[] executions = new int[2];
        queue.add(() -> {
            executions[0]++;
            queue.rotate();
            queue.add(() -> executions[1]++);
        });

        queue.rotate();
        queue.rotate();
        queue.rotate();
        require(executions[0] == 1 && executions[1] == 0, "reentrant rotation callback mismatch");
        queue.rotate();
        queue.rotate();
        require(executions[1] == 0, "reentrant rotation aliased two queue slots");
        queue.rotate();
        require(executions[1] == 1, "reentrant rotation lost the deferred action");
        queue.close();
    }

    private static void testDestructionQueueClose() {
        MetalDestructionQueue queue = new MetalDestructionQueue(3);
        int[] executions = new int[1];
        queue.add(() -> executions[0]++);
        queue.add(null);
        queue.close();
        require(executions[0] == 1, "close did not drain queued destruction exactly once");
    }

    private static void testDestructionQueueSpreadsBurst() {
        MetalDestructionQueue queue = new MetalDestructionQueue(3, 2);
        int[] executions = new int[1];
        for (int index = 0; index < 5; index++) {
            queue.add(() -> executions[0]++);
        }

        queue.rotate();
        queue.rotate();
        require(executions[0] == 0, "destruction burst ran before the GPU-safe delay");
        queue.rotate();
        require(executions[0] == 2, "destruction burst ignored the per-frame drain budget");
        queue.rotate();
        require(executions[0] == 4, "destruction backlog did not continue on the next frame");
        queue.close();
        require(executions[0] == 5, "close did not drain the remaining destruction backlog");
    }

    private static void testTextureAllocationFailure() {
        for (MemorySegment missing : new MemorySegment[]{null, MemorySegment.NULL}) {
            try {
                MetalGpuTexture.requireAllocation(missing, "scene", 3024, 1898);
                throw new AssertionError("Null Metal texture allocation was accepted");
            } catch (GpuOutOfMemoryException expected) {
                require(expected.getMessage().contains("scene") && expected.getMessage().contains("3024x1898"),
                        "Texture allocation failure lost the attempted target");
            }
        }
        MemorySegment handle = MemorySegment.ofAddress(0x51A7E0L);
        require(MetalGpuTexture.requireAllocation(handle, "fallback", 854, 480) == handle,
                "Successful fallback allocation changed the texture handle");
    }

    private static void testResourceRanges() {
        MetalCommandEncoder.checkBlitRegion(64, 8, 48, 6, 16, 2);
        MetalCommandEncoder.checkBlitRegion(64, 8, 64, 8, 0, 0);
        expectIllegalArgument(() -> MetalCommandEncoder.checkBlitRegion(64, 8, -1, 0, 16, 2));
        expectIllegalArgument(() -> MetalCommandEncoder.checkBlitRegion(64, 8, 0, -1, 16, 2));
        expectIllegalArgument(() -> MetalCommandEncoder.checkBlitRegion(64, 8, 0, 0, -1, -1));
        expectIllegalArgument(() -> MetalCommandEncoder.checkBlitRegion(64, 8, Integer.MAX_VALUE, 0, 16, 2));
        expectIllegalArgument(() -> MetalCommandEncoder.checkBlitRegion(64, 8, 48, 7, 16, 2));
        MetalCommandEncoder.checkBufferRange(128, 8, 120);
        MetalCommandEncoder.checkBufferRange(128, 128, 0);
        expectIllegalArgument(() -> MetalCommandEncoder.checkBufferRange(128, -1, 8));
        expectIllegalArgument(() -> MetalCommandEncoder.checkBufferRange(128, Long.MAX_VALUE, 8));
        expectIllegalArgument(() -> MetalCommandEncoder.checkBufferRange(128, 8, Long.MAX_VALUE));
        expectIllegalArgument(() -> MetalCommandEncoder.checkBufferRange(128, 8, 121));
        MetalGpuTexture.checkMipRange(4, 0, 4);
        MetalGpuTexture.checkMipRange(4, 3, 1);
        expectIllegalArgument(() -> MetalGpuTexture.checkMipRange(4, -1, 1));
        expectIllegalArgument(() -> MetalGpuTexture.checkMipRange(4, 0, -1));
        expectIllegalArgument(() -> MetalGpuTexture.checkMipRange(4, 1, 0));
        expectIllegalArgument(() -> MetalGpuTexture.checkMipRange(4, 1, Integer.MAX_VALUE));
        expectIllegalArgument(() -> MetalGpuTexture.checkMipRange(4, 3, 2));
        require(MetalGpuBuffer.checkedAllocationSize(1L, true) == 16L
                        && MetalGpuBuffer.checkedAllocationSize(16L, true) == 16L
                        && MetalGpuBuffer.checkedAllocationSize(Integer.MAX_VALUE, false) == 1L << 31,
                "Buffer alignment or private storage range changed");
        expectIllegalArgument(() -> MetalGpuBuffer.checkedAllocationSize(Integer.MAX_VALUE, true));
        expectIllegalArgument(() -> MetalGpuBuffer.checkedAllocationSize(Long.MAX_VALUE, false));
        expectIllegalArgument(() -> MetalGpuBuffer.checkedAllocationSize(-16L, false));
    }

    private static void testMultiDrawRanges() {
        var packed = java.nio.IntBuffer.allocate(16).position(4).limit(10);
        require(MetalRenderPass.checkedDrawStart(packed, 2, 3) == 4
                        && MetalRenderPass.checkedDrawStart(packed, 3, 2) == 4
                        && MetalRenderPass.checkedDrawStart(packed, 6, 1) == 4
                        && packed.position() == 4 && packed.limit() == 10,
                "Multi-draw ignored or changed the selected command range");
        expectIllegalArgument(() -> MetalRenderPass.checkedDrawStart(packed, -1, 1));
        expectIllegalArgument(() -> MetalRenderPass.checkedDrawStart(packed, 3, 3));
        expectIllegalArgument(() -> MetalRenderPass.checkedDrawStart(packed, Integer.MAX_VALUE, 2));
        var direct = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder());
        var swapped = ByteOrder.nativeOrder() == ByteOrder.BIG_ENDIAN ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN;
        require(!MetalRenderPass.nativeDrawParameters(packed)
                        && MetalRenderPass.nativeDrawParameters(direct.asIntBuffer().asReadOnlyBuffer())
                        && !MetalRenderPass.nativeDrawParameters(direct.order(swapped).asIntBuffer()),
                "Only direct native-order draw arrays can cross the Metal bridge");
        require(MetalRenderPass.requiredIndirectCommandBytes(2, 32L, 16) == 32L
                        && MetalRenderPass.requiredIndirectCommandBytes(0, 0L, 16) == 0L,
                "Indirect command length at an exact boundary");
        expectIllegalArgument(() -> MetalRenderPass.requiredIndirectCommandBytes(2, 31L, 16));
        expectIllegalArgument(() -> MetalRenderPass.requiredIndirectCommandBytes(Integer.MAX_VALUE, 32L, 16));
    }

    private static void testClosedBufferRetainsHandleUntilDeferredRelease() {
        MemorySegment handle = MemorySegment.ofAddress(0x51A7E0L);
        MetalGpuBuffer.NativeHandleState state = new MetalGpuBuffer.NativeHandleState(handle);

        require(state.requireForEncoding().address() == handle.address(),
                "live Metal buffer did not expose its native handle");
        require(state.beginClose() == handle && state.isClosed(),
                "logical close did not retain the handle for an already-recorded render pass");
        require(state.requireForEncoding().address() == handle.address(),
                "logical close invalidated the native handle before deferred destruction");
        require(state.beginClose() == null, "second logical close scheduled another native release");

        state.markReleased(handle);
        boolean releasedRejected = false;
        try {
            state.requireForEncoding();
        } catch (IllegalStateException expected) {
            releasedRejected = true;
        }
        require(releasedRejected, "physically released Metal buffer still exposed its native handle");
    }

    private static void testCpuVisibleSodiumIndirectResizeSlice() {
        int resizeBoundary = 512_000;
        int commandOffset = 511_520;
        int drawCount = 41;
        int commandStride = 20;
        int commandBytes = drawCount * commandStride;
        ByteBuffer expandedRing = ByteBuffer.allocateDirect(resizeBoundary * 2).order(ByteOrder.nativeOrder());
        expandedRing.putInt(commandOffset, 36);
        expandedRing.putInt(commandOffset + 4, 1);
        expandedRing.putInt(commandOffset + 8, 144);
        expandedRing.putInt(commandOffset + 12, -7);
        expandedRing.putInt(commandOffset + 16, 0);

        MemorySegment commands = MemorySegment.ofBuffer(expandedRing).asSlice(commandOffset, commandBytes);
        ValueLayout.OfInt nativeInt = ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.nativeOrder());
        require(commandOffset < resizeBoundary && commandOffset + commandBytes > resizeBoundary,
                "regression fixture no longer crosses Sodium's 512000-byte resize boundary");
        require(commands.byteSize() == commandBytes
                        && commands.get(nativeInt, 0) == 36
                        && commands.get(nativeInt, 4) == 1
                        && commands.get(nativeInt, 8) == 144
                        && commands.get(nativeInt, 12) == -7
                        && commands.get(nativeInt, 16) == 0,
                "CPU-visible indirect snapshot did not preserve the resized Sodium command slice");
        require(MetalRenderPass.requiredIndexedIndirectCommandBytes(drawCount, expandedRing.capacity())
                        == commandBytes,
                "Sodium indexed-indirect snapshot size changed");
        require(SodiumIndexedIndirectBatcher.preparedSnapshotMatches(
                        12L, 12L, 7L, 7L, commandBytes, commandBytes),
                "same-submit prepared Sodium snapshot was rejected");
        require(!SodiumIndexedIndirectBatcher.preparedSnapshotMatches(
                        11L, 12L, 7L, 7L, commandBytes, commandBytes),
                "stale-submit prepared Sodium snapshot was accepted");
        require(!SodiumIndexedIndirectBatcher.preparedSnapshotMatches(
                        12L, 12L, 6L, 7L, commandBytes, commandBytes),
                "stale render-invocation prepared Sodium snapshot was accepted");
        require(!SodiumIndexedIndirectBatcher.preparedSnapshotMatches(
                        12L, 12L, 7L, 7L, commandBytes - 1L, commandBytes),
                "undersized prepared Sodium snapshot was accepted");
        expectIllegalArgument(() -> MetalRenderPass.requiredIndexedIndirectCommandBytes(-1, commandBytes));
        expectIllegalArgument(() -> MetalRenderPass.requiredIndexedIndirectCommandBytes(
                drawCount,
                commandBytes - 1L
        ));
    }

    private static void testPreparedWaterBatch(GpuBufferSlice snapshot) {
        com.metallum.client.compat.sodium.SodiumIndexedIndirectBatchAccess batch =
                new com.metallum.client.compat.sodium.mixin.PreparedWaterBatchFixture();
        require(!batch.metallum$isPreparedWaterOnly(12, 7), "missing batch accepted as water");
        batch.metallum$setPreparedSnapshot(12, 7, 0, snapshot);
        batch.metallum$setPreparedWaterOnly(true);
        require(batch.metallum$isPreparedWaterOnly(12, 7), "water proof missing for current batch");
        require(!batch.metallum$isPreparedWaterOnly(11, 7)
                        && !batch.metallum$isPreparedWaterOnly(12, 6),
                "stale water batch accepted");
        require(batch.metallum$takePreparedSnapshot(12, 6) == null
                        && batch.metallum$isPreparedWaterOnly(12, 7),
                "other invocation consumed current water proof");
        batch.metallum$setPreparedSnapshot(12, 8, 0, snapshot);
        require(!batch.metallum$isPreparedWaterOnly(12, 8), "replacement reused old water proof");
        batch.metallum$setPreparedWaterOnly(true);
        require(batch.metallum$takePreparedSnapshot(12, 8) == snapshot
                        && !batch.metallum$isPreparedWaterOnly(12, 8),
                "consumed water proof remained live");
    }

    private static void testTexelViewCacheReuseAndInvalidation() {
        List<String> released = new ArrayList<>();
        MetalGpuBuffer.TexelViewCache<String> cache = new MetalGpuBuffer.TexelViewCache<>(2, released::add);
        MetalGpuBuffer.TexelViewKey firstKey = new MetalGpuBuffer.TexelViewKey(70L, 0L, 16L, 64L);
        int[] creations = new int[1];

        require(!cache.isInitialized(), "texel view cache allocated storage eagerly");
        cache.drain();
        require(!cache.isInitialized(), "draining an unused texel view cache allocated storage");
        MetalGpuBuffer.TexelViewKey failedKey = new MetalGpuBuffer.TexelViewKey(0L, 0L, 1L, 4L);
        require(cache.getOrCreate(failedKey, ignored -> null) == null, "failed texel view creation returned a value");
        require(!cache.isInitialized(), "failed texel view creation initialized cache storage");

        String first = cache.getOrCreate(firstKey, ignored -> "view-" + ++creations[0]);
        require(cache.isInitialized(), "successful texel view creation did not initialize cache storage");
        String reused = cache.getOrCreate(firstKey, ignored -> "view-" + ++creations[0]);
        String differentRange = cache.getOrCreate(
                new MetalGpuBuffer.TexelViewKey(70L, 64L, 16L, 64L),
                ignored -> "view-" + ++creations[0]
        );
        require(first == reused, "identical texel view keys did not reuse the cached view");
        require(!first.equals(differentRange), "different texel ranges reused the same cached view");
        require(creations[0] == 2 && cache.size() == 2, "texel view cache creation count mismatch");

        cache.drain();
        require(cache.size() == 0, "texel view cache did not clear after backing invalidation");
        require(!cache.isInitialized(), "backing invalidation retained texel view cache storage");
        require(released.size() == 2 && released.contains(first) && released.contains(differentRange),
                "backing invalidation did not release every cached texel view");

        String afterInvalidation = cache.getOrCreate(firstKey, ignored -> "view-" + ++creations[0]);
        require(!first.equals(afterInvalidation), "backing invalidation reused a stale texel view");
        require(creations[0] == 3, "texel view was not recreated for the new backing");

        require(cache.getOrCreate(failedKey, ignored -> null) == null, "failed texel view creation returned a value");
        require(cache.getOrCreate(failedKey, ignored -> "retry") != null,
                "failed texel view creation was cached instead of allowing a retry");

        MetalGpuBuffer.TexelViewKey overflowKey = new MetalGpuBuffer.TexelViewKey(70L, 128L, 16L, 64L);
        cache.getOrCreate(overflowKey, ignored -> "overflow");
        require(cache.size() == 2, "texel view cache exceeded its configured bound");
        require(released.contains(afterInvalidation), "least-recently-used texel view was not released on eviction");
    }

    private static void testFenceTimeoutRounding() {
        require(MetalFence.timeoutMillis(-1L) == 0L, "negative timeout must remain non-blocking");
        require(MetalFence.timeoutMillis(0L) == 0L, "zero timeout must remain non-blocking");
        require(MetalFence.timeoutMillis(1L) == 1L, "positive sub-millisecond timeout rounded down");
        require(MetalFence.timeoutMillis(999_999L) == 1L, "sub-millisecond timeout rounded incorrectly");
        require(MetalFence.timeoutMillis(1_000_000L) == 1L, "whole millisecond changed");
        require(MetalFence.timeoutMillis(1_000_001L) == 2L, "fractional millisecond did not round up");
        require(
                MetalFence.timeoutMillis(Long.MAX_VALUE) == 9_223_372_036_855L,
                "maximum timeout overflowed"
        );
    }

    private static void testPrivateGeometryHeapRouting() {
        int geometryUsage = com.mojang.blaze3d.buffers.GpuBuffer.USAGE_COPY_DST
                | com.mojang.blaze3d.buffers.GpuBuffer.USAGE_COPY_SRC
                | com.mojang.blaze3d.buffers.GpuBuffer.USAGE_VERTEX
                | com.mojang.blaze3d.buffers.GpuBuffer.USAGE_INDEX;
        require(!MetalGpuBuffer.staticGeometryHeapsEnabled(null)
                        && !MetalGpuBuffer.staticGeometryHeapsEnabled("")
                        && !MetalGpuBuffer.staticGeometryHeapsEnabled("0")
                        && MetalGpuBuffer.staticGeometryHeapsEnabled("1"),
                "static geometry heap opt-in parsing changed");
        require(!MetalGpuBuffer.shouldUsePrivateGeometryHeap(geometryUsage, false, false),
                "static geometry unexpectedly selected the private heap without opt-in");
        require(MetalGpuBuffer.shouldUsePrivateGeometryHeap(geometryUsage, false, true),
                "opted-in static geometry did not select the private heap");
        require(!MetalGpuBuffer.shouldUsePrivateGeometryHeap(geometryUsage, true, true),
                "initial-data allocation unexpectedly selected the private geometry heap");
        require(!MetalGpuBuffer.shouldUsePrivateGeometryHeap(
                        geometryUsage | com.mojang.blaze3d.buffers.GpuBuffer.USAGE_MAP_WRITE,
                        false,
                        true
                ),
                "broader buffer usage unexpectedly selected the private geometry heap");
        require(!MetalGpuBuffer.shouldUsePrivateGeometryHeap(
                        geometryUsage & ~com.mojang.blaze3d.buffers.GpuBuffer.USAGE_INDEX,
                        false,
                        true
                ),
                "non-geometry buffer usage unexpectedly selected the private heap");
    }

    private static void testGeometryBuffersUseTrackedHazards() {
        int geometryUsage = GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_INDEX;
        require(MetalGpuBuffer.isGeometryDrawBuffer(geometryUsage),
                "indexed geometry was not recognized as a draw resource");
        require(MetalGpuBuffer.toMtlResourceOptions(geometryUsage) == MTLResourceOptions.of(
                        MTLStorageMode.Private,
                        MTLHazardTrackingMode.Tracked
                ),
                "indexed geometry did not use Metal hazard tracking");

        int transientUsage = GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_UNIFORM;
        require(!MetalGpuBuffer.isGeometryDrawBuffer(transientUsage),
                "non-geometry dynamic buffer was classified as geometry");
        require(MetalGpuBuffer.toMtlResourceOptions(transientUsage) == MTLResourceOptions.of(
                        MTLStorageMode.Shared,
                        MTLHazardTrackingMode.Untracked
                ),
                "non-geometry dynamic buffer unexpectedly changed hazard mode");
    }

    private static void testEdrRefreshThrottle() {
        long interval = MetalSurface.EDR_REFRESH_INTERVAL_NANOS;
        require(MetalSurface.shouldRefreshEdrCapabilities(Long.MIN_VALUE, 5L),
                "initial EDR capability query was throttled");
        require(!MetalSurface.shouldRefreshEdrCapabilities(1_000L, 1_000L + interval - 1L),
                "EDR capability query ignored the refresh interval");
        require(MetalSurface.shouldRefreshEdrCapabilities(1_000L, 1_000L + interval),
                "EDR capability query did not run at the refresh boundary");
        require(MetalSurface.shouldRefreshEdrCapabilities(10_000L, 9_000L),
                "EDR capability query did not recover from a backwards clock sample");
    }

    private static void testWaterMaterialClockIsMonotonic() {
        double beforeLegacyWrap = 4095.95;
        double afterLegacyWrap = SunShadowGpuResources.advanceMaterialTimeSeconds(
                beforeLegacyWrap, 0.10);
        require(afterLegacyWrap > 4096.0 && afterLegacyWrap > beforeLegacyWrap,
                "water material clock wrapped at the legacy 4096-second boundary");
        require(SunShadowGpuResources.advanceMaterialTimeSeconds(afterLegacyWrap, 10.0)
                        == afterLegacyWrap + 0.25,
                "water material clock no longer bounds a single stalled-frame delta");
    }

    private static void testGpuTimingStageAbi() {
        MetalGpuTimingStage[] stages = {
                MetalGpuTimingStage.WORLD_OPAQUE,
                MetalGpuTimingStage.TRANSLUCENT,
                MetalGpuTimingStage.ENTITIES,
                MetalGpuTimingStage.HDR_EXTRACT,
                MetalGpuTimingStage.HISTOGRAM_EXPOSURE,
                MetalGpuTimingStage.BLOOM_HORIZONTAL,
                MetalGpuTimingStage.BLOOM_VERTICAL,
                MetalGpuTimingStage.HDR_RECONSTRUCTION,
                MetalGpuTimingStage.METAL_FX,
                MetalGpuTimingStage.UI_SEED,
                MetalGpuTimingStage.UI,
                MetalGpuTimingStage.PRESENT,
                MetalGpuTimingStage.ACTUAL_HDR_DISPLAY,
                MetalGpuTimingStage.LIGHT_UPLOAD_CLUSTER_BUILD,
                MetalGpuTimingStage.SUN_SHADOW,
                MetalGpuTimingStage.VOXEL_UPDATE,
                MetalGpuTimingStage.DYNAMIC_LOCAL_SHADOW,
                MetalGpuTimingStage.TEMPORAL_INPUTS,
                MetalGpuTimingStage.TEMPORAL_ENTITY_REPLAY,
                MetalGpuTimingStage.FRAME_INTERPOLATION,
                MetalGpuTimingStage.GI_INJECT,
                MetalGpuTimingStage.GI_TRANSPORT,
                MetalGpuTimingStage.WATER_REFLECTION_CAPTURE,
                MetalGpuTimingStage.WATER_REFLECTION_CLASSIFY,
                MetalGpuTimingStage.WATER_REFLECTION_HI_Z,
                MetalGpuTimingStage.WATER_REFLECTION_TRACE,
                MetalGpuTimingStage.REFLECTION_COMPACTION,
                MetalGpuTimingStage.REFLECTION_WORLD_FALLBACK,
                MetalGpuTimingStage.REFLECTION_OPAQUE_RESOLVE,
                MetalGpuTimingStage.WORLD_CUTOUT,
                MetalGpuTimingStage.GOD_RAY_LOCAL
        };
        require(stages.length == MetalGpuTimingStage.PROFILED_STAGE_COUNT,
                "GPU timing stage count does not match the append-only Java contract");
        for (int index = 0; index < stages.length; index++) {
            require(stages[index].nativeId() == index,
                    "GPU timing stage native ID mismatch at index " + index);
        }
        require(MetalGpuTimingStage.NONE.nativeId() == -1,
                "GPU timing NONE sentinel does not match the native ABI");
    }

    private static void testGpuTimingDetailGate() {
        require(!MetalGpuTiming.timingEnabled(null),
                "GPU timing report was enabled without its primary flag");
        require(!MetalGpuTiming.timingEnabled("0"),
                "GPU timing report ignored an explicit disabled value");
        require(MetalGpuTiming.timingEnabled("1"),
                "GPU timing report did not accept its primary flag");
        require(!MetalGpuTiming.detailEnabled(null, null),
                "GPU timing detail was enabled without timing flags");
        require(!MetalGpuTiming.detailEnabled("1", null),
                "production-equivalent GPU timing unexpectedly enabled stage markers");
        require(!MetalGpuTiming.detailEnabled(null, "1"),
                "GPU timing detail flag bypassed the primary timing gate");
        require(!MetalGpuTiming.detailEnabled("0", "1"),
                "disabled GPU timing unexpectedly enabled stage markers");
        require(MetalGpuTiming.detailEnabled("1", "1"),
                "explicit GPU timing detail did not enable stage markers");
    }

    private static void testResourceBindingPacketReuseAndValidation() {
        MetalResourceBindingPacket packet = new MetalResourceBindingPacket();
        MemorySegment storage = packet.storage();
        long storageAddress = storage.address();

        packet.addUniformBuffer(
                MemorySegment.ofAddress(0x1000L),
                16L,
                32L,
                128L,
                2,
                MetalResourceBindingPacket.STAGE_VERTEX
        );
        packet.addTextureSampler(
                MemorySegment.ofAddress(0x2000L),
                MemorySegment.ofAddress(0x3000L),
                4,
                MetalResourceBindingPacket.STAGE_FRAGMENT
        );
        packet.addTexelTexture(
                MemorySegment.ofAddress(0x4000L),
                7,
                MetalResourceBindingPacket.STAGE_ALL
        );
        MemorySegment encoded = packet.finish();
        require(encoded.address() == storageAddress,
                "resource binding packet replaced its fixed native storage");
        require(encoded.get(ValueLayout.JAVA_INT, MetalResourceBindingPacket.HEADER_VERSION)
                        == MetalResourceBindingPacket.CURRENT_VERSION,
                "resource binding packet version mismatch");
        require(encoded.get(ValueLayout.JAVA_INT, MetalResourceBindingPacket.HEADER_BYTE_SIZE)
                        == MetalResourceBindingPacket.HEADER_BYTES + 3 * MetalResourceBindingPacket.RECORD_BYTES,
                "resource binding packet byte size mismatch");
        require(encoded.get(ValueLayout.JAVA_LONG, MetalResourceBindingPacket.HEADER_CAPABILITIES)
                        == MetalResourceBindingPacket.SUPPORTED_CAPABILITIES,
                "resource binding packet capability mask mismatch");
        require(encoded.get(ValueLayout.JAVA_INT, MetalResourceBindingPacket.HEADER_COUNT) == 3,
                "resource binding packet record count mismatch");
        long firstRecord = MetalResourceBindingPacket.HEADER_BYTES;
        require(encoded.get(ValueLayout.JAVA_INT, firstRecord + MetalResourceBindingPacket.RECORD_TYPE)
                        == MetalResourceBindingPacket.TYPE_UNIFORM_BUFFER,
                "resource binding packet encoded the wrong first record type");
        require(encoded.get(ValueLayout.JAVA_LONG, firstRecord + MetalResourceBindingPacket.RECORD_OFFSET) == 16L
                        && encoded.get(ValueLayout.JAVA_LONG,
                        firstRecord + MetalResourceBindingPacket.RECORD_LENGTH) == 32L,
                "resource binding packet encoded the wrong uniform range");

        packet.reset();
        packet.addTexelTexture(
                MemorySegment.ofAddress(0x5000L),
                1,
                MetalResourceBindingPacket.STAGE_FRAGMENT
        );
        require(packet.finish().address() == storageAddress && packet.count() == 1,
                "resource binding packet did not reuse storage after reset");
        require(packet.requiredCapabilities() == MetalResourceBindingPacket.CAPABILITY_TEXEL_TEXTURE,
                "resource binding packet retained capabilities across reset");

        packet.reset();
        packet.addTexelTexture(
                MemorySegment.ofAddress(0x6000L),
                3,
                MetalResourceBindingPacket.STAGE_VERTEX
        );
        boolean duplicateRejected = false;
        try {
            packet.addUniformBuffer(
                    MemorySegment.ofAddress(0x7000L), 0L, 16L, 16L, 3,
                    MetalResourceBindingPacket.STAGE_VERTEX
            );
        } catch (IllegalArgumentException expected) {
            duplicateRejected = true;
        }
        require(duplicateRejected, "resource binding packet accepted a duplicate numeric binding");

        packet.reset();
        boolean rangeRejected = false;
        try {
            packet.addUniformBuffer(
                    MemorySegment.ofAddress(0x8000L), 12L, 8L, 16L, 0,
                    MetalResourceBindingPacket.STAGE_FRAGMENT
            );
        } catch (IllegalArgumentException expected) {
            rangeRejected = true;
        }
        require(rangeRejected, "resource binding packet accepted an out-of-bounds uniform range");

        packet.close();
        boolean closedRejected = false;
        try {
            packet.reset();
        } catch (IllegalStateException expected) {
            closedRejected = true;
        }
        require(closedRejected, "closed resource binding packet remained writable");
    }

    private static void testPipelineLocalBindingRemap() {
        Map<String, String> uniformValues = Map.of(
                "Projection", "projection-buffer",
                "Fog", "fog-buffer"
        );
        Map<String, String> samplerValues = Map.of("Sampler0", "texture-sampler");
        Object[] resourceSlots = new Object[Long.SIZE];
        List<MetalCompiledRenderPipeline.ResourceBinding> firstLayout = List.of(
                new MetalCompiledRenderPipeline.ResourceBinding(
                        MetalCompiledRenderPipeline.ResourceKind.UNIFORM_BUFFER,
                        "Projection", 4, MetalCompiledRenderPipeline.STAGE_VERTEX, null
                ),
                new MetalCompiledRenderPipeline.ResourceBinding(
                        MetalCompiledRenderPipeline.ResourceKind.SAMPLED_IMAGE,
                        "Sampler0", 1, MetalCompiledRenderPipeline.STAGE_FRAGMENT, null
                ),
                new MetalCompiledRenderPipeline.ResourceBinding(
                        MetalCompiledRenderPipeline.ResourceKind.TEXEL_BUFFER,
                        "Fog", 6, MetalCompiledRenderPipeline.STAGE_FRAGMENT, null
                )
        );
        MetalRenderPass.remapNamedBindings(uniformValues, samplerValues, firstLayout, resourceSlots);
        require("projection-buffer".equals(resourceSlots[4])
                        && "fog-buffer".equals(resourceSlots[6])
                        && "texture-sampler".equals(resourceSlots[1]),
                "initial pipeline-local resource remap failed");

        List<MetalCompiledRenderPipeline.ResourceBinding> secondLayout = List.of(
                new MetalCompiledRenderPipeline.ResourceBinding(
                        MetalCompiledRenderPipeline.ResourceKind.UNIFORM_BUFFER,
                        "Projection", 2, MetalCompiledRenderPipeline.STAGE_FRAGMENT, null
                ),
                new MetalCompiledRenderPipeline.ResourceBinding(
                        MetalCompiledRenderPipeline.ResourceKind.SAMPLED_IMAGE,
                        "Sampler0", 7, MetalCompiledRenderPipeline.STAGE_VERTEX, null
                ),
                new MetalCompiledRenderPipeline.ResourceBinding(
                        MetalCompiledRenderPipeline.ResourceKind.UNIFORM_BUFFER,
                        "Unbound", 4, MetalCompiledRenderPipeline.STAGE_VERTEX, null
                ),
                new MetalCompiledRenderPipeline.ResourceBinding(
                        MetalCompiledRenderPipeline.ResourceKind.SAMPLED_IMAGE,
                        "SamplerMissing", 1, MetalCompiledRenderPipeline.STAGE_FRAGMENT, null
                )
        );
        MetalRenderPass.remapNamedBindings(uniformValues, samplerValues, secondLayout, resourceSlots);
        require("projection-buffer".equals(resourceSlots[2])
                        && "texture-sampler".equals(resourceSlots[7]),
                "pipeline switch did not remap canonical named bindings");
        require(resourceSlots[4] == null && resourceSlots[1] == null,
                "pipeline switch retained stale values in reused binding IDs");
    }

    private static void testResourceBindingBatchSelector() {
        require(!MetalRenderPass.shouldBatchResourceBindings(0L),
                "empty resource state unexpectedly selected the batch path");
        require(!MetalRenderPass.shouldBatchResourceBindings(1L << 17),
                "single dirty resource did not preserve the direct FFM path");
        require(MetalRenderPass.shouldBatchResourceBindings((1L << 2) | (1L << 61)),
                "multiple dirty resources did not select the packet batch path");
    }

    private static void testSodiumLightLegacyPatchPacketAndFacadeValidation() {
        require(SodiumLightLegacyPatchBatch.encode(null)
                        == SodiumLightLegacyPatchBatch.Status.INVALID_ARGUMENT,
                "null Sodium light patch batch was accepted");
        require(SodiumLightLegacyPatchBatch.encode(List.of())
                        == SodiumLightLegacyPatchBatch.Status.EMPTY,
                "empty Sodium light patch batch did not remain a no-op");
        require(SodiumLightLegacyPatchBatch.encode(List.of(
                        new SodiumLightLegacyPatchBatch.Patch(null, null, 0L, 1L)
                )) == SodiumLightLegacyPatchBatch.Status.INVALID_ARGUMENT,
                "null Sodium light patch buffers were accepted");

        GpuBuffer foreignBuffer = new GpuBuffer(GpuBuffer.USAGE_VERTEX, 40L) {
            @Override
            public boolean isClosed() {
                return false;
            }

            @Override
            public void close() {
            }

            @Override
            public GpuBufferSlice.MappedView map(
                    final long offset,
                    final long length,
                    final boolean read,
                    final boolean write
            ) {
                throw new UnsupportedOperationException();
            }
        };
        testPreparedWaterBatch(new GpuBufferSlice(foreignBuffer, 0L, 20L));
        require(SodiumLightLegacyPatchBatch.encode(List.of(
                        new SodiumLightLegacyPatchBatch.Patch(foreignBuffer, foreignBuffer, 0L, 1L)
                )) == SodiumLightLegacyPatchBatch.Status.INVALID_BUFFER_TYPE,
                "non-Metal Sodium light patch buffer reached the native ABI");

        require(SodiumLightLegacyPatchBatch.packetBytes(0) == 0L
                        && SodiumLightLegacyPatchBatch.packetBytes(2) == 64L,
                "Sodium light patch packet size mismatch");
        boolean oversizedRejected = false;
        try {
            SodiumLightLegacyPatchBatch.packetBytes(SodiumLightLegacyPatchBatch.MAX_PATCHES + 1);
        } catch (IllegalArgumentException expected) {
            oversizedRejected = true;
        }
        require(oversizedRejected, "Sodium light patch packet exceeded its ABI record cap");

        ValueLayout.OfLong littleEndianLong = ValueLayout.JAVA_LONG_UNALIGNED
                .withOrder(ByteOrder.LITTLE_ENDIAN);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment packet = arena.allocate(64L, Long.BYTES);
            SodiumLightLegacyPatchBatch.writeRecord(
                    packet,
                    1,
                    MemorySegment.ofAddress(0x1111L),
                    MemorySegment.ofAddress(0x2222L),
                    7L,
                    13L
            );
            require(packet.get(littleEndianLong, 32L) == 0x1111L
                            && packet.get(littleEndianLong, 40L) == 0x2222L
                            && packet.get(littleEndianLong, 48L) == 7L
                            && packet.get(littleEndianLong, 56L) == 13L,
                    "Sodium light patch record layout drifted from the native ABI");
        }

        for (int code = -9; code <= 1; code++) {
            require(SodiumLightLegacyPatchBatch.Status.fromNative(code).nativeCode() == code,
                    "Sodium light patch native status mapping mismatch for " + code);
        }
        require(SodiumLightLegacyPatchBatch.Status.fromNative(-1000)
                        == SodiumLightLegacyPatchBatch.Status.UNKNOWN_NATIVE_FAILURE,
                "unknown Sodium light patch native status was treated as success");
    }

    private static void testJavaWorkloadTelemetryGateAndReset() {
        require(MetalGpuTiming.createJavaWorkloadTelemetry(false) == null,
                "disabled GPU timing allocated a Java workload accumulator");
        MetalJavaWorkloadTelemetry telemetry = MetalGpuTiming.createJavaWorkloadTelemetry(true);
        require(telemetry != null, "enabled GPU timing did not allocate a Java workload accumulator");

        telemetry.recordCpuToShared(9L);
        telemetry.recordCpuToShared(7L);
        telemetry.recordCpuTransientRequested(11L);
        telemetry.recordCpuTransientRequested(5L);
        telemetry.recordCpuTransientReserved(32L);
        telemetry.recordGpuTransientRequested(20L);
        telemetry.recordGpuTransientRequested(12L);
        telemetry.recordGpuTransientReserved(64L);

        MetalJavaWorkloadTelemetry.Snapshot snapshot = telemetry.snapshot();
        require(snapshot.cpuToSharedBytes() == 16L && snapshot.cpuToSharedOperations() == 2L,
                "known CPU-to-shared copies were not counted exactly");
        require(snapshot.cpuTransientRequestedBytes() == 16L
                        && snapshot.cpuTransientReservedBytes() == 32L,
                "CPU transient requested/reserved accounting mismatch");
        require(snapshot.gpuTransientRequestedBytes() == 32L
                        && snapshot.gpuTransientReservedBytes() == 64L,
                "GPU transient requested/reserved accounting mismatch");

        telemetry.reset();
        MetalJavaWorkloadTelemetry.Snapshot reset = telemetry.snapshot();
        require(reset.cpuToSharedBytes() == 0L
                        && reset.cpuToSharedOperations() == 0L
                        && reset.cpuTransientRequestedBytes() == 0L
                        && reset.cpuTransientReservedBytes() == 0L
                        && reset.gpuTransientRequestedBytes() == 0L
                        && reset.gpuTransientReservedBytes() == 0L,
                "Java workload accumulator did not reset at the submit boundary");
    }

    private static void testJavaWorkloadTelemetryDoesNotInferMappedWrites() {
        MetalJavaWorkloadTelemetry telemetry = new MetalJavaWorkloadTelemetry();
        telemetry.recordGpuTransientRequested(24L);
        telemetry.recordGpuTransientReserved(64L);

        MetalJavaWorkloadTelemetry.Snapshot snapshot = telemetry.snapshot();
        require(snapshot.cpuToSharedBytes() == 0L && snapshot.cpuToSharedOperations() == 0L,
                "mapped reservation was incorrectly reported as an observed CPU write");
        require(snapshot.gpuTransientRequestedBytes() == 24L
                        && snapshot.gpuTransientReservedBytes() == 64L,
                "mapped reservation was not retained as transient allocator pressure");
    }

    private static void testPendingUiSeedConsumeOnceLifecycle() {
        MetalCommandEncoder.PendingUiSeedState<Object> pending =
                new MetalCommandEncoder.PendingUiSeedState<>();
        Object exactDestination = new Object();
        Object mismatchedDestination = new Object();

        pending.arm(exactDestination);
        require(pending.isPending() && pending.peek() == exactDestination,
                "deferred UI seed did not arm");
        require(!pending.consume(mismatchedDestination) && pending.isPending(),
                "mismatched render target consumed the deferred UI seed");
        require(pending.consume(exactDestination) && !pending.isPending(),
                "exact render target did not consume the deferred UI seed");
        require(!pending.consume(exactDestination),
                "deferred UI seed was consumed more than once");

        pending.arm(exactDestination);
        boolean rejectedRearm = false;
        try {
            pending.arm(mismatchedDestination);
        } catch (IllegalStateException expected) {
            rejectedRearm = true;
        }
        require(rejectedRearm && pending.peek() == exactDestination,
                "pending UI seed re-arm replaced unresolved state");
        require(pending.consume(exactDestination) && !pending.isPending(),
                "submit/read materialization did not resolve pending state exactly once");

        require(MetalCommandEncoder.canFusePendingUiSeed(
                        true, true, 3024, 1964, 3024, 1964,
                        false, false, 7L, 7L
                ), "exact pending UI destination was not eligible for fusion");
        require(!MetalCommandEncoder.canFusePendingUiSeed(
                        false, true, 3024, 1964, 3024, 1964,
                        false, false, 7L, 7L
                ), "mismatched UI destination was eligible for fusion");
        require(!MetalCommandEncoder.canFusePendingUiSeed(
                        true, true, 3024, 1964, 3024, 1964,
                        false, false, 7L, 8L
                ), "stale-submit UI seed was eligible for fusion");
        require(!MetalCommandEncoder.canFusePendingUiSeed(
                        true, true, 3024, 1964, 3024, 1964,
                        true, false, 7L, 7L
                ), "explicit color clear was incorrectly fused after the UI seed");
        require(!MetalCommandEncoder.canFusePendingUiSeed(
                        true, true, 3024, 1964, 3024, 1964,
                        false, true, 7L, 7L
                ), "semantic MRT pass was incorrectly fused with the UI seed");
    }

    private static void testHdrSceneColorRouting() {
        require(!MetalDevice.isHdrSceneColorConsumable(
                        MetalDevice.HdrSceneColorState.PENDING_REDIRECT,
                        true, true, true, true, false, true
                ), "pending GUI redirect exposed the live HDR scene to presentation");
        require(!MetalDevice.isHdrSceneColorConsumable(
                        MetalDevice.HdrSceneColorState.DIRECT_SAFE,
                        false, true, true, true, false, true
                ), "title/loading backdrop was exposed as an HDR world scene");
        require(MetalDevice.isHdrSceneColorConsumable(
                        MetalDevice.HdrSceneColorState.DIRECT_SAFE,
                        true, true, true, true, false, true
                ), "confirmed GUI redirect did not expose the untouched live HDR scene");
        require(!MetalDevice.isHdrSceneColorConsumable(
                        MetalDevice.HdrSceneColorState.DIRECT_SAFE,
                        true, true, true, false, false, true
                ), "a different presented texture consumed the live HDR scene");
        require(!MetalDevice.isHdrSceneColorConsumable(
                        MetalDevice.HdrSceneColorState.DIRECT_SAFE,
                        true, true, true, true, true, true
                ), "a closed live HDR scene remained consumable");
        require(!MetalDevice.isHdrSceneColorConsumable(
                        MetalDevice.HdrSceneColorState.DIRECT_SAFE,
                        true, true, true, true, false, false
                ), "disabled spatial scaling retained a spatial direct scene");
        require(MetalDevice.isHdrSceneColorConsumable(
                        MetalDevice.HdrSceneColorState.SNAPSHOT,
                        true, true, false, false, false, true
                ), "materialized HDR snapshot was not consumable");
        require(!MetalDevice.isHdrSceneColorConsumable(
                        MetalDevice.HdrSceneColorState.SNAPSHOT,
                        true, false, false, false, false, true
                ), "missing HDR snapshot handle was accepted");
    }

    private static void testWorldSceneCaptureGate() {
        require(MetalHdrFrame.shouldCaptureWorldScene(true, true, true),
                "a rendered world frame was excluded from HDR scene capture");
        require(!MetalHdrFrame.shouldCaptureWorldScene(false, true, true),
                "loading frame was published as an HDR world scene");
        require(!MetalHdrFrame.shouldCaptureWorldScene(true, false, true),
                "non-advancing frame was published as an HDR world scene");
        require(!MetalHdrFrame.shouldCaptureWorldScene(true, true, false),
                "title frame was published as an HDR world scene");
        require(MetalDevice.shouldRouteScene(true, false, false, true),
                "Enhanced output lost its explicit scene-routing path");
        require(MetalDevice.shouldRouteScene(false, true, true, false),
                "Actual lighting lost scene routing for a rendered world");
        require(!MetalDevice.shouldRouteScene(false, true, false, false),
                "Actual SDR routed a title/loading frame through the world scene path");
        require(MetalDevice.shouldRouteScene(false, true, false, true),
                "Actual EDR title/loading frame lost its required SDR UI target");
        require(!MetalDevice.shouldRouteScene(false, false, true, false),
                "Legacy SDR unexpectedly enabled scene routing");
    }

    private static void testTrackedUiTextureAllocationScope() {
        require(!MetalDevice.shouldTrackTextureHazards(0),
                "ordinary Metal textures unexpectedly enabled implicit hazard tracking");
        require(MetalDevice.shouldTrackTextureHazards(1),
                "reused SDR UI attachments did not enable cross-submit hazard tracking");
        require(MetalDevice.shouldTrackTextureHazards(2),
                "nested tracked texture allocation scope lost its tracking contract");
    }

    private static void testMaterialWorldPassGate() {
        require(MetalDevice.capturedFrameSourceEncoding(
                        true, HdrSourceEncoding.LINEAR, true
                ) == HdrSourceEncoding.LINEAR.nativeValue(),
                "world material frame lost its linear FP16 source contract");
        require(MetalDevice.capturedFrameSourceEncoding(
                        false, HdrSourceEncoding.LINEAR, true
                ) == HdrSourceEncoding.EXTENDED_SRGB.nativeValue(),
                "FP16 title panorama retained the material linear contract");
        require(MetalDevice.capturedFrameSourceEncoding(
                        false, HdrSourceEncoding.LINEAR, false
                ) == HdrSourceEncoding.SRGB.nativeValue(),
                "RGBA8 title panorama retained the material linear contract");
    }

    private static void testMojangLogoFp16BlendCompatibility() {
        var mojangLogo = RenderPipelines.MOJANG_LOGO;
        var vanillaBlend = mojangLogo.getColorTargetState().blendFunction().orElseThrow();
        require(vanillaBlend.color().sourceFactor() == BlendFactor.SRC_ALPHA
                        && vanillaBlend.color().destFactor() == BlendFactor.ONE
                        && vanillaBlend.alpha().sourceFactor() == BlendFactor.SRC_ALPHA
                        && vanillaBlend.alpha().destFactor() == BlendFactor.ONE,
                "vanilla Mojang logo blend contract changed");
        var fp16Blend = MetalCompiledRenderPipeline.resolveBlendFunctionForAttachment(
                        mojangLogo.getLocation(), MTLPixelFormat.RGBA16Float, vanillaBlend
                );
        require(fp16Blend.equals(BlendFunction.TRANSLUCENT),
                "FP16 Mojang logo retained clamp-dependent additive blending");
        require(fp16Blend.alpha().sourceFactor() == BlendFactor.ONE
                        && fp16Blend.alpha().destFactor() == BlendFactor.ONE_MINUS_SRC_ALPHA,
                "FP16 Mojang logo retained over-range additive alpha");
        require(MetalCompiledRenderPipeline.resolveBlendFunctionForAttachment(
                        mojangLogo.getLocation(), MTLPixelFormat.RGBA8Unorm, vanillaBlend
                ).equals(BlendFunction.LIGHTNING),
                "RGBA8 Mojang logo lost its vanilla blend function");
        require(MetalCompiledRenderPipeline.resolveBlendFunctionForAttachment(
                        RenderPipelines.LIGHTNING.getLocation(),
                        MTLPixelFormat.RGBA16Float,
                        BlendFunction.LIGHTNING
                ).equals(BlendFunction.LIGHTNING),
                "unrelated FP16 additive pipeline was rewritten");
    }

    private static void testSignedMetalLinesCoverageContract() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var lines=RenderPipelines.LINES;
        require(lines.getLocation().toString().equals("minecraft:pipeline/lines"),
                "only the exact vanilla world lines pipeline is preseeded");
        require(lines.getColorTargetState().blendFunction().isPresent(),
                "vanilla lines must remain recognized as a blended writer");
        require(SurfaceMaterialPolicy.forBlock(
                        net.minecraft.world.level.block.Blocks.IRON_BLOCK.defaultBlockState()).kind()
                        ==SurfaceMaterialPolicy.Kind.METAL,
                "controlled receiver block must remain a neutral intrinsic metal");
        require(SignedMetalLabOutputs.requiresZeroOnly(lines),
                "blended vanilla lines must use the conservative zero-only producer");
        java.util.Set<com.mojang.blaze3d.pipeline.RenderPipeline> seeded=new java.util.LinkedHashSet<>();
        require(SignedMetalLabGameProbe.seedKnownCoverage(seeded)
                        &&seeded.size()==1&&seeded.contains(lines),
                "preflight inventory must add only the exact lines pipeline");
        String source="layout(location=0) out vec4 fragColor;\nvoid main() { fragColor=vec4(0.2,0.4,0.8,0.5); }\n";
        String covered=SignedMetalLabShader.coveringZero(source);
        int wrapper=covered.lastIndexOf("void main() {");
        require(wrapper>=0&&covered.contains("metallumMetalDelta=vec4(0.0)")
                        &&covered.contains("metallumMetalGuide="+SignedMetalLabOutputs.UNKNOWN_GUIDE+"u;")
                        &&covered.contains("metallumMetalOriginalMain() { fragColor=vec4(0.2,0.4,0.8,0.5); }")
                        &&wrapper<covered.indexOf("metallumMetalOriginalMain();",wrapper),
                "zero-only wrapper must mark the pixel unknown before calling the unchanged color main");
        require(SignedMetalLabOutputs.guideIsUnknown(6)&&SignedMetalLabOutputs.guideIsUnknown(7)
                        &&!SignedMetalLabOutputs.guideIsUnknown(0)&&!SignedMetalLabOutputs.guideIsUnknown(5),
                "unknown guide sentinel must match the filter/consumer's low-three-bit rule");
    }

    private static void testL2GenerationResourceRouting() {
        require(MetalDevice.usesLegacyHdrSemanticAttachment(
                        RenderContractMode.LEGACY, DisplayOutputMode.HDR
                ), "Legacy HDR lost its semantic attachment");
        require(!MetalDevice.usesLegacyHdrSemanticAttachment(
                        RenderContractMode.METALLUM, DisplayOutputMode.HDR
                ), "METALLUM HDR retained the semantic attachment");
        require(!MetalDevice.usesLegacyHdrSemanticAttachment(
                        RenderContractMode.LEGACY, DisplayOutputMode.SDR
                ), "Legacy SDR created a semantic attachment");
        require(!MetalDevice.usesLegacyHdrSemanticAttachment(
                        RenderContractMode.METALLUM, DisplayOutputMode.SDR
                ), "METALLUM SDR created a semantic attachment");

        require(MetalDevice.usesLegacyHdrDepthSnapshot(RenderContractMode.LEGACY, true),
                "Legacy enhanced HDR lost its depth snapshot");
        require(!MetalDevice.usesLegacyHdrDepthSnapshot(RenderContractMode.METALLUM, true),
                "METALLUM HDR retained inferred-reconstruction depth work");
        require(!MetalDevice.usesLegacyHdrDepthSnapshot(RenderContractMode.LEGACY, false),
                "inactive Legacy enhancement created depth work");

        require(MetalCompiledRenderPipeline.selectLegacyGenerationFlavor(
                        HdrPipelinePolicy.Role.SCENE_RASTER,
                        false, true, false, false, true
                ) == HdrShaderFlavor.LEGACY,
                "Legacy SDR selected a semantic shader flavor");
        require(MetalCompiledRenderPipeline.selectLegacyGenerationFlavor(
                        HdrPipelinePolicy.Role.SCENE_RASTER,
                        true, true, false, true, true
                ) == HdrShaderFlavor.LEGACY_HDR_SEMANTIC,
                "Legacy HDR fallback did not select its isolated semantic flavor");
        require(MetalCompiledRenderPipeline.selectLegacyGenerationFlavor(
                        HdrPipelinePolicy.Role.SCENE_RASTER,
                        true, true, true, true, true
                ) == HdrShaderFlavor.SCENE_RASTER_LINEAR,
                "Legacy scene-linear HDR did not retain its semantic scene flavor");
        require(MetalCompiledRenderPipeline.selectLegacyGenerationFlavor(
                        HdrPipelinePolicy.Role.SCENE_RASTER,
                        true, false, true, true, true
                ) == HdrShaderFlavor.LEGACY,
                "display/UI attachment selected a Legacy HDR scene flavor");

        require(!MetalDevice.usesSemanticShaderFlavor(HdrShaderFlavor.LEGACY)
                        && !MetalDevice.usesSemanticShaderFlavor(HdrShaderFlavor.METALLUM)
                        && MetalDevice.usesSemanticShaderFlavor(
                        HdrShaderFlavor.LEGACY_HDR_SEMANTIC),
                "semantic patching escaped its Legacy HDR-only shader variants");
        require(SceneLinearClearColor.shouldDecode(false, true, true),
                "METALLUM SDR scene clear was not decoded to linear light");
        require(SceneLinearClearColor.shouldDecode(true, true, true),
                "METALLUM HDR scene clear was not decoded to linear light");
        require(!SceneLinearClearColor.shouldDecode(false, false, true),
                "display/UI clear was decoded as material scene color");

        require(MetalDevice.resolveMainSceneStorage(true, false)
                        == RendererGenerationPlanner.MaterialSceneStorage.FIXED_LINEAR_RGBA16F
                        && MetalDevice.resolveMainSceneStorage(false, true)
                        == RendererGenerationPlanner.MaterialSceneStorage.FIXED_LINEAR_RGBA16F
                        && MetalDevice.resolveMainSceneStorage(false, false)
                        == RendererGenerationPlanner.MaterialSceneStorage.FIXED_LINEAR_RGBA8,
                "MainTarget storage routing ignored a Legacy or METALLUM startup FP16 request");

        require(MetalDevice.resolveRendererOutputMode(HdrOutputMode.SDR)
                        == DisplayOutputMode.SDR
                        && MetalDevice.resolveRendererOutputMode(HdrOutputMode.EDR)
                        == DisplayOutputMode.HDR
                        && MetalDevice.resolveRendererOutputMode(HdrOutputMode.ENHANCED)
                        == DisplayOutputMode.HDR,
                "HDR scene-generation output was coupled to material admission");

        MetallumMaterialState.configure(true, false);
        require(MetalDevice.resolveAvailableHdrOutputMode(HdrOutputMode.EDR, false)
                        == HdrOutputMode.SDR
                        && MetalDevice.resolveAvailableHdrOutputMode(HdrOutputMode.ENHANCED, false)
                        == HdrOutputMode.SDR,
                "startup METALLUM RGBA8 routing admitted a live HDR output");
        MetallumMaterialState.configure(true, true);
        require(MetalDevice.resolveAvailableHdrOutputMode(HdrOutputMode.EDR, false)
                        == HdrOutputMode.EDR
                        && MetalDevice.resolveAvailableHdrOutputMode(HdrOutputMode.ENHANCED, false)
                        == HdrOutputMode.ENHANCED
                        && MetalDevice.resolveAvailableHdrOutputMode(HdrOutputMode.ENHANCED, true)
                        == HdrOutputMode.EDR,
                "startup METALLUM FP16 routing did not preserve independently safe output modes");
        MetallumMaterialState.reset();
    }

    private static void testL2AtomicMaterialFallback() {
        require(MetalCompiledRenderPipeline.shouldSuppressUnsupportedMaterialDraw(
                        true, true, false, HdrPipelinePolicy.Role.UNKNOWN,
                        false, true
                ), "unknown material scene pipeline was not suppressed");
        require(!MetalCompiledRenderPipeline.shouldSuppressUnsupportedMaterialDraw(
                        true, true, false, HdrPipelinePolicy.Role.SCENE_RASTER,
                        true, true
                ), "known material scene pipeline was suppressed");
        require(MetalCompiledRenderPipeline.shouldSuppressUnsupportedMaterialDraw(
                        true, true, false, HdrPipelinePolicy.Role.SCENE_RASTER,
                        false, false
                ), "failed lazy material variant was not suppressed");
        require(!MetalCompiledRenderPipeline.shouldSuppressUnsupportedMaterialDraw(
                        false, true, false, HdrPipelinePolicy.Role.UNKNOWN,
                        false, false
                ), "Legacy scene draw was suppressed");
        require(!MetalCompiledRenderPipeline.shouldSuppressUnsupportedMaterialDraw(
                        true, true, true, HdrPipelinePolicy.Role.UNKNOWN,
                        false, false
                ), "separate SDR UI/display draw was suppressed");
        require(!MetalCompiledRenderPipeline.shouldSuppressUnsupportedMaterialDraw(
                        true, false, false, HdrPipelinePolicy.Role.UNKNOWN,
                        false, false
                ), "non-scene data draw was suppressed");

        require(MetalCommandEncoder.shouldPresentRendererGeneration(
                        false, 7L, 7L, 11L, 11L
                ), "matching renderer generation was dropped");
        require(!MetalCommandEncoder.shouldPresentRendererGeneration(
                        true, 7L, 7L, 11L, 11L
                ), "explicitly invalidated renderer generation was presented");
        require(!MetalCommandEncoder.shouldPresentRendererGeneration(
                        false, 7L, 8L, 11L, 11L
                ), "stale renderer-generation ID was presented");
        require(!MetalCommandEncoder.shouldPresentRendererGeneration(
                        false, 7L, 7L, 11L, 12L
                ), "stale material-coverage epoch was presented");
        require(!MetalCommandEncoder.shouldPresentRendererGeneration(
                        false, Long.MIN_VALUE, 0L, Long.MIN_VALUE, 0L
                ), "unstamped command buffer was presented");

        require(!SceneLinearClearColor.shouldDecode(true, true, false, false),
                "Legacy SDR FP16 compatibility clear was decoded to linear");
        require(SceneLinearClearColor.shouldDecode(true, true, false, true),
                "resolved Legacy HDR scene-linear clear stayed gamma encoded");
    }

    private static void testFrameInterpolationTicketCommitBoundary() {
        java.util.List<String> order = new java.util.ArrayList<>();
        FrameInterpolationCommitBoundary.TicketBridge bridge = new FrameInterpolationCommitBoundary.TicketBridge() {
            @Override
            public FrameInterpolationCommitBoundary.Preparation prepare(
                    final MemorySegment commandBuffer,
                    final long rendererGeneration
            ) {
                order.add("prepare");
                return new FrameInterpolationCommitBoundary.Preparation(
                        FrameInterpolationCommitBoundary.Status.PREPARED, 71L
                );
            }

            @Override
            public FrameInterpolationCommitBoundary.Status publish(final long ticket) {
                order.add("publish:" + ticket);
                return FrameInterpolationCommitBoundary.Status.PREPARED;
            }

            @Override
            public FrameInterpolationCommitBoundary.Status cancel(final long ticket) {
                order.add("cancel:" + ticket);
                return FrameInterpolationCommitBoundary.Status.PREPARED;
            }
        };
        FrameInterpolationCommitBoundary boundary = new FrameInterpolationCommitBoundary(bridge);
        require(boundary.prepare(MemorySegment.NULL, 11L)
                        == FrameInterpolationCommitBoundary.Status.PREPARED,
                "FI ticket did not prepare");
        require(boundary.commit(() -> order.add("commit"))
                        == FrameInterpolationCommitBoundary.Status.PREPARED,
                "FI ticket did not publish after renderer commit");
        require(order.equals(java.util.List.of("prepare", "commit", "publish:71")),
                "FI ticket order must be prepare -> commit -> publish, got " + order);
        require(!boundary.hasPendingTicket(), "published FI ticket remained pending");

        order.clear();
        FrameInterpolationCommitBoundary failingBoundary = new FrameInterpolationCommitBoundary(bridge);
        failingBoundary.prepare(MemorySegment.NULL, 11L);
        expectIllegalState(() -> failingBoundary.commit(() -> {
            order.add("failed-commit");
            throw new IllegalStateException("injected commit failure");
        }));
        require(order.equals(java.util.List.of("prepare", "failed-commit", "cancel:71")),
                "failed renderer commit did not cancel its FI ticket: " + order);
        require(!failingBoundary.hasPendingTicket(), "failed-commit FI ticket remained pending");

        java.util.List<String> fallbackOrder = new java.util.ArrayList<>();
        FrameInterpolationCommitBoundary staleBoundary = new FrameInterpolationCommitBoundary(
                new FrameInterpolationCommitBoundary.TicketBridge() {
                    @Override
                    public FrameInterpolationCommitBoundary.Preparation prepare(
                            final MemorySegment commandBuffer,
                            final long rendererGeneration
                    ) {
                        fallbackOrder.add("prepare-stale");
                        return FrameInterpolationCommitBoundary.Preparation.bypass(
                                FrameInterpolationCommitBoundary.Status.BYPASS_GENERATION
                        );
                    }

                    @Override
                    public FrameInterpolationCommitBoundary.Status publish(final long ticket) {
                        throw new AssertionError("stale FI ticket must not publish");
                    }

                    @Override
                    public FrameInterpolationCommitBoundary.Status cancel(final long ticket) {
                        throw new AssertionError("stale FI ticket must not cancel");
                    }
                }
        );
        require(staleBoundary.prepare(MemorySegment.NULL, 12L)
                        == FrameInterpolationCommitBoundary.Status.BYPASS_GENERATION,
                "stale FI generation was not bypassed");
        staleBoundary.commit(() -> fallbackOrder.add("old-real-commit"));
        require(fallbackOrder.equals(java.util.List.of("prepare-stale", "old-real-commit")),
                "stale FI generation did not preserve the old real-frame fallback");

        order.clear();
        FrameInterpolationCommitBoundary shutdownBoundary = new FrameInterpolationCommitBoundary(bridge);
        shutdownBoundary.prepare(MemorySegment.NULL, 13L);
        shutdownBoundary.close();
        require(order.equals(java.util.List.of("prepare", "cancel:71"))
                        && !shutdownBoundary.hasPendingTicket(),
                "FI shutdown left a pending ticket behind");

        java.util.List<FrameInterpolationCommitBoundary.PreparationInput> productionInputs =
                new java.util.ArrayList<>();
        FrameInterpolationCommitBoundary productionBoundary = new FrameInterpolationCommitBoundary(
                new FrameInterpolationCommitBoundary.TicketBridge() {
                    @Override
                    public FrameInterpolationCommitBoundary.Preparation prepare(
                            final MemorySegment commandBuffer,
                            final long rendererGeneration
                    ) {
                        throw new AssertionError("production bridge lost its typed preparation input");
                    }

                    @Override
                    public FrameInterpolationCommitBoundary.Preparation prepare(
                            final FrameInterpolationCommitBoundary.PreparationInput input
                    ) {
                        productionInputs.add(input);
                        return new FrameInterpolationCommitBoundary.Preparation(
                                FrameInterpolationCommitBoundary.Status.PREPARED, 99L
                        );
                    }

                    @Override
                    public FrameInterpolationCommitBoundary.Status publish(final long ticket) {
                        return FrameInterpolationCommitBoundary.Status.PREPARED;
                    }

                    @Override
                    public FrameInterpolationCommitBoundary.Status cancel(final long ticket) {
                        return FrameInterpolationCommitBoundary.Status.PREPARED;
                    }
                }
        );
        FrameInterpolationCommitBoundary.PreparationInput productionInput =
                new FrameInterpolationCommitBoundary.PreparationInput(
                        MemorySegment.NULL,
                        14L,
                        MemorySegment.NULL,
                        MemorySegment.NULL,
                        MemorySegment.NULL,
                        MemorySegment.NULL,
                        MemorySegment.NULL,
                        MemorySegment.NULL,
                        false,
                        2,
                        2,
                        true,
                        false,
                        1.5f,
                        1.0f,
                        0.22f
                );
        require(productionBoundary.prepare(productionInput)
                        == FrameInterpolationCommitBoundary.Status.PREPARED,
                "production FI ticket did not prepare");
        productionBoundary.commit(() -> { });
        require(productionInputs.size() == 1
                        && productionInputs.getFirst().uiTexture().equals(MemorySegment.NULL)
                        && productionInputs.getFirst().outputMode() == 2
                        && productionInputs.getFirst().materialGenerationActive(),
                "production FI hand-off lost world/UI presentation parameters");
    }

    private static void testTextureBindingHolderUpdatesInPlace() {
        FakeTextureView firstView = new FakeTextureView();
        FakeTextureView secondView = new FakeTextureView();
        FakeSampler firstSampler = new FakeSampler();
        FakeSampler secondSampler = new FakeSampler();
        Map<String, MetalRenderPass.TextureViewAndSampler> bindings = new HashMap<>();
        MetalRenderPass.TextureViewAndSampler originalBinding = MetalRenderPass.updateTextureBinding(
                bindings, "Sampler0", firstView, firstSampler
        );

        MetalRenderPass.TextureViewAndSampler rebound = MetalRenderPass.updateTextureBinding(
                bindings, "Sampler0", secondView, secondSampler
        );

        require(rebound == originalBinding, "texture binding holder was replaced instead of updated");
        require(bindings.size() == 1 && bindings.get("Sampler0") == originalBinding,
                "texture binding map did not retain the original holder");
        require(rebound.textureView() == secondView, "texture binding holder retained the previous texture view");
        require(rebound.sampler() == secondSampler, "texture binding holder retained the previous sampler");
    }

    private static void testDynamicBackingPoolBoundsAndReuse() {
        List<String> released = new ArrayList<>();
        DynamicBackingPool<String> pool = new DynamicBackingPool<>(16L, 2, released::add);

        pool.offer("four-a", 4L);
        pool.offer("four-b", 4L);
        pool.offer("four-overflow", 4L);
        require(released.equals(List.of("four-overflow")), "per-size backing limit did not release overflow");
        require(pool.pooledEntries() == 2 && pool.pooledBytes() == 8L, "pooled backing accounting mismatch");

        require("four-b".equals(pool.take(4L)), "dynamic backing pool did not reuse the newest exact-size entry");
        require(pool.pooledEntries() == 1 && pool.pooledBytes() == 4L, "take did not update pool accounting");

        pool.offer("sixteen", 16L);
        require(released.contains("four-a"), "byte budget did not evict the least-recently-used bucket");
        require(pool.pooledEntries() == 1 && pool.pooledBytes() == 16L, "byte-bounded pool retained excess entries");

        pool.offer("oversized", 32L);
        require(released.contains("oversized"), "oversized backing was retained");
        pool.drain();
        require(released.contains("sixteen"), "drain did not release retained backing");
        require(pool.pooledEntries() == 0 && pool.pooledBytes() == 0L, "drain did not reset pool accounting");
    }

    private static void testPartialDynamicWritePreservation() {
        java.nio.ByteBuffer previous = java.nio.ByteBuffer.allocate(16);
        java.nio.ByteBuffer fresh = java.nio.ByteBuffer.allocate(16);
        for (int index = 0; index < 16; index++) {
            previous.put(index, (byte) index);
            fresh.put(index, (byte) -1);
        }

        MetalCommandEncoder.copyPreservedDynamicRanges(previous, fresh, 4L, 4, 16L);
        for (int index = 0; index < 16; index++) {
            byte expected = index >= 4 && index < 8 ? (byte) -1 : (byte) index;
            require(fresh.get(index) == expected, "partial dynamic write preserved the wrong byte at " + index);
        }

        java.nio.ByteBuffer fullWrite = java.nio.ByteBuffer.allocate(16);
        for (int index = 0; index < 16; index++) {
            fullWrite.put(index, (byte) -1);
        }
        MetalCommandEncoder.copyPreservedDynamicRanges(previous, fullWrite, 0L, 16, 16L);
        for (int index = 0; index < 16; index++) {
            require(fullWrite.get(index) == (byte) -1, "full dynamic write copied obsolete contents");
        }
    }

    private static final class FakeTextureView extends GpuTextureView {
        private FakeTextureView() {
            super(null, 0, 1);
        }

        @Override
        public void close() {
        }

        @Override
        public boolean isClosed() {
            return false;
        }
    }

    private static final class FakeSampler extends GpuSampler {
        @Override
        public AddressMode getAddressModeU() {
            return AddressMode.CLAMP_TO_EDGE;
        }

        @Override
        public AddressMode getAddressModeV() {
            return AddressMode.CLAMP_TO_EDGE;
        }

        @Override
        public FilterMode getMinFilter() {
            return FilterMode.NEAREST;
        }

        @Override
        public FilterMode getMagFilter() {
            return FilterMode.NEAREST;
        }

        @Override
        public int getMaxAnisotropy() {
            return 1;
        }

        @Override
        public OptionalDouble getMaxLod() {
            return OptionalDouble.empty();
        }

        @Override
        public void close() {
        }
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void expectIllegalArgument(final Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
    }

    private static void expectIllegalState(final Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected IllegalStateException");
        } catch (IllegalStateException expected) {
            // Expected.
        }
    }

    private static void expectIndexOutOfBounds(final Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected IndexOutOfBoundsException");
        } catch (IndexOutOfBoundsException expected) {
            // Expected.
        }
    }
}
