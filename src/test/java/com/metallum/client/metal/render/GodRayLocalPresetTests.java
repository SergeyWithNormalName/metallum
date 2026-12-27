package com.metallum.client.metal.render;

import com.metallum.client.lighting.GodRayVisibilityDiagnostic;
import com.metallum.client.renderer.LightingPreset;
import com.metallum.client.renderer.style.VisualStyleProfile;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Checks local-ray preferences, live changes and the terrain raster contract. */
public final class GodRayLocalPresetTests {
    public static void main(String[] args) throws IOException {
        boolean expected = Boolean.parseBoolean(args[0]);
        Path config = Path.of("config/metallum-local-god-rays.properties");
        boolean hadPreference = Files.exists(config);
        if (GodRayLocalPrototypeConfig.savedEnabled() != expected
                || GodRayLocalPrototypeConfig.batchSourcesEnabled() != expected
                || GodRayLocalPrototypeConfig.requestedFor(LightingPreset.ULTRA) != expected
                || GodRayLocalPrototypeConfig.requestedFor(LightingPreset.HIGH) != (hadPreference && expected)
                || GodRayLocalPrototypeConfig.requestedFor(LightingPreset.BALANCED) != (hadPreference && expected)
                || GodRayLocalPrototypeConfig.requestedFor(LightingPreset.PERFORMANCE) != (hadPreference && expected)) {
            throw new AssertionError("Local-ray default or explicit preference failed");
        }
        try {
            String damaged = "keep=original\nbroken=\\u00G0\n";
            Files.writeString(config, damaged);
            GodRayLocalPrototypeConfig.setSavedEnabled(!expected);
            if (!Files.readString(config).equals(damaged) || GodRayLocalPrototypeConfig.savedEnabled() != expected) {
                throw new AssertionError("Damaged preference changed on disk or in memory");
            }
            Files.writeString(config, "keep=original\n");
            GodRayLocalPrototypeConfig.setSavedEnabled(!expected);
            String updated = Files.readString(config);
            if (!updated.contains("keep=original") || !updated.contains("enabled=" + !expected)) {
                throw new AssertionError("Saving after a repair did not preserve unrelated properties");
            }
            for (LightingPreset preset : LightingPreset.values()) {
                if (GodRayLocalPrototypeConfig.requestedFor(preset) == expected
                        || GodRayLocalPrototypeConfig.batchSourcesEnabled() == expected) {
                    throw new AssertionError("Local rays did not follow the applied preference for " + preset);
                }
            }
        } finally {
            GodRayLocalPrototypeConfig.setSavedEnabled(expected);
            if (!hadPreference) Files.deleteIfExists(config);
        }
        testConservativeRasterBounds();
        testStyleRadianceScale();
        testCelestialSlider();
        System.out.println("Local rays explicit preference and terrain raster bounds PASS enabled=" + expected);
    }

    private static void testCelestialSlider() {
        float initial = GodRayVisibilityDiagnostic.appliedIntensity();
        try {
            float[] settings = {0.0f, 0.15f, 0.3f, 1.0f, Float.NaN};
            float[] expected = {0.0f, 0.375f, 0.75f, 2.5f, 0.75f};
            for (int i = 0; i < settings.length; i++) {
                GodRayVisibilityDiagnostic.setIntensity(settings[i]);
                float scale = GodRayCelestialPrototypeRenderer.effectiveRadianceScale();
                if (!Float.isFinite(scale) || Math.abs(scale - expected[i]) > 1.0e-6f) {
                    throw new AssertionError("Celestial ray scale at " + settings[i] + " was " + scale);
                }
            }
        } finally {
            GodRayVisibilityDiagnostic.setIntensity(initial);
        }
    }

    private static void testStyleRadianceScale() {
        float baseline = GodRayLocalPrototypeRenderer.effectiveRadianceScale(1.0f);
        if (!(baseline > 0.0f && baseline < 2.0f)) {
            throw new AssertionError("Local ray baseline radiance scale must be toned down, got " + baseline);
        }
        if (Math.abs(GodRayLocalPrototypeRenderer.effectiveRadianceScale(0.0f)) > 1.0e-6f) {
            throw new AssertionError("Zero style strength must yield zero local ray radiance scale");
        }
        if (Math.abs(GodRayLocalPrototypeRenderer.effectiveRadianceScale(0.5f) - baseline * 0.5f) > 1.0e-6f) {
            throw new AssertionError("Half style strength must scale local ray radiance linearly");
        }
        if (Math.abs(GodRayLocalPrototypeRenderer.effectiveRadianceScale(Float.NaN) - baseline) > 1.0e-6f) {
            throw new AssertionError("NaN style strength must fall back to default local ray scale");
        }
        if (Math.abs(GodRayLocalPrototypeRenderer.effectiveRadianceScale(99.0f)
                - baseline * VisualStyleProfile.MAX_LOCAL_GOD_RAY_STRENGTH) > 1.0e-6f) {
            throw new AssertionError("Excess style strength must clamp to MAX_LOCAL_GOD_RAY_STRENGTH");
        }
    }

    private static void testConservativeRasterBounds() {
        int width = 128;
        int height = 80;
        float near = 0.05f;
        float radius = 0.85f;
        Matrix4f projection = new Matrix4f().setPerspective(
                (float) Math.toRadians(70.0), (float) width / height, near, 160.0f, true
        );
        projection.m20(0.10f).m21(-0.07f);

        for (float yaw : new float[]{-0.31f, 0.0f, 0.27f}) {
            for (float pitch : new float[]{-0.15f, 0.10f}) {
                Vector3f center = new Vector3f(1.5f, 7.0f, -25.0f);
                new Matrix4f().rotateX(pitch).rotateY(yaw).transformDirection(center);
                GodRayLocalProjectedBounds.Rect rect = GodRayLocalProjectedBounds.projectSphere(
                        projection, center.x, center.y, center.z, radius, near, width, height, 1
                );
                if (rect.isEmpty()) {
                    throw new AssertionError("Visible source sphere was rejected");
                }
                for (int axis = 0; axis < 3; axis++) {
                    for (float offset : new float[]{-radius, 0.0f, radius}) {
                        Vector3f point = new Vector3f(center);
                        point.setComponent(axis, point.get(axis) + offset);
                        Vector4f clip = projection.transform(new Vector4f(point, 1.0f));
                        clip.y = -clip.y; // SPIRV-Cross terrain vertex output
                        int x = (int) Math.floor((clip.x / clip.w * 0.5 + 0.5) * width);
                        int y = (int) Math.floor((0.5 - clip.y / clip.w * 0.5) * height);
                        if (x < rect.x() || x >= rect.x() + rect.width()
                                || y < rect.y() || y >= rect.y() + rect.height()) {
                            throw new AssertionError("Projected source point escaped local ray scissor at " + x + "," + y);
                        }
                    }
                }
            }
        }

        GodRayLocalProjectedBounds.Rect nearClipped = GodRayLocalProjectedBounds.projectSphere(
                projection, 0.0f, 0.0f, -0.10f, 0.09f, near, width, height, 1
        );
        if (!nearClipped.equals(GodRayLocalProjectedBounds.Rect.full(width, height))) {
            throw new AssertionError("A source touching the near plane needs the full conservative region");
        }
        if (!GodRayLocalProjectedBounds.projectSphere(
                projection, 30.0f, 0.0f, -10.0f, radius, near, width, height, 1
        ).isEmpty()) {
            throw new AssertionError("Offscreen source sphere produced an integration region");
        }
    }
}
