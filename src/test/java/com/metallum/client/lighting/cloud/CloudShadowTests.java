package com.metallum.client.lighting.cloud;

import com.metallum.client.lighting.EnvironmentDescriptor;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.renderer.CloudRenderer;
import org.joml.Vector3f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;

/**
 * Pure unit test suite for Metallum CLOUD-1: Vanilla-synchronized Cloud Shadows.
 */
public final class CloudShadowTests {

    public static void main(final String[] args) {
        runAll();
    }

    public static void runAll() {
        testModeResolution();
        testProjectionMathAndReceiverAboveClouds();
        testNearHorizonStability();
        testPeriodicWrappingAndNegativeCoordinates();
        testOpacityScalingAndMonotonicity();
        testEmptyAndOccupiedCellTransmittance();
        testVolumetricThicknessPathLength();
        testAnimationMovementOffset();
        testResourceGenerationAndFailOpen();
        testCloudReflectionStateSurvivesDusk();
        testSteppedCloudMesh();
        System.out.println("All CloudShadowTests passed successfully.");
    }

    private static void testSteppedCloudMesh() {
        int width = 11;
        int height = 7;
        long[] cells = new long[width * height];
        for (int z = -1; z <= 1; z++) {
            for (int x = 2; x <= 4; x++) {
                cells[Math.floorMod(z, height) * width + x] = 1L;
            }
        }
        CloudSlabMesh mesh = new CloudSlabMesh(new CloudRenderer.TextureData(cells, width, height));
        ByteBuffer faces = ByteBuffer.allocate(CloudSlabMesh.bufferSize(6));
        mesh.build(faces, 0, 0, 6, true, -1, 2);
        faces.flip();
        int coreBottoms = 0;
        int risers = 0;
        int exteriorWalls = 0;
        while (faces.hasRemaining()) {
            int highX = faces.get();
            int highZ = faces.get();
            int flags = Byte.toUnsignedInt(faces.get());
            int metadata = Byte.toUnsignedInt(faces.get());
            int x = highX * 2 + ((flags >>> 7) & 1);
            int z = highZ * 2 + ((flags >>> 6) & 1);
            require(x >= 2 && x <= 4 && Math.abs(z) <= 1, "Cloud face coordinates lost signed packing");
            if (x == 3 && z == 0 && (flags & 7) == 0) {
                require(metadata == 32, "A fully enclosed bottom must be deep and have no rim");
                coreBottoms++;
            }
            if ((flags & 8) != 0) {
                require(x == 3 && z == 0 && (flags & 7) == 4 && metadata == 32,
                        "A visible riser must connect the deep slab to its shallower neighbor");
                risers++;
            } else if ((flags & 7) >= 2) {
                require((metadata & (1 << ((flags & 7) - 2))) != 0,
                        "Exterior walls must have an exposed edge in their own direction");
                exteriorWalls++;
            }
        }
        require(coreBottoms == 1 && risers == 1 && exteriorWalls > 0,
                "Dense core, internal step and exterior walls must all be present");

        faces.clear();
        mesh.build(faces, 0, 0, 6, false, -1, 1);
        require(faces.position() == 9 * CloudSlabMesh.FACE_BYTES, "Fast clouds must emit one quad per occupied cell");
        faces.flip();
        while (faces.hasRemaining()) {
            faces.get();
            faces.get();
            require((faces.get() & 63) == 32 && (faces.get() & 32) == 0,
                    "Fast clouds must retain a flat shape and clamp the depth class");
        }
    }

    private static void testModeResolution() {
        // Minecraft OFF -> NONE
        require(CloudShadowMode.fromMinecraft(CloudStatus.OFF, 192.0f, 0.8f, true) == CloudShadowMode.NONE,
                "CloudStatus.OFF did not resolve to NONE");

        // Null status -> NONE
        require(CloudShadowMode.fromMinecraft(null, 192.0f, 0.8f, true) == CloudShadowMode.NONE,
                "Null cloud status did not resolve to NONE");

        // FAST -> FLAT
        require(CloudShadowMode.fromMinecraft(CloudStatus.FAST, 192.0f, 0.8f, true) == CloudShadowMode.FLAT,
                "CloudStatus.FAST did not resolve to FLAT");

        // FANCY -> VOLUMETRIC
        require(CloudShadowMode.fromMinecraft(CloudStatus.FANCY, 192.0f, 0.8f, true) == CloudShadowMode.VOLUMETRIC,
                "CloudStatus.FANCY did not resolve to VOLUMETRIC");

        // Zero opacity -> NONE
        require(CloudShadowMode.fromMinecraft(CloudStatus.FANCY, 192.0f, 0.0f, true) == CloudShadowMode.NONE,
                "Zero cloud opacity did not resolve to NONE");
        require(CloudShadowMode.fromMinecraft(CloudStatus.FANCY, 192.0f, 0.003f, true) == CloudShadowMode.NONE,
                "Sub-threshold cloud opacity did not resolve to NONE");

        // NaN or invalid cloud height (e.g. Nether / End) -> NONE
        require(CloudShadowMode.fromMinecraft(CloudStatus.FANCY, Float.NaN, 0.8f, true) == CloudShadowMode.NONE,
                "Float.NaN cloud height did not resolve to NONE");
        require(CloudShadowMode.fromMinecraft(CloudStatus.FANCY, 0.0f, 0.8f, true) == CloudShadowMode.NONE,
                "Zero cloud height did not resolve to NONE");
        require(CloudShadowMode.fromMinecraft(CloudStatus.FANCY, -64.0f, 0.8f, true) == CloudShadowMode.NONE,
                "Negative cloud height did not resolve to NONE");

        // Source unavailable -> NONE
        require(CloudShadowMode.fromMinecraft(CloudStatus.FANCY, 192.0f, 0.8f, false) == CloudShadowMode.NONE,
                "Unavailable source did not resolve to NONE");

        // Mode IDs
        require(CloudShadowMode.NONE.id() == 0, "NONE id must be 0");
        require(CloudShadowMode.FLAT.id() == 1, "FLAT id must be 1");
        require(CloudShadowMode.VOLUMETRIC.id() == 2, "VOLUMETRIC id must be 2");
        require(CloudShadowMode.fromId(0) == CloudShadowMode.NONE, "fromId(0) mismatch");
        require(CloudShadowMode.fromId(1) == CloudShadowMode.FLAT, "fromId(1) mismatch");
        require(CloudShadowMode.fromId(2) == CloudShadowMode.VOLUMETRIC, "fromId(2) mismatch");
    }

    private static void testProjectionMathAndReceiverAboveClouds() {
        float cloudHeight = 192.0f;
        float cloudThickness = 4.0f;

        // Receiver below cloud (y = 64.0) with vertical sun (Ly = 1.0)
        float tVertical = CloudShadowPolicy.rayIntersectionT(64.0f, 1.0f, cloudHeight);
        require(approxEqual(tVertical, 128.0f), "Vertical ray t mismatch");

        // Receiver below cloud (y = 64.0) with 45-degree sun (Lx = 0.7071, Ly = 0.7071)
        float lightY = 0.70710678f;
        float lightX = 0.70710678f;
        float tOblique = CloudShadowPolicy.rayIntersectionT(64.0f, lightY, cloudHeight);
        require(approxEqual(tOblique, (192.0f - 64.0f) / lightY), "Oblique ray t mismatch");
        float projectedX = 100.0f + lightX * tOblique;
        require(approxEqual(projectedX, 100.0f + 128.0f), "Projected X coordinate mismatch");

        // Receiver above clouds (y = 250.0): cloud slab is [192, 196]
        require(CloudShadowPolicy.isReceiverAboveClouds(250.0f, cloudHeight, cloudThickness),
                "Receiver at y=250 should be recognized as above clouds");
        require(CloudShadowPolicy.isReceiverAboveClouds(196.0f, cloudHeight, cloudThickness),
                "Receiver at y=196 (cloud top) should be recognized as above clouds");
        require(!CloudShadowPolicy.isReceiverAboveClouds(195.0f, cloudHeight, cloudThickness),
                "Receiver at y=195 (inside cloud) should not be above clouds");
        require(!CloudShadowPolicy.isReceiverAboveClouds(64.0f, cloudHeight, cloudThickness),
                "Receiver at y=64 (ground) should not be above clouds");

        // If light is from below horizon (Ly <= 0), ray intersection is invalid
        require(CloudShadowPolicy.rayIntersectionT(64.0f, 0.0f, cloudHeight) < 0.0f,
                "Ly = 0 must return negative/invalid t");
        require(CloudShadowPolicy.rayIntersectionT(64.0f, -0.5f, cloudHeight) < 0.0f,
                "Ly < 0 must return negative/invalid t");
    }

    private static void testNearHorizonStability() {
        // Ly <= 0.04 -> stability weight 0.0
        require(approxEqual(CloudShadowPolicy.horizonStabilityWeight(0.04f), 0.0f),
                "Ly = 0.04 must have 0.0 stability weight");
        require(approxEqual(CloudShadowPolicy.horizonStabilityWeight(0.01f), 0.0f),
                "Ly = 0.01 must have 0.0 stability weight");
        require(approxEqual(CloudShadowPolicy.horizonStabilityWeight(0.0f), 0.0f),
                "Ly = 0.0 must have 0.0 stability weight");
        require(approxEqual(CloudShadowPolicy.horizonStabilityWeight(-0.5f), 0.0f),
                "Ly < 0 must have 0.0 stability weight");

        // Ly >= 0.10 -> stability weight 1.0
        require(approxEqual(CloudShadowPolicy.horizonStabilityWeight(0.10f), 1.0f),
                "Ly = 0.10 must have 1.0 stability weight");
        require(approxEqual(CloudShadowPolicy.horizonStabilityWeight(0.50f), 1.0f),
                "Ly = 0.50 must have 1.0 stability weight");
        require(approxEqual(CloudShadowPolicy.horizonStabilityWeight(1.0f), 1.0f),
                "Ly = 1.0 must have 1.0 stability weight");

        // In between: monotonically increasing and continuous
        float prev = 0.0f;
        for (float ly = 0.04f; ly <= 0.10f; ly += 0.005f) {
            float weight = CloudShadowPolicy.horizonStabilityWeight(ly);
            require(weight >= prev && weight <= 1.0f, "Stability weight must increase monotonically in transition zone");
            prev = weight;
        }
    }

    private static void testPeriodicWrappingAndNegativeCoordinates() {
        // Create 4x4 synthetic pattern with a single occupied block at (1, 1)
        boolean[][] grid = new boolean[4][4];
        grid[1][1] = true;
        CloudShadowSource source = CloudShadowSource.createSynthetic(4, 4, grid, 1L);

        require(source.width() == 4 && source.height() == 4, "Synthetic dimension mismatch");
        require(approxEqual(source.gridWidthBlocks(), 48.0f), "Grid width blocks mismatch");
        require(approxEqual(source.gridHeightBlocks(), 48.0f), "Grid height blocks mismatch");

        // Discrete wrapping: (1, 1) should match (1 + 4*k, 1 + 4*m)
        float c11 = source.baseCoverage(1, 1);
        require(c11 > 0.0f, "Cell (1, 1) must have positive coverage");
        require(approxEqual(source.baseCoverage(5, 1), c11), "X wrap (+4) mismatch");
        require(approxEqual(source.baseCoverage(1, 9), c11), "Z wrap (+8) mismatch");
        require(approxEqual(source.baseCoverage(-3, 1), c11), "Negative X wrap (-3 == 1 mod 4) mismatch");
        require(approxEqual(source.baseCoverage(1, -7), c11), "Negative Z wrap (-7 == 1 mod 4) mismatch");

        // Continuous bilinear wrapping
        float samplePositive = source.sampleBilinear(1.25f, 1.75f);
        float sampleWrapped = source.sampleBilinear(1.25f + 400.0f, 1.75f - 400.0f);
        require(approxEqual(samplePositive, sampleWrapped), "Continuous wrapped bilinear sampling mismatch");
    }

    private static void testOpacityScalingAndMonotonicity() {
        // Opacity 0 -> transmittance is 1.0
        require(approxEqual(CloudShadowPolicy.flatTransmittance(1.0f, 0.0f), 1.0f),
                "Flat transmittance with 0 opacity must be 1.0");
        require(approxEqual(CloudShadowPolicy.volumetricTransmittance(1.0f, 0.0f), 1.0f),
                "Volumetric transmittance with 0 opacity must be 1.0");

        // Monotonicity: higher opacity -> lower or equal transmittance
        float prevFlat = 1.0f;
        float prevVol = 1.0f;
        for (float opacity = 0.0f; opacity <= 1.0f; opacity += 0.1f) {
            float tFlat = CloudShadowPolicy.flatTransmittance(1.0f, opacity);
            float tVol = CloudShadowPolicy.volumetricTransmittance(1.0f, opacity);
            require(tFlat <= prevFlat, "Flat transmittance must decrease monotonically with opacity");
            require(tVol <= prevVol, "Volumetric transmittance must decrease monotonically with opacity");
            require(tFlat >= 0.0f && tFlat <= 1.0f, "Flat transmittance must stay in [0, 1]");
            require(tVol >= 0.0f && tVol <= 1.0f, "Volumetric transmittance must stay in [0, 1]");
            prevFlat = tFlat;
            prevVol = tVol;
        }

        // Bounded attenuation at full opacity:
        // Flat min transmittance = 1.0 - 0.78 = 0.22
        require(approxEqual(CloudShadowPolicy.flatTransmittance(1.0f, 1.0f), 0.22f),
                "Flat min transmittance at 100% opacity must be 0.22");
        // Volumetric min transmittance = 1.0 - 0.83 = 0.17
        require(approxEqual(CloudShadowPolicy.volumetricTransmittance(1.0f, 1.0f), 0.17f),
                "Volumetric min transmittance at 100% opacity must be 0.17");
    }

    private static void testEmptyAndOccupiedCellTransmittance() {
        boolean[][] grid = new boolean[8][8];
        // All false (completely clear sky)
        CloudShadowSource emptySource = CloudShadowSource.createSynthetic(8, 8, grid, 10L);
        ByteBuffer buffer = ByteBuffer.allocate(8 * 8 * 2);

        emptySource.generateTextureBytes(CloudShadowMode.FLAT, 0.0f, 1.0f, 0.0f, 1.0f, buffer);
        buffer.flip();
        while (buffer.hasRemaining()) {
            int transmittance = Byte.toUnsignedInt(buffer.get());
            int coverage = Byte.toUnsignedInt(buffer.get());
            require(transmittance == 255,
                    "Empty cloud pattern must produce unshadowed 255 transmittance byte");
            require(coverage == 0,
                    "Empty cloud pattern must produce zero reflection coverage");
        }

        // Fully solid cloud sky
        boolean[][] solidGrid = new boolean[8][8];
        for (int z = 0; z < 8; z++) {
            for (int x = 0; x < 8; x++) {
                solidGrid[z][x] = true;
            }
        }
        CloudShadowSource solidSource = CloudShadowSource.createSynthetic(8, 8, solidGrid, 11L);
        buffer.clear();
        solidSource.generateTextureBytes(CloudShadowMode.FLAT, 0.0f, 1.0f, 0.0f, 1.0f, buffer);
        buffer.flip();
        int solidVal = Byte.toUnsignedInt(buffer.get());
        int solidCoverage = Byte.toUnsignedInt(buffer.get());
        // The selected cloud policy retains 0.22 transmittance: round(0.22 * 255) = 56.
        require(solidVal == 56, "Solid flat cloud byte value mismatch: expected 56, got " + solidVal);
        require(solidCoverage == 255,
                "Solid cloud cell must preserve full arbitrary-direction reflection coverage");

        boolean[][] isolatedGrid = new boolean[3][3];
        isolatedGrid[1][1] = true;
        CloudShadowSource isolatedSource = CloudShadowSource.createSynthetic(
                3, 3, isolatedGrid, 12L);
        ByteBuffer isolatedBuffer = ByteBuffer.allocate(3 * 3 * 2);
        isolatedSource.generateTextureBytes(
                CloudShadowMode.FLAT, 0.0f, 1.0f, 0.0f, 1.0f, isolatedBuffer);
        isolatedBuffer.flip();
        int neighborTransmittance = Byte.toUnsignedInt(isolatedBuffer.get(1 * 2));
        int neighborVisualCoverage = Byte.toUnsignedInt(isolatedBuffer.get(1 * 2 + 1));
        int centerVisualCoverage = Byte.toUnsignedInt(isolatedBuffer.get((1 * 3 + 1) * 2 + 1));
        require(neighborTransmittance < 255,
                "shadow density must retain the soft prefilter around an occupied cell");
        require(neighborVisualCoverage == 0 && centerVisualCoverage == 255,
                "visual coverage must retain the raw vanilla cloud-cell silhouette");
    }

    private static void testVolumetricThicknessPathLength() {
        boolean[][] solidGrid = new boolean[8][8];
        for (int z = 0; z < 8; z++) {
            for (int x = 0; x < 8; x++) {
                solidGrid[z][x] = true;
            }
        }
        CloudShadowSource solidSource = CloudShadowSource.createSynthetic(8, 8, solidGrid, 20L);
        ByteBuffer bufferVertical = ByteBuffer.allocate(8 * 8 * 2);
        ByteBuffer bufferOblique = ByteBuffer.allocate(8 * 8 * 2);

        // Sun at zenith (Ly = 1.0)
        solidSource.generateTextureBytes(CloudShadowMode.VOLUMETRIC, 0.0f, 1.0f, 0.0f, 1.0f, bufferVertical);
        // Sun low in sky (Ly = 0.50, Lx = 0.866)
        solidSource.generateTextureBytes(CloudShadowMode.VOLUMETRIC, 0.866f, 0.50f, 0.0f, 1.0f, bufferOblique);

        bufferVertical.flip();
        bufferOblique.flip();
        int valVertical = Byte.toUnsignedInt(bufferVertical.get());
        int valOblique = Byte.toUnsignedInt(bufferOblique.get());

        // Longer optical path at lower angle must produce lower or equal transmittance (stronger shadow)
        require(valOblique <= valVertical, "Oblique volumetric path must have lower or equal transmittance than vertical");
    }

    private static void testAnimationMovementOffset() {
        int width = 256;
        long gameTime = 1200L;
        float partialTick = 0.5f;

        float offsetX = CloudShadowPolicy.computeCloudOffsetX(gameTime, partialTick, width);
        // Formula: ((1200 % 102400) + 0.5) * 0.030000001
        float expectedX = (1200.0f + 0.5f) * 0.030000001f;
        require(approxEqual(offsetX, expectedX), "Animation X offset mismatch");

        float offsetZ = CloudShadowPolicy.computeCloudOffsetZ();
        require(approxEqual(offsetZ, 3.9600000381469727f), "Animation Z offset mismatch");
    }

    private static void testResourceGenerationAndFailOpen() {
        CloudShadowSource empty = CloudShadowSource.empty();
        require(!empty.isAvailable(), "Empty source must not be available");
        require(empty.width() == 1 && empty.height() == 1, "Empty source dimensions mismatch");

        // Disabled frame state
        CloudShadowFrameState disabled = CloudShadowFrameState.disabled();
        require(!disabled.enabled(), "Disabled state must have enabled=false");
        require(disabled.mode() == CloudShadowMode.NONE, "Disabled state mode must be NONE");

        // Pattern generation tracking
        boolean[][] g = new boolean[2][2];
        CloudShadowSource gen1 = CloudShadowSource.createSynthetic(2, 2, g, 100L);
        CloudShadowSource gen2 = CloudShadowSource.createSynthetic(2, 2, g, 200L);
        require(gen1.generation() == 100L, "gen1 generation mismatch");
        require(gen2.generation() == 200L, "gen2 generation mismatch");
        require(gen1.generation() != gen2.generation(), "Distinct generations must differ");
    }

    private static void testCloudReflectionStateSurvivesDusk() {
        boolean[][] grid = new boolean[2][2];
        grid[0][0] = true;
        CloudShadowSource source = CloudShadowSource.createSynthetic(2, 2, grid, 300L);
        EnvironmentDescriptor dusk = new EnvironmentDescriptor(
                EnvironmentDescriptor.VERSION,
                EnvironmentDescriptor.Profile.CELESTIAL,
                EnvironmentDescriptor.Medium.AIR,
                0.0f, 1.0f, 0.0f,
                0.0f, 0.0f, 0.0f,
                0.20f, 0.18f, 0.16f,
                0.04f, 0.04f, 0.04f,
                0.0f, 0.0f, 0.5f,
                false,
                false
        );
        CloudShadowFrameState state = CloudShadowFrameState.extract(
                CloudStatus.FANCY,
                192.0f,
                0xffc08040,
                0xff80a0d0,
                0x80ff7040,
                12,
                23500L,
                0.0f,
                dusk,
                source,
                (float) (0.5 * Math.PI),
                0.75f,
                0.50f
        );
        require(state.enabled() && state.mode() == CloudShadowMode.VOLUMETRIC,
                "visible dusk clouds remain available without direct sun shadows");
        require(!state.directShadowEnabled(),
                "dusk reflection availability must not re-enable direct cloud shadows");
        require(state.skyReflectionEnabled() && approxEqual(state.cloudFogEnd(), 192.0f),
                "water sky reflection must retain the exact sky contract and vanilla cloud range");
        require(state.cloudRed() > state.cloudGreen() && state.cloudGreen() > state.cloudBlue(),
                "frame state must preserve the actual linearized Minecraft cloud tint");
        require(state.horizonStrength() > 0.49f && state.horizonStrength() < 0.51f,
                "water reflection state must preserve the sunrise/sunset overlay alpha");
        require(approxEqual(state.starSin(), 1.0f) && approxEqual(state.starCos(), 0.0f)
                        && state.starRadiance() > 0.18f && state.starRadiance() < 0.20f,
                "reflected stars use the extracted sky angle and weather-attenuated linear radiance");
    }

    private static boolean approxEqual(final float a, final float b) {
        return Math.abs(a - b) <= 0.0001f;
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
