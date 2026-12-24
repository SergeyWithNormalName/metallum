package com.metallum.client.renderer;

import com.metallum.client.hdr.EdrCapabilities;
import com.metallum.client.metalfx.TemporalScalingMode;
import com.metallum.client.renderer.temporal.FrameContract;
import com.metallum.client.renderer.temporal.FrameState;
import com.metallum.client.renderer.temporal.FrameStatePacketRing;
import com.metallum.client.renderer.temporal.FrameStateTracker;
import com.metallum.client.renderer.temporal.JitterSequence;
import com.metallum.client.renderer.temporal.Matrix4;
import com.metallum.client.renderer.temporal.TemporalJitterProjection;
import com.metallum.client.renderer.temporal.TemporalResetEvents;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

/** Dependency-free L1 temporal contract and one-shot reset validation. */
public final class TemporalContractTests {
    private TemporalContractTests() {
    }

    public static void main(final String[] args) {
        testOneShotResetsAndPreviousPublication();
        testContinuousProjectionRetainsHistory();
        testDynamicTemporalScaleTransitions();
        testMixinDoesNotEmitFovProjectionReset();
        testDeterministicDisabledJitter();
        testPresetJitterPhaseCounts();
        testPresetTextureMipBias();
        testProjectionJitterConvention();
        testJitterPrecedesViewBobbing();
        testPublishedRasterProjectionRetainsPostTransform();
        testReusablePacketRing();
        testDiagnosticManifestIsolation();
        testTemporalCapabilityProfileAndProductionContract();
        System.out.println("L1 temporal contract validation passed");
    }

    private static void testOneShotResetsAndPreviousPublication() {
        FrameStateTracker tracker = new FrameStateTracker();
        FrameState first = tracker.publish(state(3L, 1L, 1L, 1280, 720, Matrix4.identity()), Set.of());
        require(first.historyResetReasons().equals(Set.of(FrameState.HistoryResetReason.FIRST_FRAME)),
                "first frame reset mismatch");
        require(first.previousTransforms().equals(first.currentTransforms())
                        && first.previousCameraPosition().equals(first.currentCameraPosition()),
                "first frame did not publish current as previous");

        FrameState steady = tracker.publish(state(4L, 1L, 1L, 1280, 720, Matrix4.identity()), Set.of());
        require(steady.historyResetReasons().isEmpty(), "first-frame reset leaked into the next frame");

        FrameState resized = tracker.publish(state(5L, 1L, 1L, 1600, 900, Matrix4.identity()), Set.of());
        require(resized.historyResetReasons().equals(Set.of(FrameState.HistoryResetReason.RESIZE)),
                "resize reset mismatch");
        FrameState afterResize = tracker.publish(state(6L, 1L, 1L, 1600, 900, Matrix4.identity()), Set.of());
        require(afterResize.historyResetReasons().isEmpty(), "resize reset was not one-shot");

        TemporalResetEvents.signal(FrameState.HistoryResetReason.TELEPORT);
        FrameState teleported = tracker.publish(
                state(7L, 1L, 1L, 1600, 900, Matrix4.identity()),
                TemporalResetEvents.consume()
        );
        require(teleported.historyResetReasons().equals(Set.of(FrameState.HistoryResetReason.TELEPORT)),
                "teleport reset mismatch");
        require(TemporalResetEvents.consume().isEmpty(), "teleport event was not atomically consumed");
        require(tracker.publish(state(8L, 1L, 1L, 1600, 900, Matrix4.identity()), Set.of())
                        .historyResetReasons().isEmpty(),
                "teleport reset leaked into the next frame");

        FrameState dimension = tracker.publish(state(9L, 1L, 2L, 1600, 900, Matrix4.identity()), Set.of());
        require(dimension.historyResetReasons().equals(Set.of(FrameState.HistoryResetReason.DIMENSION_CHANGE)),
                "dimension reset mismatch");
        require(tracker.publish(state(10L, 1L, 2L, 1600, 900, Matrix4.identity()), Set.of())
                        .historyResetReasons().isEmpty(),
                "dimension reset leaked into the next frame");

        FrameState world = tracker.publish(state(11L, 2L, 3L, 1600, 900, Matrix4.identity()), Set.of());
        require(world.historyResetReasons().equals(Set.of(FrameState.HistoryResetReason.WORLD_LOAD_UNLOAD)),
                "world transition reset mismatch");
        require(world.historyGeneration() == 5L, "history generation did not advance once per reset frame");

        TemporalResetEvents.signal(FrameState.HistoryResetReason.VISUAL_STYLE_CHANGE);
        FrameState styleChanged = tracker.publish(
                state(12L, 2L, 3L, 1600, 900, Matrix4.identity()),
                TemporalResetEvents.consume()
        );
        require(styleChanged.historyResetReasons().equals(Set.of(FrameState.HistoryResetReason.VISUAL_STYLE_CHANGE)),
                "visual style change reset mismatch");
        require(TemporalResetEvents.consume().isEmpty(), "visual style change event was not atomically consumed");
        require(tracker.publish(state(13L, 2L, 3L, 1600, 900, Matrix4.identity()), Set.of())
                        .historyResetReasons().isEmpty(),
                "visual style reset leaked into the next frame");
    }

    private static void testContinuousProjectionRetainsHistory() {
        FrameStateTracker tracker = new FrameStateTracker();
        Matrix4 firstProjection = Matrix4.ofJoml(new Matrix4f().setPerspective(
                (float) Math.toRadians(70.0), 16.0f / 9.0f, 0.05f, 1024.0f, true
        ));
        Matrix4 sprintProjection = Matrix4.ofJoml(new Matrix4f().setPerspective(
                (float) Math.toRadians(73.0), 16.0f / 9.0f, 0.05f, 1024.0f, true
        ));
        FrameState first = tracker.publish(state(20L, 7L, 9L, 1600, 900, firstProjection), Set.of());
        FrameState fovAnimating = tracker.publish(
                state(21L, 7L, 9L, 1600, 900, sprintProjection),
                Set.of()
        );
        require(fovAnimating.historyResetReasons().isEmpty(),
                "continuous FOV/projection change reset temporal history");
        require(fovAnimating.historyGeneration() == first.historyGeneration(),
                "continuous FOV/projection change advanced history generation");
        require(fovAnimating.previousTransforms().equals(first.currentTransforms()),
                "continuous FOV/projection change discarded the previous transform");
    }

    private static void testDynamicTemporalScaleTransitions() {
        RendererFeatureMask dynamic = RendererFeatureMask.of(
                RendererFeatureMask.TEMPORAL_UPSCALING, RendererFeatureMask.DYNAMIC_TEMPORAL);
        RendererFeatureMask fixed = RendererFeatureMask.of(RendererFeatureMask.TEMPORAL_UPSCALING);
        RendererFeatureMask spatial = RendererFeatureMask.of(RendererFeatureMask.SPATIAL_UPSCALING);
        FrameState first = scaleState(1280, 720, dynamic);
        FrameState second = scaleState(960, 540, dynamic);
        require(FrameState.transitionResetReasons(first, second, Set.of()).isEmpty(),
                "dynamic temporal extent change reset history");
        require(FrameState.transitionResetReasons(scaleState(1280, 720, fixed),
                scaleState(960, 540, fixed), Set.of()).contains(
                FrameState.HistoryResetReason.INTERNAL_RENDER_SCALE_CHANGE),
                "fixed temporal extent change retained history");
        require(FrameState.transitionResetReasons(scaleState(1280, 720, spatial),
                scaleState(960, 540, spatial), Set.of()).contains(
                FrameState.HistoryResetReason.INTERNAL_RENDER_SCALE_CHANGE),
                "spatial extent change retained history");
        require(FrameState.transitionResetReasons(first, scaleState(960, 540, fixed), Set.of()).contains(
                FrameState.HistoryResetReason.INTERNAL_RENDER_SCALE_CHANGE),
                "leaving dynamic temporal retained history");
    }

    private static FrameState scaleState(int width, int height, RendererFeatureMask features) {
        Matrix4 identity = Matrix4.identity();
        FrameState.Transforms transforms = new FrameState.Transforms(
                identity, identity, identity, identity, identity, identity);
        return new FrameState(FrameContract.temporalPreparationV1(),
                0L, 1L, 0L, 1L, 1L, 1L,
                RenderContractMode.LEGACY, LightingModel.VANILLA,
                DisplayOutputMode.SDR, LightingPreset.BALANCED,
                features, MetalExecutorKind.METAL3,
                RendererGenerationConfig.CURRENT_FRAME_RESOURCE_CONTRACT_VERSION,
                FrameState.ResourceBytes.NONE, FrameState.AdvancedLightingWork.NONE,
                transforms, transforms, new FrameState.Extent(width, height),
                new FrameState.Extent(1920, 1080), 1.0, 1.0,
                FrameState.JitterOffset.ZERO, Set.of(), 0L, 0, 1.0 / 60.0,
                0.05, 1024.0, FrameState.CameraPosition.ORIGIN,
                FrameState.CameraPosition.ORIGIN, 1L, 1L, 1.0, 1.0);
    }

    private static void testMixinDoesNotEmitFovProjectionReset() {
        try {
            String source = Files.readString(Path.of(
                    "src/main/java/com/metallum/mixin/render/GameRendererMetalFxMixin.java"
            ));
            require(!source.contains("FOV_PROJECTION_CHANGE"),
                    "continuous projection comparison can still signal a global history reset");
            require(!source.contains("metallum$previousBaseProjection")
                            && !source.contains("metallum$hasPreviousBaseProjection"),
                    "obsolete per-frame base-projection reset state remains in the mixin");
            require(source.contains("WeakReference<Entity> metallum$previousCameraEntity")
                            && source.contains("!previousCamera.refersTo(cameraEntity)")
                            && source.contains("TemporalResetEvents.signal(FrameState.HistoryResetReason.CAMERA_CUT)"),
                    "camera identity must survive steady frames without retaining a disconnected level");
        } catch (java.io.IOException exception) {
            throw new AssertionError("could not read GameRenderer temporal source", exception);
        }
    }

    private static void testDeterministicDisabledJitter() {
        for (int frame = 0; frame < 64; frame++) {
            require(JitterSequence.sample(frame, 0.0).equals(FrameState.JitterOffset.ZERO),
                    "L1 runtime jitter amplitude is not zero");
            require(JitterSequence.sample(frame, 1.0).equals(JitterSequence.sample(frame + 16L, 1.0)),
                    "Halton jitter period is not deterministic");
        }
    }

    private static void testPresetJitterPhaseCounts() {
        require(JitterSequence.phaseCount(2268, 1473, 3024, 1964) == 15,
                "Quality jitter phase count must be 15");
        require(JitterSequence.phaseCount(1512, 982, 3024, 1964) == 32,
                "Performance jitter phase count must be 32");
        require(JitterSequence.phaseCount(1008, 655, 3024, 1964) == 72,
                "Ultra Performance jitter phase count must be 72");
        require(!JitterSequence.sample(0L, 1.0, 2268, 1473, 3024, 1964).equals(
                        JitterSequence.sample(14L, 1.0, 2268, 1473, 3024, 1964)),
                "Quality sequence repeated before its 15-frame period");
        require(JitterSequence.sample(0L, 1.0, 2268, 1473, 3024, 1964).equals(
                        JitterSequence.sample(15L, 1.0, 2268, 1473, 3024, 1964)),
                "Quality sequence did not repeat at its phase count");
        require(JitterSequence.sample(0L, 1.0, 1512, 982, 3024, 1964).equals(
                        JitterSequence.sample(32L, 1.0, 1512, 982, 3024, 1964)),
                "Performance sequence did not repeat at its phase count");
    }

    private static void testProjectionJitterConvention() {
        Matrix4f projection = new Matrix4f().identity();
        FrameState.JitterOffset jitter = new FrameState.JitterOffset(0.25, -0.125);
        TemporalJitterProjection.apply(projection, jitter, 200, 100);
        require(Math.abs(projection.m20() - 0.0025f) <= 1.0e-7f,
                "Projection X jitter was not converted from pixels to clip space");
        require(Math.abs(projection.m21() - 0.0025f) <= 1.0e-7f,
                "Projection Y jitter did not invert MetalFX's render-target Y axis");

        Matrix4f perspective = new Matrix4f().setPerspective(
                (float) Math.toRadians(70.0), 16.0f / 9.0f, 0.05f, 1_000.0f, true
        );
        Matrix4f jitteredPerspective = new Matrix4f(perspective);
        TemporalJitterProjection.apply(jitteredPerspective, jitter, 200, 100);
        Vector4f point = new Vector4f(0.7f, 0.2f, -6.0f, 1.0f);
        Vector4f unjitteredClip = perspective.transform(new Vector4f(point));
        Vector4f jitteredClip = jitteredPerspective.transform(new Vector4f(point));
        float unjitteredX = unjitteredClip.x / unjitteredClip.w;
        float unjitteredY = unjitteredClip.y / unjitteredClip.w;
        float rasterX = jitteredClip.x / jitteredClip.w;
        float rasterY = jitteredClip.y / jitteredClip.w;
        require(Math.abs((rasterX + 0.0025f) - unjitteredX) <= 1.0e-6f
                        && Math.abs((rasterY + 0.0025f) - unjitteredY) <= 1.0e-6f,
                "Temporal unjitter signs do not match Minecraft's right-handed perspective raster");
    }

    private static void testJitterPrecedesViewBobbing() {
        Matrix4f baseProjection = new Matrix4f().setPerspective(
                (float) Math.toRadians(70.0), 16.0f / 9.0f, 0.05f, 1_000.0f, true
        );
        Matrix4f bobbing = new Matrix4f()
                .translate(0.0f, 0.12f, 0.0f)
                .rotateZ((float) Math.toRadians(2.0))
                .rotateX((float) Math.toRadians(-3.0));
        Matrix4f vanillaFinalProjection = new Matrix4f(baseProjection).mul(bobbing);
        FrameState.JitterOffset jitter = new FrameState.JitterOffset(0.25, -0.125);

        Matrix4f expected = new Matrix4f(baseProjection);
        TemporalJitterProjection.apply(expected, jitter, 200, 100);
        expected.mul(bobbing);

        Matrix4f actual = new Matrix4f();
        TemporalJitterProjection.applyBeforePostProjection(
                actual,
                baseProjection,
                vanillaFinalProjection,
                new Matrix4f(),
                jitter,
                200,
                100
        );
        require(maximumMatrixDelta(expected, actual) <= 2.0e-6f,
                "Temporal jitter was not applied before the bobbing transform");

        Matrix4f wrongOrder = new Matrix4f(vanillaFinalProjection);
        TemporalJitterProjection.apply(wrongOrder, jitter, 200, 100);
        require(maximumMatrixDelta(expected, wrongOrder) > 1.0e-4f,
                "Bobbing regression guard did not distinguish post-projection jitter");
    }

    private static void testPublishedRasterProjectionRetainsPostTransform() {
        Matrix4f base = new Matrix4f().setPerspective(
                (float) Math.toRadians(70.0), 16.0f / 9.0f, 0.05f, 1_000.0f, true
        );
        Matrix4f firstRaster = new Matrix4f(base).translate(0.1f, 0.05f, 0.0f).rotateZ(0.03f);
        Matrix4f secondRaster = new Matrix4f(base).translate(0.12f, 0.06f, 0.0f).rotateZ(0.04f);
        Matrix4 canonical = Matrix4.ofJoml(base);
        Matrix4 identity = Matrix4.identity();
        FrameState.Transforms firstTransforms = new FrameState.Transforms(
                identity, identity, Matrix4.ofJoml(firstRaster), identity, identity, canonical
        );
        FrameState.Transforms secondTransforms = new FrameState.Transforms(
                identity, identity, Matrix4.ofJoml(secondRaster), identity, identity, canonical
        );
        FrameStateTracker tracker = new FrameStateTracker();
        tracker.publish(state(20L, 7L, 9L, 1600, 900, firstTransforms), Set.of());
        FrameState second = tracker.publish(state(21L, 7L, 9L, 1600, 900, secondTransforms), Set.of());
        require(second.historyResetReasons().isEmpty(), "continuous bob reset temporal history");
        require(second.previousTransforms().projection().equals(Matrix4.ofJoml(firstRaster)),
                "published previous raster discarded its post-projection transform");
        require(second.previousTransforms().unjitteredProjection().equals(canonical),
                "canonical lighting/FI camera projection changed with bob");
        try (FrameStatePacketRing ring = new FrameStatePacketRing()) {
            MemorySegment packet = ring.encode(second);
            // FrameState ABI v3 column-major matrix offsets.
            long previousRasterOffset = 648L;
            long previousCanonicalOffset = 776L;
            for (int element = 0; element < Matrix4.ELEMENT_COUNT; element++) {
                require(Math.abs(packet.get(ValueLayout.JAVA_FLOAT,
                                previousRasterOffset + element * Float.BYTES)
                                - firstTransforms.projection().element(element)) <= 1.0e-6,
                        "previous raster projection was lost in the native packet");
                require(Math.abs(packet.get(ValueLayout.JAVA_FLOAT,
                                previousCanonicalOffset + element * Float.BYTES)
                                - canonical.element(element)) <= 1.0e-6,
                        "canonical previous projection was overwritten in the native packet");
            }
        }
        try {
            String mixin = Files.readString(Path.of(
                    "src/main/java/com/metallum/mixin/render/GameRendererMetalFxMixin.java"
            ));
            require(mixin.contains("Matrix4 projection = matrix(jitteredProjection);")
                            && mixin.contains("Matrix4 unjitteredProjection = matrix(camera.projectionMatrix);"),
                    "production projection publication no longer matches the raster/canonical packet contract");
            String adapter = Files.readString(Path.of(
                    "src/main/java/com/metallum/client/compat/sodium/mixin/TerrainProjectionMixin.java"
            ));
            require(mixin.contains("terrain.metallum$terrainRasterProjection()")
                            && mixin.contains("terrainProjection.set(jitteredProjection);")
                            && adapter.contains("sodium.sodium$getProjectionMatrix()"),
                    "Sodium terrain must rasterize with the same projection as the Temporal packet");
            require(mixin.contains("ProjectionMatrixBuffer;getBuffer(Lnet/minecraft/client/renderer/Projection;)")
                            && mixin.contains("projection.getMatrix(this.metallum$hudProjection)")
                            && mixin.contains("TemporalJitterProjection.apply(matrix, this.metallum$hudJitter,")
                            && mixin.contains("this.metallum$hudJitter = null;"),
                    "The hand must sample the current frame's jitter with its own HUD projection");
            String gui = Files.readString(Path.of("src/main/java/com/metallum/mixin/render/GuiRendererHdrMixin.java"));
            int resolve = gui.indexOf("this.metallum$drawTarget = HdrUiRenderTarget.begin(");
            require(mixin.contains("TemporalDebugCrosshair.defer(") && resolve >= 0
                            && gui.indexOf("TemporalDebugCrosshair.draw(") > resolve,
                    "F3 axes must be drawn on the resolved GUI target");
        } catch (java.io.IOException exception) {
            throw new AssertionError("could not read production projection publication", exception);
        }
    }

    private static float maximumMatrixDelta(final Matrix4f left, final Matrix4f right) {
        float maximum = 0.0f;
        maximum = Math.max(maximum, Math.abs(left.m00() - right.m00()));
        maximum = Math.max(maximum, Math.abs(left.m01() - right.m01()));
        maximum = Math.max(maximum, Math.abs(left.m02() - right.m02()));
        maximum = Math.max(maximum, Math.abs(left.m03() - right.m03()));
        maximum = Math.max(maximum, Math.abs(left.m10() - right.m10()));
        maximum = Math.max(maximum, Math.abs(left.m11() - right.m11()));
        maximum = Math.max(maximum, Math.abs(left.m12() - right.m12()));
        maximum = Math.max(maximum, Math.abs(left.m13() - right.m13()));
        maximum = Math.max(maximum, Math.abs(left.m20() - right.m20()));
        maximum = Math.max(maximum, Math.abs(left.m21() - right.m21()));
        maximum = Math.max(maximum, Math.abs(left.m22() - right.m22()));
        maximum = Math.max(maximum, Math.abs(left.m23() - right.m23()));
        maximum = Math.max(maximum, Math.abs(left.m30() - right.m30()));
        maximum = Math.max(maximum, Math.abs(left.m31() - right.m31()));
        maximum = Math.max(maximum, Math.abs(left.m32() - right.m32()));
        maximum = Math.max(maximum, Math.abs(left.m33() - right.m33()));
        return maximum;
    }

    private static void testPresetTextureMipBias() {
        require(Math.abs(TemporalScalingMode.OFF.textureMipBias()) <= 1.0e-12,
                "Disabled Temporal mode must not bias texture mip selection");
        require(TemporalScalingMode.TEMPORAL.textureMipBiasUnits(960, 540, 1920, 1080) == -128,
                "Dynamic Temporal at 50% must use -2.0 mip bias");
        require(TemporalScalingMode.TEMPORAL.textureMipBiasUnits(1920, 1080, 1920, 1080) == -64,
                "Dynamic Temporal at 100% must use -1.0 mip bias");
        require(TemporalScalingMode.TEMPORAL.textureMipBiasUnits(1440, 810, 1920, 1080) == -91,
                "Dynamic Temporal 75% bias must be quantized to S4.6");
        require(TemporalScalingMode.TEMPORAL.textureMipBiasUnits(0, 540, 1920, 1080) == 0,
                "Invalid extents must use the unbiased sampler");
        require(TemporalScalingMode.OFF.textureMipBiasUnits(960, 540, 1920, 1080) == 0,
                "Disabled Temporal must use the unbiased sampler");
        require(TemporalScalingMode.PERFORMANCE.textureMipBiasUnits(1920, 1080, 1920, 1080) == -128,
                "Fixed presets must retain their preset bias");
        double qualityMipBias = Math.log(0.75) / Math.log(2.0) - 1.0;
        require(Math.abs(TemporalScalingMode.QUALITY.textureMipBias() - qualityMipBias) <= 1.0e-6,
                "Quality Temporal mip bias mismatch");
        require(Math.abs(TemporalScalingMode.PERFORMANCE.textureMipBias() + 2.0) <= 1.0e-6,
                "Performance Temporal mip bias mismatch");
        double ultraMipBias = Math.log(0.40) / Math.log(2.0) - 1.0;
        require(Math.abs(TemporalScalingMode.ULTRA_PERFORMANCE.textureMipBias() - ultraMipBias) <= 1.0e-6,
                "Ultra Performance Temporal mip bias mismatch");
    }

    private static void testReusablePacketRing() {
        try (FrameStatePacketRing ring = new FrameStatePacketRing()) {
            MemorySegment first = ring.encode(state(3L, 1L, 1L, 1280, 720, Matrix4.identity()));
            MemorySegment reused = ring.encode(state(6L, 1L, 1L, 1280, 720, Matrix4.identity()));
            require(first.address() == reused.address(), "in-flight ABI slot allocated a replacement packet");
            require(ring.packet(1).address() != first.address(), "in-flight ABI slots alias each other");
        }
    }

    private static void testDiagnosticManifestIsolation() {
        MetalCapabilities capabilities = MetalCapabilities.productionMetal3(false);
        RendererGenerationConfig config = new RendererGenerationConfig(
                RenderContractMode.LEGACY,
                LightingModel.VANILLA,
                DisplayOutputMode.SDR,
                MetalExecutorKind.METAL3,
                capabilities,
                RendererGenerationConfig.CURRENT_FRAME_RESOURCE_CONTRACT_VERSION
        );
        RendererGenerationPlanner.Extent extent = new RendererGenerationPlanner.Extent(1280, 720);
        RendererGenerationManifest off = RendererGenerationPlanner.manifest(config, extent, extent, false);
        require(off.resourceBytes(RendererGenerationManifest.Domain.DIAGNOSTIC_ONLY) == 0L
                        && off.passCount(RendererGenerationManifest.Domain.DIAGNOSTIC_ONLY) == 0L,
                "diagnostics-off manifest retained GPU work");
        RendererGenerationManifest on = RendererGenerationPlanner.manifest(config, extent, extent, true);
        require(on.resourceBytes(RendererGenerationManifest.Domain.DIAGNOSTIC_ONLY)
                        == 1280L * 720L * 5L * 3L
                        && on.passCount(RendererGenerationManifest.Domain.DIAGNOSTIC_ONLY) == 1L,
                "diagnostic ring/pass declaration mismatch");
    }

    private static void testTemporalCapabilityProfileAndProductionContract() {
        MetalCapabilities unavailable = MetalCapabilities.fromNativeSnapshot(
                MetalCapabilities.NATIVE_METAL3_BASE | MetalCapabilities.NATIVE_METALFX_TEMPORAL,
                EdrCapabilities.SDR
        );
        require(!unavailable.temporalProfile().diagnosticsSupported(),
                "coarse Temporal support bypassed the diagnostic profile");
        MetalCapabilities available = MetalCapabilities.fromNativeSnapshot(
                MetalCapabilities.NATIVE_METAL3_BASE
                        | MetalCapabilities.NATIVE_METALFX_TEMPORAL
                        | MetalCapabilities.NATIVE_REQUIRED_TEXTURE_FORMATS_USAGES
                        | MetalCapabilities.NATIVE_TEMPORAL_PROFILE,
                EdrCapabilities.SDR
        );
        require(available.temporalProfile().diagnosticsSupported()
                        && available.formatUsageProfile().effectSpecificUsagesValidated(),
                "reactive/format/usage profile was not decoded independently");
        MetalCapabilities eligible = MetalCapabilities.fromNativeSnapshot(
                MetalCapabilities.NATIVE_METAL3_BASE
                        | MetalCapabilities.NATIVE_METALFX_TEMPORAL
                        | MetalCapabilities.NATIVE_REQUIRED_TEXTURE_FORMATS_USAGES
                        | MetalCapabilities.NATIVE_TEMPORAL_PROFILE_ELIGIBLE,
                EdrCapabilities.SDR
        );
        require(eligible.canAttemptTemporalWorkspace()
                        && !eligible.temporalProfile().diagnosticsSupported()
                        && !eligible.formatUsageProfile().effectSpecificUsagesValidated(),
                "cold Temporal eligibility must allow a workspace trial without claiming factory validation");
        FrameContract preparation = FrameContract.temporalPreparationV1();
        require(preparation.motionVectors().availability() == FrameContract.MotionVectorAvailability.UNAVAILABLE
                        && preparation.reactiveMask() == FrameContract.ReactiveMaskAvailability.UNAVAILABLE,
                "camera-only diagnostics were advertised as production temporal inputs");
        FrameContract production = FrameContract.temporalProductionV1();
        require(production.motionVectors().availability() == FrameContract.MotionVectorAvailability.AVAILABLE
                        && production.reactiveMask() == FrameContract.ReactiveMaskAvailability.AVAILABLE
                        && production.depth().reversedZ(),
                "MetalFX Temporal production contract is missing typed history inputs");

        RendererGenerationConfig temporalConfig = new RendererGenerationConfig(
                RenderContractMode.LEGACY,
                LightingModel.VANILLA,
                DisplayOutputMode.SDR,
                MetalExecutorKind.METAL3,
                LightingPreset.BALANCED,
                RendererFeatureMask.of(RendererFeatureMask.TEMPORAL_UPSCALING),
                available,
                RendererGenerationConfig.CURRENT_FRAME_RESOURCE_CONTRACT_VERSION
        );
        RendererGenerationManifest temporalManifest = RendererGenerationPlanner.manifest(
                temporalConfig,
                new RendererGenerationPlanner.Extent(192, 108),
                new RendererGenerationPlanner.Extent(288, 162),
                false
        );
        require(temporalManifest.resourceBytes(RendererGenerationManifest.Domain.UPSCALE_ONLY)
                        == 192L * 108L * 5L * 3L + 288L * 162L * 4L
                        && temporalManifest.passCount(RendererGenerationManifest.Domain.UPSCALE_ONLY) == 2L
                        && temporalManifest.passCount(RendererGenerationManifest.Domain.DIAGNOSTIC_ONLY) == 0L,
                "Temporal manifest does not own its typed inputs independently of diagnostics");
    }

    private static FrameState state(
            final long submit,
            final long world,
            final long dimension,
            final int width,
            final int height,
            final Matrix4 projection
    ) {
        Matrix4 identity = Matrix4.identity();
        FrameState.Transforms transforms = new FrameState.Transforms(
                identity, identity, projection, identity, identity, projection
        );
        return state(submit, world, dimension, width, height, transforms);
    }

    private static FrameState state(
            final long submit,
            final long world,
            final long dimension,
            final int width,
            final int height,
            final FrameState.Transforms transforms
    ) {
        return new FrameState(
                FrameContract.temporalPreparationV1(),
                0L, 1L, 0L, 1L, 1L, 1L,
                RenderContractMode.LEGACY, LightingModel.VANILLA,
                DisplayOutputMode.SDR, LightingPreset.BALANCED,
                RendererFeatureMask.NONE, MetalExecutorKind.METAL3,
                RendererGenerationConfig.CURRENT_FRAME_RESOURCE_CONTRACT_VERSION,
                FrameState.ResourceBytes.NONE, FrameState.AdvancedLightingWork.NONE,
                transforms, transforms,
                new FrameState.Extent(width, height), new FrameState.Extent(width, height),
                1.0, 1.0, FrameState.JitterOffset.ZERO, Set.of(),
                submit, (int) (submit % 3L), 1.0 / 60.0, 0.05, 1024.0,
                new FrameState.CameraPosition(1.0, 2.0, 3.0), FrameState.CameraPosition.ORIGIN,
                world, dimension, 1.0, 1.0
        );
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
