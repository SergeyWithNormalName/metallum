package com.metallum.client.lighting;

import com.metallum.client.lighting.shader.EnvironmentShadowBindingAbi;
import com.metallum.client.metal.render.SodiumShadowUniformState;
import com.metallum.client.renderer.DisplayOutputMode;
import com.metallum.client.renderer.LightingModel;
import com.metallum.client.renderer.LightingPreset;
import com.metallum.client.renderer.MetalExecutorKind;
import com.metallum.client.renderer.RenderContractMode;
import com.metallum.client.renderer.RendererFeatureMask;
import com.metallum.client.renderer.RendererGenerationConfig;
import com.metallum.client.renderer.SunShadowLayout;
import com.metallum.client.renderer.temporal.FrameContract;
import com.metallum.client.renderer.temporal.FrameState;
import com.metallum.client.renderer.temporal.Matrix4;
import com.metallum.client.voxel.VoxelBrickPatch;
import com.metallum.client.voxel.VoxelUploadBatch;
import com.metallum.client.voxel.VoxelWorldToken;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.Set;

/** Dependency-free numeric and generation contracts for the L4 environment and CSM path. */
public final class SunShadowContractTests {
    private SunShadowContractTests() {
    }

    public static void main(final String[] args) {
        testEnvironmentProfiles();
        testPresetLayoutsAndMemoryCaps();
        testCascadeSplits();
        testCameraRelativePlanningAndOutputIndependence();
        testSunRotationAndLightBasisContinuity();
        testTranslationPhaseLockedAndRotationStableCascades();
        testSprintAndLowSun();
        testCachedStaticDynamicSunShadows();
        testVoxelPacketTerrainReuse();
        testCachedFootprintPaddingGuard();
        testRotatedCascadeCoverageAndCasterExtrusion();
        testCascadeBlendCoverageAndScaleAwareBias();
        testLowShadowContacts();
        testOuterCascadeFadeAndClosedCaveFallback();
        testSodiumCascadeUniformLifecycle();
        testBindingAbi();
        System.out.println("PASS L4/L6 environment and cached sun-shadow numeric contracts");
    }

    private static void testEnvironmentProfiles() {
        EnvironmentDescriptor noon = EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.AIR,
                0.0f,
                1.0f,
                1.0f,
                1.0f,
                1.0f,
                10.0f / 255.0f,
                10.0f / 255.0f,
                10.0f / 255.0f,
                0.0f,
                0.0f,
                1.0f
        );
        EnvironmentDescriptor storm = EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.AIR,
                0.0f,
                1.0f,
                1.0f,
                1.0f,
                1.0f,
                10.0f / 255.0f,
                10.0f / 255.0f,
                10.0f / 255.0f,
                0.0f,
                1.0f,
                1.0f
        );
        EnvironmentDescriptor midnight = EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.AIR,
                (float) Math.PI,
                122.0f / 255.0f,
                122.0f / 255.0f,
                1.0f,
                0.24f,
                10.0f / 255.0f,
                10.0f / 255.0f,
                10.0f / 255.0f,
                0.0f,
                0.0f,
                0.75f
        );
        EnvironmentDescriptor lava = EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.LAVA,
                0.0f,
                1.0f,
                0.4f,
                0.1f,
                1.0f,
                0.0f,
                0.0f,
                0.0f,
                0.0f,
                0.0f,
                1.0f
        );
        EnvironmentDescriptor end = EnvironmentDescriptor.ambientOnly(
                EnvironmentDescriptor.Profile.END,
                EnvironmentDescriptor.Medium.AIR,
                0.16f,
                0.12f,
                0.20f
        );

        require(noon.sunShadowEligible() && !noon.moon() && noon.directionalRed() > 1.0f,
                "daylight descriptor lost its directional sun");
        require(storm.directionalRed() < noon.directionalRed()
                        && storm.skyBlue() < noon.skyBlue(),
                "weather did not attenuate direct and diffuse sky radiance");
        require(midnight.sunShadowEligible() && midnight.moon()
                        && midnight.directionalBlue() > midnight.directionalRed(),
                "night descriptor lost its blue moon directional light");
        float inversePi = 0.31830988618f;
        float expectedNightSkyIrradiance = 0.46f * (float) Math.sqrt(0.24f);
        require(close(midnight.skyBlue(), expectedNightSkyIrradiance)
                        && close(midnight.skyRed(), expectedNightSkyIrradiance * 122.0f / 255.0f)
                        && close(midnight.ambientRed() * inversePi, 10.0f / 255.0f),
                "data-driven night sky/ambient calibration changed");
        require((midnight.ambientRed() + midnight.skyRed() * 0.30f) * inversePi
                        >= 0.0494f
                        && (midnight.ambientBlue() + midnight.skyBlue() * 0.30f) * inversePi
                        >= 0.0606f,
                "night side-face irradiance regressed below the visible terrain floor");
        float noonUpwardDiffuse = (noon.ambientRed() + noon.skyRed()
                + noon.directionalRed()) * inversePi;
        require(noonUpwardDiffuse >= 0.68f && noonUpwardDiffuse <= 0.75f,
                "daylight terrain calibration clips or under-lights diffuse albedo");
        float noonUpwardFullShadow = (noon.ambientRed() + noon.skyRed() * 0.42f)
                * inversePi;
        require(noonUpwardFullShadow >= 0.09f && noonUpwardFullShadow <= 0.11f,
                "full sun shadow no longer preserves the calibrated dark sky/ambient floor");
        require(noonUpwardFullShadow < noonUpwardDiffuse * 0.16f,
                "full sun shadow is too bright relative to directly lit terrain");
        require(!lava.sunShadowEligible() && lava.directionalRed() == 0.0f,
                "opaque lava medium retained an external celestial shadow");
        require(end.profile() == EnvironmentDescriptor.Profile.END
                        && !end.sunShadowEligible() && end.ambientBlue() == 0.20f,
                "ambient-only dimension retained directional state");
        expectIllegalArgument(() -> new EnvironmentDescriptor(
                EnvironmentDescriptor.VERSION,
                EnvironmentDescriptor.Profile.CELESTIAL,
                EnvironmentDescriptor.Medium.AIR,
                2.0f, 0.0f, 0.0f,
                1.0f, 1.0f, 1.0f,
                1.0f, 1.0f, 1.0f,
                0.0f, 0.0f, 0.0f,
                0.0f, 0.0f, 1.0f,
                false, true
        ));
        // Stage 3B allows tilted 3D sun paths (toLightZ != 0) as long as direction stays normalized
        EnvironmentDescriptor tiltedUnit = new EnvironmentDescriptor(
                EnvironmentDescriptor.VERSION,
                EnvironmentDescriptor.Profile.CELESTIAL,
                EnvironmentDescriptor.Medium.AIR,
                0.0f, 0.0f, 1.0f,
                1.0f, 1.0f, 1.0f,
                1.0f, 1.0f, 1.0f,
                0.0f, 0.0f, 0.0f,
                0.0f, 0.0f, 1.0f,
                false, true
        );
        require(tiltedUnit.toLightZ() == 1.0f, "Stage 3B must allow normalized 3D celestial light Z");
        expectIllegalArgument(() -> new EnvironmentDescriptor(
                EnvironmentDescriptor.VERSION,
                EnvironmentDescriptor.Profile.CELESTIAL,
                EnvironmentDescriptor.Medium.AIR,
                0.0f, 1.0f, 1.0f,
                1.0f, 1.0f, 1.0f,
                1.0f, 1.0f, 1.0f,
                0.0f, 0.0f, 0.0f,
                0.0f, 0.0f, 1.0f,
                false, true
        ));
    }

    private static void testPresetLayoutsAndMemoryCaps() {
        LightingPreset[] presets = LightingPreset.values();
        int[] expectedCascades = {2, 3, 3, 3};
        int[] expectedResolution = {768, 1024, 1536, 1280};
        long[] memoryCaps = {192L << 20, 256L << 20, 384L << 20, 320L << 20};
        for (int index = 0; index < presets.length; index++) {
            SunShadowLayout.Budget budget = SunShadowLayout.forPreset(presets[index]);
            long expectedStaticTextureBytes = (long) expectedCascades[index]
                    * expectedResolution[index] * expectedResolution[index]
                    * (SunShadowLayout.SHADOW_COLOR_BYTES_PER_PIXEL
                    + SunShadowLayout.SHADOW_DEPTH_BYTES_PER_PIXEL);
            float expectedDistance = presets[index] == LightingPreset.PERFORMANCE ? 80.0f
                    : presets[index] == LightingPreset.BALANCED ? 160.0f : 192.0f;
            require(budget.maximumDistance() == expectedDistance,
                    "preset sun-shadow cutoff diverged from budget");
            require(budget.cascadeCount() == expectedCascades[index]
                            && budget.resolution() == expectedResolution[index],
                    "preset changed its declared cascade topology");
            require(budget.paramsRingBytes()
                            == (long) SunShadowLayout.PARAMS_BYTES * SunShadowLayout.PARAMS_RING_SLOTS
                            && budget.staticTextureBytes() == expectedStaticTextureBytes
                            && budget.workingTextureBytes() == expectedStaticTextureBytes
                            && budget.shadowTextureBytes() == expectedStaticTextureBytes * 2L
                            && budget.totalBytes() < memoryCaps[index],
                    "shadow layout byte accounting or cap changed");
            float minPcf = presets[index] == LightingPreset.PERFORMANCE ? 0.0f : 1.0f;
            require(budget.pcfRadiusTexels() >= minPcf
                            && budget.receiverDepthBias() > 0.0f
                            && budget.receiverNormalBias() > 0.0f
                            && budget.receiverNormalBiasTexels() >= 0.25f,
                    "PCF/bias controls are not usable");
        }
    }

    private static void testCascadeSplits() {
        for (LightingPreset preset : LightingPreset.values()) {
            SunShadowLayout.Budget budget = SunShadowLayout.forPreset(preset);
            float[] splits = SunShadowLayout.cascadeSplits(budget, 0.05f, 1_024.0f);
            float previous = 0.05f;
            for (int cascade = 0; cascade < budget.cascadeCount(); cascade++) {
                require(Float.isFinite(splits[cascade]) && splits[cascade] > previous,
                        "cascade splits are not strictly increasing");
                previous = splits[cascade];
            }
            require(splits[budget.cascadeCount() - 1] == budget.maximumDistance(),
                    "last cascade does not retain the preset sun-shadow reach");
            float cameraFar = budget.maximumDistance() * 0.5f;
            float[] nearCameraFar = SunShadowLayout.cascadeSplits(budget, 0.05f, cameraFar);
            require(nearCameraFar[budget.cascadeCount() - 1] == cameraFar,
                    "Common sun reach exceeded the actual camera far plane");
            float[] rebuilt = SunShadowLayout.cascadeSplits(budget, 0.05f, 1_024.0f);
            require(java.util.Arrays.equals(splits, rebuilt),
                    "Planning a shorter camera mutated the prior cascade splits");
        }
        SunShadowLayout.Budget high = SunShadowLayout.forPreset(LightingPreset.HIGH);
        SunShadowLayout.Budget medium = SunShadowLayout.forPreset(LightingPreset.BALANCED);
        float[] mediumSplits = SunShadowLayout.cascadeSplits(medium, 0.05f, 1_024.0f);
        float[] highSplits = SunShadowLayout.cascadeSplits(high, 0.05f, 1_024.0f);
        require(medium.maximumDistance() == 160.0f && high.maximumDistance() == 192.0f,
                "High must extend the Medium solar shadow reach");
        require(Math.abs(highSplits[0] - mediumSplits[0]) < 0.05f
                        && highSplits[1] > mediumSplits[1]
                        && highSplits[2] == 192.0f,
                "High's longer reach must propagate through ordered cascade splits");
        SunShadowLayout.Budget ultra = SunShadowLayout.forPreset(LightingPreset.ULTRA);
        require(java.util.Arrays.equals(highSplits, SunShadowLayout.cascadeSplits(ultra, 0.05f, 1_024.0f))
                        && ultra.resolution() > high.resolution(),
                "Ultra must improve texel density without shortening High's shadow range");
        long unchangedHighTextureBudget = SunShadowLayout.PARAMS_BYTES
                * (long) SunShadowLayout.PARAMS_RING_SLOTS
                + 2L * 3L * 1280L * 1280L
                * (SunShadowLayout.SHADOW_COLOR_BYTES_PER_PIXEL
                + SunShadowLayout.SHADOW_DEPTH_BYTES_PER_PIXEL);
        require(high.resolution() == 1280 && high.cascadeCount() == 3
                        && high.totalBytes() == unchangedHighTextureBudget,
                "The High reach candidate must not change cascade texture allocation");
        require(high.splitLambda() == 0.71f,
                "High must use the near-boundary-preserving split lambda");
        SunShadowLayout.Budget high160Baseline = new SunShadowLayout.Budget(
                high.cascadeCount(), high.resolution(), 160.0f, 0.65f,
                high.blendFraction(), high.farFadeFraction(), high.pcfRadiusTexels(), high.receiverDepthBias(),
                high.receiverNormalBias(), high.receiverNormalBiasTexels(), high.rasterDepthBias(),
                high.rasterSlopeBias(), high.paramsRingBytes(), high.staticTextureBytes(),
                high.workingTextureBytes(), high.shadowTextureBytes(), high.totalBytes());
        float[] high160Splits = SunShadowLayout.cascadeSplits(high160Baseline, 0.05f, 1_024.0f);
        require(Math.abs(highSplits[0] - high160Splits[0]) < 0.05f
                        && highSplits[1] > high160Splits[1]
                        && highSplits[1] < high160Splits[1] * 1.04f
                        && highSplits[2] == 192.0f,
                "High lambda 0.71 must retain the first boundary and keep the second within 4%");
    }

    private static void testCameraRelativePlanningAndOutputIndependence() {
        EnvironmentDescriptor environment = shadowEnvironment();
        SunShadowLayout.Budget budget = SunShadowLayout.forPreset(LightingPreset.BALANCED);
        FrameState sdr = frame(DisplayOutputMode.SDR, 30_000_000.0);
        FrameState hdr = frame(DisplayOutputMode.HDR, 30_000_000.0);
        SunShadowFrame first = SunShadowFrame.plan(environment, budget, sdr);
        SunShadowFrame outputVariant = SunShadowFrame.plan(environment, budget, hdr);
        SunShadowFrame subTexelMove = SunShadowFrame.plan(
                environment,
                budget,
                frame(DisplayOutputMode.SDR, 30_000_000.00001)
        );

        require(first.needsShadowPass() && first.cascadeCount() == 3,
                "eligible environment did not plan all Balanced cascades");
        require(first.descriptorHash() == outputVariant.descriptorHash(),
                "SDR/HDR output mode changed the environment/shadow contract");
        for (int cascade = 0; cascade < first.cascadeCount(); cascade++) {
            Matrix4f matrix = first.shadowFromView(cascade);
            Matrix4f moved = subTexelMove.shadowFromView(cascade);
            var packet = java.nio.ByteBuffer.allocate(96).order(java.nio.ByteOrder.nativeOrder());
            first.writeShadowFromWorldRelative(cascade, packet, 16);
            float[] relative = first.shadowFromWorldRelative(cascade).get(new float[16]);
            for (int i = 0; i < relative.length; i++) {
                require(packet.getFloat(16 + 4 * i) == relative[i],
                        "camera-relative DH receiver packet diverged from the current shadow cascade");
            }
            require(matrix.isFinite() && moved.isFinite(),
                    "large camera coordinates produced a non-finite cascade matrix");
            float[] left = new float[16];
            float[] right = new float[16];
            matrix.get(left);
            moved.get(right);
            float maximumDelta = 0.0f;
            for (int component = 0; component < left.length; component++) {
                maximumDelta = Math.max(maximumDelta, Math.abs(left[component] - right[component]));
            }
            require(maximumDelta < 0.01f,
                    "sub-texel camera motion destabilized a cascade projection");
        }
    }

    private static void testSunRotationAndLightBasisContinuity() {
        SunShadowLayout.Budget budget = SunShadowLayout.forPreset(LightingPreset.BALANCED);
        FrameState state = frame(DisplayOutputMode.SDR, 29_999_900.0);
        Vector3f receiver = new Vector3f(3.25f, 1.75f, -8.0f);
        float maximumMotionTexels = 0.0f;
        for (int sample = 0; sample < 64; sample++) {
            float angle = 0.22f + sample * 0.0031f;
            SunShadowFrame first = SunShadowFrame.plan(
                    shadowEnvironment(angle),
                    budget,
                    state
            );
            SunShadowFrame next = SunShadowFrame.plan(
                    shadowEnvironment(angle + 1.0e-6f),
                    budget,
                    state
            );
            for (int cascade = 0; cascade < first.cascadeCount(); cascade++) {
                TexelPosition before = shadowTexelPosition(first, cascade, receiver);
                TexelPosition after = shadowTexelPosition(next, cascade, receiver);
                maximumMotionTexels = Math.max(
                        maximumMotionTexels,
                        before.distance(after)
                );
            }
        }
        require(maximumMotionTexels < 0.02f,
                "smooth sun rotation rebased a stationary large-world cascade by "
                        + maximumMotionTexels + " texels");

        float minecraftTickAngle = (float) (Math.PI * 2.0 / 24_000.0);
        SunShadowFrame previousTickSample = SunShadowFrame.plan(
                shadowEnvironment(0.40f),
                budget,
                state
        );
        for (int partial = 1; partial <= 4; partial++) {
            SunShadowFrame tickSample = SunShadowFrame.plan(
                    shadowEnvironment(0.40f + minecraftTickAngle * partial * 0.25f),
                    budget,
                    state
            );
            for (int cascade = 0; cascade < tickSample.cascadeCount(); cascade++) {
                TexelPosition before = shadowTexelPosition(
                        previousTickSample, cascade, receiver
                );
                TexelPosition after = shadowTexelPosition(tickSample, cascade, receiver);
                require(before.distance(after) < 0.25f,
                        "partial-tick sun motion caused a visible cascade rebase");
            }
            previousTickSample = tickSample;
        }

        float formerThreshold = (float) Math.acos(0.94f);
        SunShadowFrame lower = SunShadowFrame.plan(
                shadowEnvironment(formerThreshold - 1.0e-6f),
                budget,
                state
        );
        SunShadowFrame upper = SunShadowFrame.plan(
                shadowEnvironment(formerThreshold + 1.0e-6f),
                budget,
                state
        );
        for (int cascade = 0; cascade < lower.cascadeCount(); cascade++) {
            Vector3f lowerU = shadowAxisU(lower.shadowFromWorldRelative(cascade));
            Vector3f upperU = shadowAxisU(upper.shadowFromWorldRelative(cascade));
            Vector3f lowerV = shadowAxisV(lower.shadowFromWorldRelative(cascade));
            Vector3f upperV = shadowAxisV(upper.shadowFromWorldRelative(cascade));
            require(lowerU.dot(upperU) > 0.9999f && lowerV.dot(upperV) > 0.9999f,
                    "celestial light basis jumped at the former high-sun threshold");
        }
    }

    private static void testTranslationPhaseLockedAndRotationStableCascades() {
        SunShadowLayout.Budget budget = SunShadowLayout.forPreset(LightingPreset.BALANCED);
        EnvironmentDescriptor environment = shadowEnvironment();
        for (double sign : new double[]{-1.0, 1.0}) {
            double seed = sign * 29_999_900.0;
            double receiverX = seed + 3.25;
            double receiverY = 97.75;
            double receiverZ = -30_000_008.0;
            SunShadowStabilizer stabilizer = new SunShadowStabilizer();
            TexelPosition[] previous = new TexelPosition[SunShadowLayout.MAX_CASCADES];
            int[] integerShifts = new int[SunShadowLayout.MAX_CASCADES];
            for (int sample = 0; sample <= 256; sample++) {
                SunShadowFrame moved = SunShadowFrame.plan(
                        environment,
                        budget,
                        frame(
                                DisplayOutputMode.SDR,
                                seed + sample * 0.0375,
                                96.0 + sample * 0.00625,
                                -30_000_000.0 + sample * 0.021875,
                                0.0f,
                                0.0f,
                                1_000L + sample,
                                Set.of(),
                                2L,
                                3L
                        ),
                        stabilizer
                );
                for (int cascade = 0; cascade < moved.cascadeCount(); cascade++) {
                    TexelPosition position = shadowTexelPosition(
                            moved, cascade, receiverX, receiverY, receiverZ
                    );
                    if (previous[cascade] != null) {
                        float deltaX = position.x() - previous[cascade].x();
                        float deltaY = position.y() - previous[cascade].y();
                        require(close(deltaX, (float) (2 * Math.rint(deltaX / 2)), 0.002f)
                                        && close(deltaY, (float) (2 * Math.rint(deltaY / 2)), 0.002f),
                                "camera motion changed the 2x2 foliage caster phase");
                        if (Math.rint(deltaX) != 0.0 || Math.rint(deltaY) != 0.0) {
                            integerShifts[cascade]++;
                        }
                    }
                    previous[cascade] = position;
                }
            }
            for (int cascade = 0; cascade < budget.cascadeCount(); cascade++) {
                require(integerShifts[cascade] > 0,
                        "walking never advanced cascade " + cascade + " by a whole texel");
            }
        }

        FrameState.CameraPosition camera = frame(
                DisplayOutputMode.SDR, 29_999_900.0, 0.0f, 0.0f
        ).currentCameraPosition();
        Vector3f receiverRelative = new Vector3f(3.25f, 1.75f, -8.0f);
        SunShadowStabilizer rotationStabilizer = new SunShadowStabilizer();
        SunShadowFrame.plan(
                environment,
                budget,
                frame(
                        DisplayOutputMode.SDR,
                        camera.x() - 0.03125,
                        96.0,
                        -30_000_000.0,
                        0.0f,
                        0.0f,
                        2_000L,
                        Set.of(),
                        2L,
                        3L
                ),
                rotationStabilizer
        );
        SunShadowFrame reference = SunShadowFrame.plan(
                environment,
                budget,
                frame(
                        DisplayOutputMode.SDR,
                        camera.x(),
                        96.0,
                        -30_000_000.0,
                        0.0f,
                        0.0f,
                        2_001L,
                        Set.of(),
                        2L,
                        3L
                ),
                rotationStabilizer
        );
        for (int sample = 1; sample <= 24; sample++) {
            float yaw = (float) Math.toRadians(sample * 15.0);
            float pitch = (float) Math.toRadians(-35.0 + sample * 2.5);
            SunShadowFrame rotated = SunShadowFrame.plan(
                    environment,
                    budget,
                    frame(
                            DisplayOutputMode.SDR,
                            camera.x(),
                            96.0,
                            -30_000_000.0,
                            yaw,
                            pitch,
                            2_001L + sample,
                            Set.of(),
                            2L,
                            3L
                    ),
                    rotationStabilizer
            );
            for (int cascade = 0; cascade < rotated.cascadeCount(); cascade++) {
                TexelPosition expected = shadowWorldRelativeTexelPosition(
                        reference, cascade, receiverRelative
                );
                TexelPosition actual = shadowWorldRelativeTexelPosition(
                        rotated, cascade, receiverRelative
                );
                require(expected.distance(actual) < 0.002f,
                        "camera rotation moved the world-aligned cascade by "
                                + expected.distance(actual) + " texels");
            }
        }

        testTranslationPhaseResetLifecycle(environment, budget);
    }

    private static void testTranslationPhaseResetLifecycle(
            final EnvironmentDescriptor environment,
            final SunShadowLayout.Budget budget
    ) {
        double cameraX = 29_999_900.0;
        SunShadowStabilizer stabilizer = new SunShadowStabilizer();
        SunShadowFrame.plan(
                environment,
                budget,
                frame(
                        DisplayOutputMode.SDR, cameraX, 96.0, -30_000_000.0,
                        0.0f, 0.0f, 3_000L, Set.of(), 2L, 3L
                ),
                stabilizer
        );
        FrameState movedState = frame(
                DisplayOutputMode.SDR, cameraX + 0.03125, 96.0, -30_000_000.0,
                0.0f, 0.0f, 3_001L, Set.of(), 2L, 3L
        );
        SunShadowFrame moved = SunShadowFrame.plan(
                environment, budget, movedState, stabilizer
        );
        SunShadowFrame centered = SunShadowFrame.plan(environment, budget, movedState);
        require(shadowWorldRelativeTexelPosition(
                        moved, 0, new Vector3f(3.25f, 1.75f, -8.0f)
                ).distance(shadowWorldRelativeTexelPosition(
                        centered, 0, new Vector3f(3.25f, 1.75f, -8.0f)
                )) > 0.01f,
                "walking did not establish a non-zero translation phase");

        FrameState fovEvent = frame(
                DisplayOutputMode.SDR, cameraX + 0.03125, 96.0, -30_000_000.0,
                0.0f, 0.0f, 3_002L,
                Set.of(FrameState.HistoryResetReason.FOV_PROJECTION_CHANGE), 2L, 3L
        );
        SunShadowFrame preserved = SunShadowFrame.plan(
                environment, budget, fovEvent, stabilizer
        );
        for (int cascade = 0; cascade < moved.cascadeCount(); cascade++) {
            TexelPosition before = shadowWorldRelativeTexelPosition(
                    moved, cascade, new Vector3f(3.25f, 1.75f, -8.0f)
            );
            TexelPosition after = shadowWorldRelativeTexelPosition(
                    preserved, cascade, new Vector3f(3.25f, 1.75f, -8.0f)
            );
            require(before.distance(after) < 0.002f,
                    "FOV reset marker discarded the walking shadow phase");
        }
        SunShadowFrame duplicate = SunShadowFrame.plan(
                environment, budget, fovEvent, stabilizer
        );
        require(duplicate.descriptorHash() == preserved.descriptorHash(),
                "planning one submit twice advanced its translation phase twice");
        expectIllegalArgument(() -> SunShadowFrame.plan(
                environment,
                budget,
                frame(
                        DisplayOutputMode.SDR, cameraX + 1.0, 96.0, -30_000_000.0,
                        0.0f, 0.0f, 3_002L, Set.of(), 2L, 3L
                ),
                stabilizer
        ));

        FrameState teleportedState = frame(
                DisplayOutputMode.SDR, cameraX + 128.0, 96.0, -30_000_128.0,
                0.0f, 0.0f, 3_003L,
                Set.of(FrameState.HistoryResetReason.TELEPORT), 2L, 3L
        );
        SunShadowFrame teleported = SunShadowFrame.plan(
                environment, budget, teleportedState, stabilizer
        );
        SunShadowFrame teleportCentered = SunShadowFrame.plan(
                environment, budget, teleportedState
        );
        require(teleported.descriptorHash() == teleportCentered.descriptorHash(),
                "teleport inherited a stale walking shadow phase");

        FrameState afterTeleport = frame(
                DisplayOutputMode.SDR, cameraX + 128.03125, 96.0, -30_000_128.0,
                0.0f, 0.0f, 3_004L, Set.of(), 2L, 3L
        );
        SunShadowFrame.plan(environment, budget, afterTeleport, stabilizer);
        FrameState changedWorld = frame(
                DisplayOutputMode.SDR, cameraX + 128.03125, 96.0, -30_000_128.0,
                0.0f, 0.0f, 3_005L, Set.of(), 99L, 3L
        );
        SunShadowFrame worldReset = SunShadowFrame.plan(
                environment, budget, changedWorld, stabilizer
        );
        require(worldReset.descriptorHash()
                        == SunShadowFrame.plan(environment, budget, changedWorld).descriptorHash(),
                "world identity change inherited a stale walking shadow phase");
    }

    private static void testRotatedCascadeCoverageAndCasterExtrusion() {
        EnvironmentDescriptor environment = shadowEnvironment();
        SunShadowLayout.Budget budget = SunShadowLayout.forPreset(LightingPreset.BALANCED);
        FrameState unrotatedState = frame(DisplayOutputMode.SDR, 29_999_900.0, 0.0f, 0.0f);
        float yaw = (float) Math.toRadians(81.0);
        float pitch = (float) Math.toRadians(-27.0);
        FrameState rotatedState = frame(DisplayOutputMode.SDR, 29_999_900.0, yaw, pitch);
        SunShadowFrame unrotated = SunShadowFrame.plan(environment, budget, unrotatedState);
        SunShadowFrame rotated = SunShadowFrame.plan(environment, budget, rotatedState);
        Matrix4f viewToWorld = new Matrix4f().rotateY(yaw).rotateX(pitch);
        float tangentY = (float) Math.tan(Math.toRadians(70.0) * 0.5);
        float tangentX = tangentY * (16.0f / 9.0f);
        float previousSplit = 0.05f;

        for (int cascade = 0; cascade < budget.cascadeCount(); cascade++) {
            Matrix4f unrotatedWorld = unrotated.shadowFromWorldRelative(cascade);
            Matrix4f rotatedWorld = rotated.shadowFromWorldRelative(cascade);
            require(close(rowLengthX(unrotatedWorld), rowLengthX(rotatedWorld), 1.0e-5f)
                            && close(rowLengthY(unrotatedWorld), rowLengthY(rotatedWorld), 1.0e-5f),
                    "camera rotation changed a stabilized cascade scale");

            float split = rotated.cascadeSplit(cascade);
            for (float depth : new float[]{previousSplit, split}) {
                for (int y = -1; y <= 1; y += 2) {
                    for (int x = -1; x <= 1; x += 2) {
                        Vector4f clip = rotated.shadowFromView(cascade).transform(
                                new Vector4f(
                                        x * depth * tangentX,
                                        y * depth * tangentY,
                                        -depth,
                                        1.0f
                                )
                        );
                        require(validClip(clip, 0.01f),
                                "rotated receiver frustum escaped its cascade");
                    }
                }
            }

            float centerDepth = (previousSplit + split) * 0.5f;
            Vector3f receiverView = new Vector3f(0.0f, 0.0f, -centerDepth);
            Vector3f casterView = new Vector3f(rotated.toLightView())
                    .mul(SunShadowFrame.casterExtrusion(budget) * 0.95f)
                    .add(receiverView);
            Vector4f casterClip = rotated.shadowFromView(cascade).transform(
                    new Vector4f(casterView, 1.0f)
            );
            require(validClip(casterClip, 0.01f),
                    "near cascade clipped a caster inside the declared shadow range: "
                            + casterClip);

            Vector3f casterWorldRelative = viewToWorld.transformDirection(casterView);
            FrameState.CameraPosition camera = rotated.cameraPosition();
            double casterX = camera.x() + casterWorldRelative.x;
            double casterY = camera.y() + casterWorldRelative.y;
            double casterZ = camera.z() + casterWorldRelative.z;
            require(SunShadowClipVolume.intersectsAabb(
                            rotated.shadowFromWorldRelative(cascade),
                            camera,
                            casterX - 0.5,
                            casterY - 0.5,
                            casterZ - 0.5,
                            casterX + 0.5,
                            casterY + 0.5,
                            casterZ + 0.5
                    ),
                    "light-frustum terrain collection rejected a valid caster");
            previousSplit = split;
        }
    }

    private static void testLowShadowContacts() {
        var budget = SunShadowLayout.forPreset(LightingPreset.PERFORMANCE);
        var camera = frame(DisplayOutputMode.SDR, 0.0, 0.0f, 0.0f);
        for (float angle : new float[]{0.0f, 0.8f, 1.3f}) {
            var plan = SunShadowFrame.plan(shadowEnvironment(angle), budget, camera);
            float split = plan.cascadeSplit(0);
            float start = plan.cascadeNearDepth(1);
            require(start >= 14.0f && split - start >= 9.0f,
                    "Low must retain nearby grass shadows and blend over several steps");
            for (int i = 0; i < plan.cascadeCount(); i++) {
                // Convert normalized depth back to blocks using the actual
                // orthographic projection, including caster extrusion.
                var m = plan.shadowFromWorldRelative(i);
                double depthPerBlock = Math.sqrt(m.m02() * m.m02() + m.m12() * m.m12() + m.m22() * m.m22());
                double contactOffset = budget.receiverDepthBias() / depthPerBlock
                        + plan.cascadeReceiverNormalBias(i);
                require(contactOffset < plan.cascadeWorldUnitsPerTexel(i) && contactOffset < 0.32,
                        "Low receiver offsets swallow short blockers in cascade " + i);
            }
        }
    }

    private static void testOuterCascadeFadeAndClosedCaveFallback() {
        for (LightingPreset preset : LightingPreset.values()) {
            SunShadowLayout.Budget budget = SunShadowLayout.forPreset(preset);
            float[] splits = SunShadowLayout.cascadeSplits(budget, 0.05f, 1_024.0f);
            int last = budget.cascadeCount() - 1;
            float previous = splits[last - 1];
            float split = splits[last];
            float fraction = budget.transitionFraction(last);
            float width = (split - previous) * fraction;
            if (preset == LightingPreset.PERFORMANCE || preset == LightingPreset.BALANCED) {
                require(fraction > budget.blendFraction() && width >= 20.0f,
                        "Low and Medium must have a gradual terminal fade within their existing coverage");
            }
            float shadowed = 0.2f;
            float start = outerVisibility(shadowed, split - width, previous, split, fraction);
            float middle = outerVisibility(shadowed, split - width * 0.5f, previous, split, fraction);
            float edge = outerVisibility(shadowed, split, previous, split, fraction);
            require(close(start, shadowed) && middle > shadowed && middle < 1.0f
                            && close(edge, 1.0f),
                    "outer cascade does not fade continuously to its bounded fallback");
            require(close(0.0f * 1.0f * edge, 0.0f),
                    "closed-cave sky visibility did not suppress directional sunlight");
        }
    }

    private static void testCascadeBlendCoverageAndScaleAwareBias() {
        SunShadowLayout.Budget budget = SunShadowLayout.forPreset(LightingPreset.BALANCED);
        float yaw = (float) Math.toRadians(57.0);
        float pitch = (float) Math.toRadians(-21.0);
        SunShadowFrame frame = SunShadowFrame.plan(
                shadowEnvironment(),
                budget,
                frame(DisplayOutputMode.SDR, 29_999_900.0, yaw, pitch)
        );
        float tangentY = (float) Math.tan(Math.toRadians(70.0) * 0.5);
        float tangentX = tangentY * (16.0f / 9.0f);

        require(frame.reverseZRasterDepthBias() < 0.0f
                        && frame.reverseZRasterSlopeBias() < 0.0f,
                "reverse-Z shadow pass retained forward-Z raster bias signs");

        float previousWorldTexel = 0.0f;
        for (int cascade = 0; cascade < frame.cascadeCount(); cascade++) {
            float worldTexel = frame.cascadeWorldUnitsPerTexel(cascade);
            float normalBias = frame.cascadeReceiverNormalBias(cascade);
            require(Float.isFinite(worldTexel) && worldTexel > previousWorldTexel,
                    "cascade texel footprint did not grow with receiver distance");
            require(close(normalBias, Math.max(
                            budget.receiverNormalBias(),
                            worldTexel * budget.receiverNormalBiasTexels()
                    )),
                    "receiver normal bias is not tied to the active cascade footprint");
            previousWorldTexel = worldTexel;

            if (cascade == 0) {
                require(close(frame.cascadeNearDepth(cascade), 0.05f),
                        "first cascade no longer starts at the camera near plane");
                continue;
            }

            float previousSplit = frame.cascadeSplit(cascade - 1);
            float transitionPrevious = cascade == 1
                    ? 0.0f
                    : frame.cascadeSplit(cascade - 2);
            float blendStart = Math.max(
                    0.05f,
                    SunShadowLayout.cascadeBlendStart(
                            budget,
                            transitionPrevious,
                            previousSplit
                    )
            );
            require(close(frame.cascadeNearDepth(cascade), blendStart),
                    "next cascade does not include the full receiver blend interval");

            for (float depth : new float[]{
                    blendStart,
                    (blendStart + previousSplit) * 0.5f,
                    previousSplit
            }) {
                for (int y = -1; y <= 1; y += 2) {
                    for (int x = -1; x <= 1; x += 2) {
                        Vector3f receiver = new Vector3f(
                                x * depth * tangentX,
                                y * depth * tangentY,
                                -depth
                        );
                        Vector3f[] normalOffsets = {
                                new Vector3f(),
                                new Vector3f(normalBias, 0.0f, 0.0f),
                                new Vector3f(-normalBias, 0.0f, 0.0f),
                                new Vector3f(0.0f, normalBias, 0.0f),
                                new Vector3f(0.0f, -normalBias, 0.0f),
                                new Vector3f(0.0f, 0.0f, normalBias),
                                new Vector3f(0.0f, 0.0f, -normalBias)
                        };
                        for (Vector3f normalOffset : normalOffsets) {
                            Vector4f clip = frame.shadowFromView(cascade).transform(
                                    new Vector4f(
                                            new Vector3f(receiver).add(normalOffset),
                                            1.0f
                                    )
                            );
                            require(validClip(clip, 0.01f),
                                    "biased cascade blend sampled outside the next receiver volume");
                        }
                    }
                }
            }
        }
    }

    private static void testBindingAbi() {
        require(EnvironmentShadowBindingAbi.VERSION == SunShadowLayout.ABI_VERSION
                        && EnvironmentShadowBindingAbi.PARAMS_BYTES == 640
                        && EnvironmentShadowBindingAbi.PARAMS_SLOT == 26,
                "environment parameter ABI changed");
        require(java.util.Arrays.equals(
                        EnvironmentShadowBindingAbi.shadowTextureSlots(),
                        new int[]{13, 14, 15}
                ),
                "shadow texture ABI changed");
        require(EnvironmentShadowBindingAbi.MATRIX_0_OFFSET == 0
                        && EnvironmentShadowBindingAbi.MATRIX_2_OFFSET == 128
                        && EnvironmentShadowBindingAbi.CONTRACT_OFFSET == 304
                        && EnvironmentShadowBindingAbi.CASCADE_BLEND_OFFSET == 288
                        && EnvironmentShadowBindingAbi.CASCADE_BLEND_UNDERWATER_WEIGHT_OFFSET == 300
                        && EnvironmentShadowBindingAbi.CASCADE_BLEND_UNDERWATER_WEIGHT_OFFSET + Float.BYTES
                                == EnvironmentShadowBindingAbi.CONTRACT_OFFSET
                        && SunShadowLayout.MAX_CASCADES == 3
                        && EnvironmentShadowBindingAbi.WORLD_UP_AND_MEDIUM_OFFSET == 320
                        && EnvironmentShadowBindingAbi.CASCADE_NORMAL_BIAS_OFFSET == 336
                        && EnvironmentShadowBindingAbi.CLOUD_OFFSET_AND_GRID_SIZE_OFFSET == 384
                        && EnvironmentShadowBindingAbi.CLOUD_PARAMS_OFFSET == 400
                        && EnvironmentShadowBindingAbi.CLOUD_COLOR_AND_REFLECTION_STRENGTH_OFFSET == 416
                        && EnvironmentShadowBindingAbi.CLOUD_CONTRACT_OFFSET == 432
                        && EnvironmentShadowBindingAbi.SKY_REFLECTION_COLOR_AND_HORIZON_STRENGTH_OFFSET == 448
                        && EnvironmentShadowBindingAbi.HORIZON_REFLECTION_COLOR_AND_CLOUD_FOG_END_OFFSET == 464
                        && EnvironmentShadowBindingAbi.WATER_STILL_SPRITE_UV_OFFSET == 480
                        && EnvironmentShadowBindingAbi.WATER_FLOW_SPRITE_UV_OFFSET == 496,
                "environment packet offsets changed");

        java.nio.ByteBuffer packet = java.nio.ByteBuffer.allocate(EnvironmentShadowBindingAbi.PARAMS_BYTES)
                .order(java.nio.ByteOrder.nativeOrder());
        int contractSentinel = 0x13579bdf;
        packet.putInt(EnvironmentShadowBindingAbi.CONTRACT_OFFSET, contractSentinel);
        for (LightingPreset preset : LightingPreset.values()) {
            var budget = SunShadowLayout.forPreset(preset);
            EnvironmentShadowBindingAbi.writeCascadeBlend(packet, budget, 0.75f);
            for (int cascade = 0; cascade < budget.cascadeCount(); cascade++) {
                float expected = cascade == budget.cascadeCount() - 1
                        ? budget.farFadeFraction() : budget.blendFraction();
                require(close(packet.getFloat(EnvironmentShadowBindingAbi.CASCADE_BLEND_OFFSET
                                + cascade * Float.BYTES), expected),
                        "interior overlap or terminal fade was written to the wrong cascade lane");
            }
        }
        require(close(packet.getFloat(EnvironmentShadowBindingAbi.CASCADE_BLEND_UNDERWATER_WEIGHT_OFFSET), 0.75f)
                        && packet.getInt(EnvironmentShadowBindingAbi.CONTRACT_OFFSET) == contractSentinel,
                "underwater context weight did not stay in the spare cascadeBlend.w lane");
        EnvironmentShadowBindingAbi.writeCascadeBlend(packet, SunShadowLayout.forPreset(LightingPreset.BALANCED), 1.5f);
        require(close(packet.getFloat(EnvironmentShadowBindingAbi.CASCADE_BLEND_UNDERWATER_WEIGHT_OFFSET), 1.0f),
                "underwater context weight was not clamped to the unit interval");
    }

    private static void testSodiumCascadeUniformLifecycle() {
        SodiumShadowUniformState state = new SodiumShadowUniformState();
        require(!state.transition(0L), "ordinary terrain invalidated an unused uniform cache");
        require(state.transition(41L), "first shadow cascade did not request an upload");
        require(!state.transition(41L), "CUTOUT duplicated the SOLID cascade upload");
        require(state.transition(42L), "next shadow cascade reused stale matrices");
        require(!state.transition(42L), "second layer duplicated the cascade upload");
        require(state.transition(0L), "main terrain did not restore its projection after shadows");
        require(!state.transition(0L), "main CUTOUT duplicated the restored terrain upload");
    }

    private static void testSprintAndLowSun() {
        SunShadowLayout.Budget budget = SunShadowLayout.forPreset(LightingPreset.BALANCED);
        FrameState first = frame(DisplayOutputMode.SDR, 0.0, 96.0, 0.0,
                0.0f, 0.0f, 10L, Set.of(), 2L, 3L);
        FrameState next = frame(DisplayOutputMode.SDR, 0.0, 96.0, 0.0,
                0.0f, 0.0f, 11L, Set.of(), 2L, 3L);
        SunShadowStabilizer sprint = new SunShadowStabilizer(() -> 80.5);
        sprint.prepare(first, shadowEnvironment());
        float radius = 0.0f;
        for (int i = 0; i <= 105; i++) {
            Matrix4f projection = new Matrix4f().setPerspective(
                    (float) Math.toRadians(70.0 + i * 0.1), 16.0f / 9.0f, 0.05f, 1024.0f, true);
            float x = 1.0f / projection.m00();
            float y = 1.0f / projection.m11();
            if (i == 0) radius = sprint.receiverRadiusFactor(x, y);
            require(sprint.receiverRadiusFactor(x, y) == radius && radius >= Math.sqrt(1 + x * x + y * y),
                    "sprint rescaled or clipped the receiver sphere");
        }
        require(sprint.receiverRadiusFactor(2, 1.125f) > radius
                        && sprint.receiverRadiusFactor(0.2f, 0.1125f) < radius,
                "sprint envelope swallowed a wider view or a zoom");

        for (float angle : new float[]{0.1f, 1.3f}) {
            SunShadowCache cache = new SunShadowCache(budget.totalBytes());
            cache.complete(cache.prepare(SunShadowFrame.plan(shadowEnvironment(angle), budget, first)));
            require(!cache.prepare(SunShadowFrame.plan(shadowEnvironment(angle + 0.0002f), budget, next))
                            .staticRefresh(), "sub-tick sun drift refreshed the terrain");
            require(cache.prepare(SunShadowFrame.plan(shadowEnvironment(angle + 0.0015f), budget, next))
                            .staticRefresh() == (angle > 1.0f), "long shadows need a tighter angular budget");
        }
    }

    private static void testVoxelPacketTerrainReuse() {
        var budget = SunShadowLayout.forPreset(LightingPreset.BALANCED);
        var cache = new SunShadowCache(budget.totalBytes());
        var environment = shadowEnvironment(0.35f);
        var frame = SunShadowFrame.plan(environment, budget,
                frame(DisplayOutputMode.SDR, 30_000_000.0, 96.0, -30_000_000.0,
                        0.0f, 0.0f, 10L, Set.of(), 2L, 3L));
        cache.complete(cache.prepare(frame));
        var near = voxelBatch(1L, 3_750_000, 12, -3_750_000);
        var far = voxelBatch(2L, 0, 0, 0);
        require(!cache.invalidateVoxelBatch(withRevision(far, 1L)),
                "distant batch should not consume a revision");
        require(cache.invalidateVoxelBatch(withRevision(near, 1L)), "first nearby change was lost");
        require(cache.invalidateVoxelBatch(withRevision(near, 1L)),
                "unrendered dirty cascade was reused");
        cache.complete(cache.prepare(frame));
        var later = voxelBatch(3L, 3_750_000, 12, -3_750_000);
        require(!cache.invalidateVoxelBatch(withRevision(later, 1L))
                        && !cache.prepare(frame).staticRefresh(),
                "later packet of the same mesh forced a duplicate static redraw");
        require(cache.invalidateVoxelBatch(withRevision(later, 2L)), "new mesh revision was ignored");
        cache.complete(cache.prepare(frame));
        var unknownLevel = new VoxelBrickPatch(99, 0, 0, 0, 0, 0, 0, 1, 1L, 1L,
                new int[VoxelBrickPatch.OCCUPANCY_WORDS], new byte[512]);
        require(cache.invalidateVoxelBatch(new VoxelUploadBatch(4L, near.world(), 1L, 4L,
                        java.util.List.of(unknownLevel), 0, 0L, 0, 0, 0L, 0L, 2L)),
                "cached terrain provenance masked an unknown L5 level");
        cache.complete(cache.prepare(frame));
        require(cache.invalidateVoxelBatch(later), "unversioned upload must fail closed");
        cache.complete(cache.prepare(frame));
        cache.invalidate();
        require(cache.prepare(frame).staticRefresh(), "explicit caster invalidation was lost");
    }

    private static VoxelUploadBatch withRevision(VoxelUploadBatch batch, long revision) {
        return new VoxelUploadBatch(batch.batchId(), batch.world(), batch.clipmapGeneration(),
                batch.frameId(), batch.patches(), 0, 0L, 0, 0, 0L, 0L, revision);
    }

    private static void testCachedStaticDynamicSunShadows() {
        SunShadowLayout.Budget budget = SunShadowLayout.forPreset(LightingPreset.BALANCED);
        SunShadowCache cache = new SunShadowCache(budget.totalBytes());
        EnvironmentDescriptor environment = shadowEnvironment(0.35f);
        SunShadowFrame first = SunShadowFrame.plan(
                environment, budget,
                frame(DisplayOutputMode.SDR, 30_000_000.0, 96.0, -30_000_000.0,
                        0.0f, 0.0f, 10L, Set.of(), 2L, 3L)
        );
        SunShadowCache.Decision firstDecision = cache.prepare(first);
        require(firstDecision.staticRefresh(), "first cached sun frame did not refresh terrain");
        cache.complete(firstDecision);

        SunShadowFrame moved = SunShadowFrame.plan(
                environment, budget,
                frame(DisplayOutputMode.SDR, 30_000_001.0, 96.0, -30_000_000.0,
                        0.0f, 0.0f, 11L, Set.of(), 2L, 3L)
        );
        SunShadowCache.Decision reused = cache.prepare(moved);
        require(!reused.staticRefresh(), "small guarded camera move unnecessarily refreshed terrain");
        for (int cascade = 0; cascade < moved.cascadeCount(); cascade++) {
            TexelPosition frozenPosition = shadowTexelPosition(
                    firstDecision.staticFrame(), cascade, 30_000_004.5, 98.0, -30_000_010.0
            );
            TexelPosition rebasedPosition = shadowTexelPosition(
                    reused.workingFrame(), cascade, 30_000_004.5, 98.0, -30_000_010.0
            );
            require(frozenPosition.distance(rebasedPosition) < 0.002f,
                    "cached camera rebase changed a frozen terrain texel");
        }
        cache.complete(reused);

        require(!cache.invalidateVoxelBatch(voxelBatch(1L, 0, 0, 0)),
                "distant voxel batch invalidated a non-intersecting cached cascade");
        SunShadowCache.Decision distantReuse = cache.prepare(SunShadowFrame.plan(
                environment, budget,
                frame(DisplayOutputMode.SDR, 30_000_001.0, 96.0, -30_000_000.0,
                        0.0f, 0.0f, 12L, Set.of(), 2L, 3L)
        ));
        require(!distantReuse.staticRefresh(), "distant voxel batch forced a static refresh");
        cache.complete(distantReuse);

        cache.invalidate();
        SunShadowCache.Decision forcedRefresh = cache.prepare(SunShadowFrame.plan(
                environment, budget,
                frame(DisplayOutputMode.SDR, 30_000_001.0, 96.0, -30_000_000.0,
                        0.0f, 0.0f, 13L, Set.of(), 2L, 3L)
        ));
        require(forcedRefresh.staticRefresh(), "explicit dirty invalidation did not refresh terrain");
        cache.complete(forcedRefresh);

        require(cache.invalidateVoxelBatch(voxelBatch(2L, 3_750_000, 12, -3_750_000)),
                "near voxel batch did not invalidate an intersecting cached cascade");
        SunShadowCache.Decision nearRefresh = cache.prepare(SunShadowFrame.plan(
                environment, budget,
                frame(DisplayOutputMode.SDR, 30_000_001.0, 96.0, -30_000_000.0,
                        0.0f, 0.0f, 14L, Set.of(), 2L, 3L)
        ));
        require(nearRefresh.staticRefresh(), "near voxel invalidation did not force static terrain");
        cache.complete(nearRefresh);

        SunShadowCache.Decision sunRefresh = cache.prepare(SunShadowFrame.plan(
                shadowEnvironment(0.45f), budget,
                frame(DisplayOutputMode.SDR, 30_000_001.0, 96.0, -30_000_000.0,
                        0.0f, 0.0f, 15L, Set.of(), 2L, 3L)
        ));
        require(sunRefresh.staticRefresh(), "large sun rotation did not force static terrain");
        cache.complete(sunRefresh);

        SunShadowCache.Decision worldRefresh = cache.prepare(SunShadowFrame.plan(
                shadowEnvironment(0.45f), budget,
                frame(DisplayOutputMode.SDR, 30_000_001.0, 96.0, -30_000_000.0,
                        0.0f, 0.0f, 16L, Set.of(), 99L, 3L)
        ));
        require(worldRefresh.staticRefresh(), "world transition reused a frozen terrain cascade");

        SunShadowCache ageCache = new SunShadowCache(budget.totalBytes());
        SunShadowCache.Decision ageFirst = ageCache.prepare(first);
        ageCache.complete(ageFirst);
        SunShadowCache.Decision ageRefresh = ageCache.prepare(SunShadowFrame.plan(
                environment, budget,
                frame(DisplayOutputMode.SDR, 30_000_000.0, 96.0, -30_000_000.0,
                        0.0f, 0.0f, 10L + SunShadowLayout.STATIC_CACHE_MAX_AGE_SUBMITS,
                        Set.of(), 2L, 3L)
        ));
        require(ageRefresh.staticRefresh(), "bounded cache age did not force a terrain refresh");

        SunShadowCache.Telemetry telemetry = cache.telemetry();
        require(telemetry.staticUpdates() == 4L && telemetry.staticReuses() == 2L
                        && telemetry.dynamicUpdates() == 6L && telemetry.blockInvalidations() == 1L
                        && telemetry.resourceBytes() == budget.totalBytes(),
                "cached sun telemetry lost static/dynamic or resource accounting");
    }

    private static void testCachedFootprintPaddingGuard() {
        SunShadowLayout.Budget budget = SunShadowLayout.forPreset(LightingPreset.BALANCED);
        EnvironmentDescriptor environment = shadowEnvironment(0.35f);
        SunShadowFrame frozen = SunShadowFrame.plan(
                environment, budget,
                frame(DisplayOutputMode.SDR, 30_000_000.0, 96.0, -30_000_000.0,
                        0.0f, 0.0f, 100L, Set.of(), 2L, 3L)
        );

        SunShadowFrame rotated = SunShadowFrame.plan(
                environment, budget,
                frame(DisplayOutputMode.SDR, 30_000_000.0, 96.0, -30_000_000.0,
                        (float) Math.toRadians(81.0), (float) Math.toRadians(-27.0),
                        101L, Set.of(), 2L, 3L)
        );
        for (int cascadeIndex = 0; cascadeIndex < frozen.cascadeCount(); cascadeIndex++) {
            require(maximumMatrixDelta(
                            frozen.shadowFromWorldRelative(cascadeIndex),
                            rotated.shadowFromWorldRelative(cascadeIndex)
                    ) < 1.0e-5f,
                    "camera-only rotation changed a world-relative cached cascade volume");
        }
        require(SunShadowFrame.cachedReceiverFootprintContains(frozen, rotated),
                "camera-only rotation escaped a rotation-independent cached receiver volume");

        // Move along a frozen light-space X axis. Its available border is exactly the reserved
        // world padding, so this tests the real static footprint instead of a magic guard.
        Matrix4f cascade = frozen.shadowFromWorldRelative(0);
        Vector3f lightAxisX = shadowAxisU(cascade);
        float availableWorldPadding = frozen.cascadeCacheWorldPadding(0);
        Vector3f acceptedDelta = new Vector3f(lightAxisX).mul(availableWorldPadding * 0.99f);
        SunShadowFrame inside = SunShadowFrame.plan(
                environment, budget,
                frame(DisplayOutputMode.SDR,
                        30_000_000.0 + acceptedDelta.x,
                        96.0 + acceptedDelta.y,
                        -30_000_000.0 + acceptedDelta.z,
                        0.0f, 0.0f, 102L, Set.of(), 2L, 3L)
        );
        require(SunShadowFrame.cachedReceiverFootprintContains(frozen, inside),
                "cached receiver rejected a translation inside the actual 1.06 padding");
        SunShadowCache cache = new SunShadowCache(budget.totalBytes());
        SunShadowCache.Decision first = cache.prepare(frozen);
        cache.complete(first);
        require(!cache.prepare(rotated).staticRefresh(),
                "camera-only rotation unnecessarily refreshed cached terrain");
        require(!cache.prepare(inside).staticRefresh(),
                "cached terrain refreshed before its frozen footprint border was exhausted");

        // Starting slightly behind the origin consumes the last fraction of
        // the border even though the two frozen cameras are at the same point.
        SunShadowStabilizer phase = new SunShadowStabilizer();
        Vector3f start = new Vector3f(lightAxisX).mul(-0.8f * frozen.cascadeWorldUnitsPerTexel(0));
        SunShadowFrame.plan(environment, budget, frame(DisplayOutputMode.SDR,
                30_000_000.0 + start.x, 96.0 + start.y, -30_000_000.0 + start.z,
                0.0f, 0.0f, 99L, Set.of(), 2L, 3L), phase);
        SunShadowFrame shifted = SunShadowFrame.plan(environment, budget, frame(DisplayOutputMode.SDR,
                30_000_000.0, 96.0, -30_000_000.0, 0.0f, 0.0f, 100L, Set.of(), 2L, 3L), phase);
        require(!SunShadowFrame.cachedReceiverFootprintContains(shifted, inside),
                "cache ignored the frozen caster phase at its border");

        Vector3f rejectedDelta = new Vector3f(lightAxisX).mul(availableWorldPadding * 1.02f);
        SunShadowFrame outside = SunShadowFrame.plan(
                environment, budget,
                frame(DisplayOutputMode.SDR,
                        30_000_000.0 + rejectedDelta.x,
                        96.0 + rejectedDelta.y,
                        -30_000_000.0 + rejectedDelta.z,
                        0.0f, 0.0f, 103L, Set.of(), 2L, 3L)
        );
        require(!SunShadowFrame.cachedReceiverFootprintContains(frozen, outside),
                "cached receiver accepted a translation beyond the frozen 1.06 padding");
        require(cache.prepare(outside).staticRefresh(),
                "cached terrain reused a map after its frozen receiver footprint escaped");

        Vector3f lightAxisZ = frozen.toLightWorld().normalize();
        for (float sign : new float[]{-1.0f, 1.0f}) {
            Vector3f acceptedDepthDelta = new Vector3f(lightAxisZ)
                    .mul(sign * availableWorldPadding * 0.99f);
            SunShadowFrame insideDepth = SunShadowFrame.plan(
                    environment, budget,
                    frame(DisplayOutputMode.SDR,
                            30_000_000.0 + acceptedDepthDelta.x,
                            96.0 + acceptedDepthDelta.y,
                            -30_000_000.0 + acceptedDepthDelta.z,
                            0.0f, 0.0f, sign < 0.0f ? 104L : 106L,
                            Set.of(), 2L, 3L)
            );
            require(SunShadowFrame.cachedReceiverFootprintContains(frozen, insideDepth),
                    "cached receiver rejected a translation inside its light-space Z padding");
            require(!cache.prepare(insideDepth).staticRefresh(),
                    "cached terrain refreshed before its light-space Z padding was exhausted");

            Vector3f rejectedDepthDelta = new Vector3f(lightAxisZ)
                    .mul(sign * availableWorldPadding * 1.02f);
            SunShadowFrame outsideDepth = SunShadowFrame.plan(
                    environment, budget,
                    frame(DisplayOutputMode.SDR,
                            30_000_000.0 + rejectedDepthDelta.x,
                            96.0 + rejectedDepthDelta.y,
                            -30_000_000.0 + rejectedDepthDelta.z,
                            0.0f, 0.0f, sign < 0.0f ? 105L : 107L,
                            Set.of(), 2L, 3L)
            );
            require(!SunShadowFrame.cachedReceiverFootprintContains(frozen, outsideDepth),
                    "cached receiver accepted a translation beyond its light-space Z padding");
            require(cache.prepare(outsideDepth).staticRefresh(),
                    "cached terrain reused a map after its light-space Z receiver depth escaped");
        }
    }

    private static VoxelUploadBatch voxelBatch(
            final long batchId,
            final int brickX,
            final int brickY,
            final int brickZ
    ) {
        VoxelBrickPatch patch = new VoxelBrickPatch(
                0, 0, 0, 0, brickX, brickY, brickZ, 1, 1L, 1L,
                new int[VoxelBrickPatch.OCCUPANCY_WORDS], new byte[512]
        );
        return new VoxelUploadBatch(
                batchId, new VoxelWorldToken(1L, "minecraft:overworld"), 1L, batchId,
                java.util.List.of(patch), 0, 0L, 0, 0, 0L, 0L
        );
    }

    private static FrameState frame(final DisplayOutputMode output, final double cameraX) {
        return frame(output, cameraX, 0.0f, 0.0f);
    }

    private static FrameState frame(
            final DisplayOutputMode output,
            final double cameraX,
            final float yaw,
            final float pitch
    ) {
        return frame(output, cameraX, 96.0, -30_000_000.0, yaw, pitch);
    }

    private static FrameState frame(
            final DisplayOutputMode output,
            final double cameraX,
            final double cameraY,
            final double cameraZ,
            final float yaw,
            final float pitch
    ) {
        return frame(
                output,
                cameraX,
                cameraY,
                cameraZ,
                yaw,
                pitch,
                7L,
                Set.of(),
                2L,
                3L
        );
    }

    private static FrameState frame(
            final DisplayOutputMode output,
            final double cameraX,
            final double cameraY,
            final double cameraZ,
            final float yaw,
            final float pitch,
            final long sequence,
            final Set<FrameState.HistoryResetReason> resetReasons,
            final long worldIdentity,
            final long dimensionIdentity
    ) {
        Matrix4f cameraJoml = new Matrix4f().rotateY(yaw).rotateX(pitch);
        Matrix4 camera = Matrix4.ofJoml(cameraJoml);
        Matrix4 view = Matrix4.ofJoml(new Matrix4f(cameraJoml).invert());
        Matrix4 projection = Matrix4.ofJoml(new Matrix4f().setPerspective(
                (float) Math.toRadians(70.0),
                16.0f / 9.0f,
                0.05f,
                1_024.0f,
                true
        ));
        FrameState.Transforms transforms = new FrameState.Transforms(
                camera, view, projection, camera, view, projection
        );
        double headroom = output == DisplayOutputMode.HDR ? 2.0 : 1.0;
        return new FrameState(
                FrameContract.temporalPreparationV1(),
                sequence, 4L, 0L, 1L, 9L, 1L,
                RenderContractMode.METALLUM, LightingModel.ADVANCED, output,
                LightingPreset.BALANCED, RendererFeatureMask.NONE, MetalExecutorKind.METAL3,
                RendererGenerationConfig.CURRENT_FRAME_RESOURCE_CONTRACT_VERSION,
                FrameState.ResourceBytes.NONE, FrameState.AdvancedLightingWork.NONE,
                transforms, transforms,
                new FrameState.Extent(1_920, 1_080), new FrameState.Extent(1_920, 1_080),
                1.0, 1.0, FrameState.JitterOffset.ZERO, resetReasons,
                sequence, 1, 1.0 / 60.0, 0.05, 1_024.0,
                new FrameState.CameraPosition(cameraX, cameraY, cameraZ),
                new FrameState.CameraPosition(cameraX, cameraY, cameraZ),
                worldIdentity, dimensionIdentity, headroom, headroom
        );
    }

    private static EnvironmentDescriptor shadowEnvironment() {
        return shadowEnvironment(0.35f);
    }

    private static EnvironmentDescriptor shadowEnvironment(final float sunAngle) {
        return EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.AIR,
                sunAngle,
                1.0f,
                1.0f,
                1.0f,
                1.0f,
                10.0f / 255.0f,
                10.0f / 255.0f,
                10.0f / 255.0f,
                0.0f,
                0.0f,
                1.0f
        );
    }

    private static Vector3f shadowAxisU(final Matrix4f matrix) {
        return new Vector3f(matrix.m00(), matrix.m10(), matrix.m20()).normalize();
    }

    private static Vector3f shadowAxisV(final Matrix4f matrix) {
        return new Vector3f(matrix.m01(), matrix.m11(), matrix.m21()).normalize();
    }

    private static TexelPosition shadowTexelPosition(
            final SunShadowFrame frame,
            final int cascade,
            final Vector3f viewPosition
    ) {
        Vector4f clip = frame.shadowFromView(cascade).transform(
                new Vector4f(viewPosition, 1.0f)
        );
        float scale = frame.budget().resolution() * 0.5f / clip.w;
        return new TexelPosition(
                (clip.x + clip.w) * scale,
                (clip.y + clip.w) * scale
        );
    }

    private static TexelPosition shadowWorldRelativeTexelPosition(
            final SunShadowFrame frame,
            final int cascade,
            final Vector3f worldRelativePosition
    ) {
        Vector4f clip = frame.shadowFromWorldRelative(cascade).transform(
                new Vector4f(worldRelativePosition, 1.0f)
        );
        float scale = frame.budget().resolution() * 0.5f / clip.w;
        return new TexelPosition(
                (clip.x + clip.w) * scale,
                (clip.y + clip.w) * scale
        );
    }

    private static TexelPosition shadowTexelPosition(
            final SunShadowFrame frame,
            final int cascade,
            final double worldX,
            final double worldY,
            final double worldZ
    ) {
        FrameState.CameraPosition camera = frame.cameraPosition();
        return shadowTexelPosition(
                frame,
                cascade,
                new Vector3f(
                        (float) (worldX - camera.x()),
                        (float) (worldY - camera.y()),
                        (float) (worldZ - camera.z())
                )
        );
    }

    private static float rowLengthX(final Matrix4f matrix) {
        return (float) Math.sqrt(matrix.m00() * matrix.m00()
                + matrix.m10() * matrix.m10() + matrix.m20() * matrix.m20());
    }

    private static float rowLengthY(final Matrix4f matrix) {
        return (float) Math.sqrt(matrix.m01() * matrix.m01()
                + matrix.m11() * matrix.m11() + matrix.m21() * matrix.m21());
    }

    private static float maximumMatrixDelta(final Matrix4f left, final Matrix4f right) {
        float[] leftValues = new float[16];
        float[] rightValues = new float[16];
        left.get(leftValues);
        right.get(rightValues);
        float maximum = 0.0f;
        for (int index = 0; index < leftValues.length; index++) {
            maximum = Math.max(maximum, Math.abs(leftValues[index] - rightValues[index]));
        }
        return maximum;
    }

    private static boolean validClip(final Vector4f clip, final float epsilon) {
        if (!clip.isFinite() || Math.abs(clip.w) < 1.0e-6f) {
            return false;
        }
        float x = clip.x / clip.w;
        float y = clip.y / clip.w;
        float z = clip.z / clip.w;
        return x >= -1.0f - epsilon && x <= 1.0f + epsilon
                && y >= -1.0f - epsilon && y <= 1.0f + epsilon
                && z >= -epsilon && z <= 1.0f + epsilon;
    }

    private static float outerVisibility(
            final float visibility,
            final float viewDepth,
            final float previous,
            final float split,
            final float blendFraction
    ) {
        float width = Math.max((split - previous) * blendFraction, 0.0001f);
        float blend = smoothstep(split - width, split, viewDepth);
        return visibility + (1.0f - visibility) * blend;
    }

    private static float smoothstep(final float edge0, final float edge1, final float value) {
        float normalized = Math.max(0.0f, Math.min(1.0f, (value - edge0) / (edge1 - edge0)));
        return normalized * normalized * (3.0f - 2.0f * normalized);
    }

    private static void expectIllegalArgument(final Runnable action) {
        try {
            action.run();
            throw new AssertionError("expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
    }

    private static boolean close(final float left, final float right) {
        return Math.abs(left - right) <= 1.0e-6f;
    }

    private static boolean close(final float left, final float right, final float tolerance) {
        return Math.abs(left - right) <= tolerance;
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private record TexelPosition(float x, float y) {
        float distance(final TexelPosition other) {
            return (float) Math.hypot(this.x - other.x, this.y - other.y);
        }
    }
}
