package com.metallum.client.metal.render;

import com.metallum.client.lighting.reflection.WaterReflectionConfig;
import com.metallum.client.renderer.style.VisualStyle;
import com.metallum.client.renderer.style.VisualStyleRuntime;
import com.metallum.client.lighting.reflection.WaterReflectionMode;
import com.metallum.client.renderer.terrain.WaterVisibilityProof;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.level.material.FogType;

/**
 * Deterministic unit tests for ScreenSpaceReflectionRenderer lifecycle,
 * capture guards, and benchmark activation flags.
 */
public final class ScreenSpaceReflectionRendererTests {
    private ScreenSpaceReflectionRendererTests() {
    }

    public static void main(final String[] args) {
        VisualStyleRuntime.initialize(VisualStyle.VANILLA);
        testShouldCaptureWithModes();
        testCapturePolicyAndSlots();
        testBenchmarkCaptureOnlyOverride();
        testNullSafetyAndGuards();
        testFrameLifecycle();
        testTransmissionAndUnload();
        System.out.println("ScreenSpaceReflectionRendererTests passed successfully.");
    }

    private static void testTransmissionAndUnload() {
        String override = System.getProperty(WaterReflectionConfig.PROPERTY_MODE);
        class Proof implements WaterVisibilityProof {
            int resets;
            int visible;
            public void beginFrame() { resets++; }
            public void onLevelClosed() { visible = -1; }
            public int receivers(int possible) { return visible & possible; }
        }
        Proof proof = new Proof();
        try {
            System.setProperty(WaterReflectionConfig.PROPERTY_MODE, "off");
            WaterHiZReflectionRenderer.setWaterVisibilityProof(proof);
            CameraRenderState camera = new CameraRenderState();
            camera.fogType = FogType.NONE;
            WaterHiZReflectionRenderer.beginFrame(camera);
            require(!WaterHiZReflectionRenderer.needsRefractionBackground()
                            && !WaterHiZReflectionRenderer.hasVisibleGlass(),
                    "a dry scene with no glass needs no transmission snapshot");
            proof.visible = WaterVisibilityProof.GLASS;
            WaterHiZReflectionRenderer.beginFrame(camera);
            require(WaterHiZReflectionRenderer.hasVisibleGlass()
                            && !WaterHiZReflectionRenderer.needsRefractionBackground()
                            && WaterHiZReflectionRenderer.visibleReceiverFlags() == 0,
                    "glass transmission must not depend on water visibility or reflection rays");
            proof.visible = WaterVisibilityProof.WATER;
            WaterHiZReflectionRenderer.beginFrame(camera);
            require(WaterHiZReflectionRenderer.needsRefractionBackground()
                            && !WaterHiZReflectionRenderer.hasVisibleGlass()
                            && WaterHiZReflectionRenderer.visibleReceiverFlags() == 0,
                    "disabling rays must preserve the visible water transmission background");
            proof.visible = 0;
            camera.fogType = FogType.WATER;
            WaterHiZReflectionRenderer.beginFrame(camera);
            require(WaterHiZReflectionRenderer.needsRefractionBackground(), "preserve the submerged camera");
            int beforeClose = proof.resets;
            WaterHiZReflectionRenderer.onLevelClosed();
            require(proof.resets == beforeClose && proof.visible == -1,
                    "level unload must invalidate visibility without walking the outgoing world");
            camera.fogType = FogType.NONE;
            WaterHiZReflectionRenderer.beginFrame(camera);
            require(proof.resets == beforeClose + 1 && WaterHiZReflectionRenderer.hasVisibleGlass()
                            && WaterHiZReflectionRenderer.needsRefractionBackground(),
                    "a fresh world cannot inherit previous visibility proof, unknown must capture");
            proof.visible = 0;
            WaterHiZReflectionRenderer.beginFrame(camera);
            require(!WaterHiZReflectionRenderer.hasVisibleGlass()
                            && !WaterHiZReflectionRenderer.needsRefractionBackground(),
                    "world changes must preserve the visibility backend installed at preflight");
        } finally {
            WaterHiZReflectionRenderer.onLevelClosed();
            WaterHiZReflectionRenderer.setWaterVisibilityProof(null);
            restoreProperty(WaterReflectionConfig.PROPERTY_MODE, override);
            WaterReflectionConfig.resetForTesting();
        }
    }

    private static void testCapturePolicyAndSlots() {
        require(!ScreenSpaceReflectionRenderer.shouldCapture(false, false, false, false),
                "OFF without refraction or diagnostics must not request a scene snapshot");
        require(ScreenSpaceReflectionRenderer.shouldCapture(false, false, true, false),
                "Water refraction must request a scene snapshot independently of SSR");
        require(ScreenSpaceReflectionRenderer.shouldCapture(true, false, false, false),
                "screen-space mode must continue to request its SSR snapshot");
        require(ScreenSpaceReflectionRenderer.shouldCapture(false, false, false, true),
                "capture-only must continue to request a diagnostic snapshot");
        require(ScreenSpaceReflectionRenderer.shouldCapture(false, true, false, false),
                "Geometry continuation requests a snapshot without refraction or standalone SSR");
        require(ScreenSpaceReflectionRenderer.REFRACTION_COLOR_SLOT == 6,
                "refraction color must use the dedicated fragment slot 6");
        require(ScreenSpaceReflectionRenderer.REFRACTION_DEPTH_SLOT == 7,
                "refraction depth must use the dedicated fragment slot 7");
        require(ScreenSpaceReflectionRenderer.REFRACTION_COLOR_SLOT
                        == com.metallum.client.lighting.reflection.geometry.GeometryWaterRefractionShader.COLOR_SLOT,
                "refraction color bind must match the Geometry shader ABI");
        require(ScreenSpaceReflectionRenderer.REFRACTION_DEPTH_SLOT
                        == com.metallum.client.lighting.reflection.geometry.GeometryWaterRefractionShader.DEPTH_SLOT,
                "refraction depth bind must match the Geometry shader ABI");
        require(ScreenSpaceReflectionRenderer.REFRACTION_COLOR_SLOT
                        != com.metallum.client.lighting.shader.PlanarReflectionBindingAbi.TEXTURE_SLOT
                        && com.metallum.client.lighting.shader.PlanarReflectionBindingAbi.CLOUD_CAPTURE_TEXTURE_SLOT == 23,
                "SSR scene color and texture-only cloud capture must not alias Geometry refraction or planar sampling");
        require(ScreenSpaceReflectionRenderer.REFRACTION_DEPTH_SLOT
                        != com.metallum.client.lighting.shader.AdvancedDirectLightingShaderPatcher.REFLECTION_DEPTH_SLOT,
                "refraction depth must not alias the SSR depth slot");
        require(!ScreenSpaceReflectionRenderer.shouldRefuseRefractionCapture(false),
                "Refraction capture may proceed after a refused frame is detached");
        require(ScreenSpaceReflectionRenderer.shouldRefuseRefractionCapture(true),
                "Refraction capture must fail closed when a signed Metal Lab frame is active");
    }

    private static void testShouldCaptureWithModes() {
        String override = System.getProperty(WaterReflectionConfig.PROPERTY_MODE);
        String captureOnly = System.getProperty(ScreenSpaceReflectionRenderer.PROPERTY_CAPTURE_ONLY);
        try {
            System.clearProperty(ScreenSpaceReflectionRenderer.PROPERTY_CAPTURE_ONLY);

            System.setProperty(WaterReflectionConfig.PROPERTY_MODE, "off");
            require(!ScreenSpaceReflectionRenderer.shouldCapture(),
                    "OFF mode must not request scene capture");
            require(!ScreenSpaceReflectionRenderer.isTraceRequested(),
                    "OFF mode must not request screen-space tracing");
            require(!ScreenSpaceReflectionRenderer.isGeometryContinuationRequested(),
                    "OFF mode must not request Geometry continuation");

            VisualStyleRuntime.initialize(VisualStyle.NATURAL);
            require(ScreenSpaceReflectionRenderer.isWaterRefractionRequested()
                            && ScreenSpaceReflectionRenderer.shouldCapture(),
                    "Natural water still captures its refraction background with reflections off");
            require(!ScreenSpaceReflectionRenderer.isTraceRequested()
                            && !ScreenSpaceReflectionRenderer.isTracingEnabled(),
                    "a refraction snapshot must never activate SSR in Off mode");
            VisualStyleRuntime.initialize(VisualStyle.VANILLA);

            System.setProperty(WaterReflectionConfig.PROPERTY_MODE, "voxels");
            require(!ScreenSpaceReflectionRenderer.shouldCapture(),
                    "VOXELS mode must not request SSR scene capture");

            System.setProperty(WaterReflectionConfig.PROPERTY_MODE, "screen_space");
            require(ScreenSpaceReflectionRenderer.shouldCapture(),
                    "SCREEN_SPACE mode must request scene capture");
            require(ScreenSpaceReflectionRenderer.isTraceRequested(),
                    "SCREEN_SPACE mode must request screen-space tracing");
        } finally {
            restoreProperty(WaterReflectionConfig.PROPERTY_MODE, override);
            restoreProperty(ScreenSpaceReflectionRenderer.PROPERTY_CAPTURE_ONLY, captureOnly);
            WaterReflectionConfig.resetForTesting();
        }
    }

    private static void testBenchmarkCaptureOnlyOverride() {
        String override = System.getProperty(WaterReflectionConfig.PROPERTY_MODE);
        String captureOnly = System.getProperty(ScreenSpaceReflectionRenderer.PROPERTY_CAPTURE_ONLY);
        try {
            System.setProperty(WaterReflectionConfig.PROPERTY_MODE, "off");
            System.setProperty(ScreenSpaceReflectionRenderer.PROPERTY_CAPTURE_ONLY, "true");
            require(ScreenSpaceReflectionRenderer.shouldCapture(),
                    "metallum.ssr.capture_only=true must force capture even when mode is OFF");
            require(!ScreenSpaceReflectionRenderer.isTraceRequested(),
                    "capture_only must not make OFF mode request screen-space tracing");
            require(!ScreenSpaceReflectionRenderer.isTracingEnabled(),
                    "capture_only must not activate tracing before or after a capture");

            System.setProperty(ScreenSpaceReflectionRenderer.PROPERTY_CAPTURE_ONLY, "false");
            require(!ScreenSpaceReflectionRenderer.shouldCapture(),
                    "metallum.ssr.capture_only=false with mode=OFF must not capture");
        } finally {
            restoreProperty(WaterReflectionConfig.PROPERTY_MODE, override);
            restoreProperty(ScreenSpaceReflectionRenderer.PROPERTY_CAPTURE_ONLY, captureOnly);
            WaterReflectionConfig.resetForTesting();
        }
    }

    private static void testNullSafetyAndGuards() {
        ScreenSpaceReflectionRenderer.beginFrame();
        require(!ScreenSpaceReflectionRenderer.isCaptureValid(),
                "capture must not be active before any frame passes execute");

        // Null target must fail closed without throwing
        ScreenSpaceReflectionRenderer.captureOpaqueScene(null);
        require(!ScreenSpaceReflectionRenderer.isCaptureValid(),
                "capturing null target must fail closed");

        require(ScreenSpaceReflectionRenderer.capturedColorTexture() == null,
                "color texture must be null when capture has not occurred");
        require(ScreenSpaceReflectionRenderer.capturedDepthTexture() == null,
                "depth texture must be null when capture has not occurred");
        require(ScreenSpaceReflectionRenderer.capturedColorView() == null,
                "color view must be null when capture has not occurred");
        require(ScreenSpaceReflectionRenderer.capturedDepthView() == null,
                "depth view must be null when capture has not occurred");
    }

    private static void testFrameLifecycle() {
        ScreenSpaceReflectionRenderer.beginFrame();
        require(!ScreenSpaceReflectionRenderer.isCaptureValid(), "beginFrame must clear capture validity");
        ScreenSpaceReflectionRenderer.destroy();
        require(!ScreenSpaceReflectionRenderer.isCaptureValid(), "destroy must clear capture validity");
        require(ScreenSpaceReflectionRenderer.target() == null, "target must be null after destroy");
    }

    private static void restoreProperty(final String key, final String value) {
        if (value != null) {
            System.setProperty(key, value);
        } else {
            System.clearProperty(key);
        }
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
