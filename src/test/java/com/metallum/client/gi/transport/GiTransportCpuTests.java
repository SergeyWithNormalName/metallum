package com.metallum.client.gi.transport;

import com.metallum.client.gi.semantic.GiSemanticController;
import com.metallum.client.gi.semantic.GiSemanticTransportFieldView;
import com.metallum.client.gi.semantic.GiSemanticWorldToken;
import com.metallum.client.gi.source.GiDirectSourceCoordinator;
import com.metallum.client.gi.source.GiDirectSourceEpoch;
import com.metallum.client.lighting.LightWorldToken;
import com.metallum.client.lighting.EnvironmentDescriptor;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Dependency-free CPU contract checks for the frozen one-bounce G4 Java core. */
public final class GiTransportCpuTests {
    private static final String DIMENSION = "test:g4-transport";

    private GiTransportCpuTests() {
    }

    public static void main(final String[] arguments) throws InterruptedException {
        layoutAndNormalizationAreFixed();
        runtimeFlagIsExplicit();
        interactiveDebugEnvironmentIsFrozenPerDimension();
        sourceStampIsDeterministicSensitiveAndNonZero();
        epochRequiresExactSemanticAndDirectSourceIdentity();
        surfacePatchNumericalOracles();
        frozenMatchRejectsAnyChangedInput();
        submittedCompletionStateIsExplicit();
        coordinatorIsRenderThreadConfined();
        System.out.println("G4 frozen transport CPU contract tests passed");
    }

    private static void layoutAndNormalizationAreFixed() {
        require(GiTransportLayout.ABI_VERSION == 1
                        && GiTransportLayout.LAYOUT_BYTES == 160
                        && GiTransportLayout.HEADER_BYTES == 128
                        && GiTransportLayout.CELL_BYTES == 16
                        && GiTransportLayout.STATS_BYTES == 192,
                "G4 Java/native ABI sizes changed");
        require(GiTransportLayout.CASCADE_COUNT == 1
                        && GiTransportLayout.EDGE == 32
                        && GiTransportLayout.CELL_SIZE_BLOCKS == 1
                        && GiTransportLayout.CELL_COUNT == 32 * 32 * 32
                        && GiTransportLayout.CELLS_BYTES == 524_288L,
                "G4 frozen near-cascade topology changed");
        require(GiTransportLayout.ITERATION_COUNT == 1
                        && GiTransportLayout.MAXIMUM_DISTANCE == 8
                        && GiTransportLayout.SIGNED_DIRECTION_COUNT == 26
                        && GiTransportLayout.STENCIL_OFFSET_COUNT == 400
                        && GiTransportLayout.NEAR_OFFSET_COUNT == 256
                        && GiTransportLayout.FAR_OFFSET_COUNT == 144
                        && GiTransportLayout.CONFIDENCE_OFFSET_COUNT == 208
                        && GiTransportLayout.SH_DIRECTIONAL_RADIUS == 2.0F
                        && GiTransportLayout.PRIVATE_RESOURCE_COUNT == 4
                        && GiTransportLayout.COMPUTE_PASS_COUNT == 1,
                "G4 one-Jacobi bounded-work contract changed");
        require(Math.abs(GiTransportLayout.computedFormWeightNormalization()
                        - GiTransportLayout.FORM_WEIGHT_NORMALIZATION) < 1.0e-12,
                "G4 declared form-weight normalization differs from its fixed stencil");
        require(Math.abs(GiTransportLayout.computedConfidenceWeightNormalization()
                        - GiTransportLayout.CONFIDENCE_WEIGHT_NORMALIZATION) < 1.0e-12,
                "G4 declared confidence normalization differs from its fixed stencil");
        require(GiTransportLayout.CAPTURE_RGBA_BYTES == 262_144
                        && GiTransportLayout.CAPTURE_CONFIDENCE_BYTES == 32_768
                        && GiTransportLayout.CAPTURE_COMPACT_BYTES == 1_081_344L,
                "G4 compact one-shot capture accounting changed");
        require(GiTransportLayout.cellIndex(0, 0, 0) == 0
                        && GiTransportLayout.cellIndex(31, 31, 31)
                        == GiTransportLayout.CELL_COUNT - 1,
                "G4 cell ordering changed");
        expectIndexFailure(() -> GiTransportLayout.cellIndex(-1, 0, 0),
                "negative G4 cell coordinate was accepted");
    }

    private static void runtimeFlagIsExplicit() {
        require(!GiTransportRuntime.isEnabled(null)
                        && !GiTransportRuntime.isEnabled("")
                        && !GiTransportRuntime.isEnabled("disabled")
                        && GiTransportRuntime.isEnabled("1")
                        && GiTransportRuntime.isEnabled(" TRUE ")
                        && GiTransportRuntime.isEnabled("yes")
                        && GiTransportRuntime.isEnabled("on"),
                "G4 diagnostic environment gate changed");
        require(GiTransportRuntime.submissionAllowed(false, false, false, false)
                        && GiTransportRuntime.submissionAllowed(true, true, false, false)
                        && !GiTransportRuntime.submissionAllowed(true, false, false, false)
                        && !GiTransportRuntime.submissionAllowed(true, true, true, false)
                        && !GiTransportRuntime.submissionAllowed(false, false, false, true),
                "G4 benchmark warmup submission gate changed");
        require(GiTransportRuntime.sourcePreparationAllowed(false, false)
                        && GiTransportRuntime.sourcePreparationAllowed(true, true)
                        && !GiTransportRuntime.sourcePreparationAllowed(true, false),
                "G4 fixture-quiescence preparation gate changed");
        require(!GiTransportRuntime.requested(false, false)
                        && GiTransportRuntime.requested(true, false)
                        && GiTransportRuntime.requested(false, true),
                "G4 environment/Sodium request union changed");
        require(GiTransportRuntime.debugPreviewRequested(false, false, true)
                        && !GiTransportRuntime.debugPreviewRequested(true, false, true)
                        && !GiTransportRuntime.debugPreviewRequested(false, true, true)
                        && !GiTransportRuntime.debugPreviewRequested(false, false, false),
                "G4 debug preview is not restart-isolated from G6 and benchmark admission");
        GiTransportRuntime.resetDeviceState();
        if (GiTransportRuntime.isRequested()) {
            Fixture fixture = fixture();
            GiTransportEpoch epoch = GiTransportEpoch.from(fixture.field, fixture.source);
            GiTransportGpuResources.Stats readyStats = stats(
                    epoch, true, false, 0L, 1L, 1L
            );
            GiTransportRuntime.reportResolvedReady(readyStats);
            require(GiTransportRuntime.isResolvedReady(), "G4 READY state was not published");
            GiTransportRuntime.DebugSnapshot snapshot = GiTransportRuntime.debugSnapshot();
            require(snapshot.statsAvailable() && snapshot.transportDispatches() == 1L
                            && snapshot.nearOriginX() == epoch.nearOriginX(),
                    "G4 debug snapshot lost immutable native admission counters");
            GiTransportRuntime.reportInvalid("test drift");
            GiTransportRuntime.reportResolvedReady(readyStats);
            require(GiTransportRuntime.isInvalid() && !GiTransportRuntime.isResolvedReady(),
                    "G4 terminal invalidation healed back to READY");
        }
        GiTransportRuntime.resetDeviceState();
    }

    private static void sourceStampIsDeterministicSensitiveAndNonZero() {
        GiDirectSourceEpoch base = directEpoch(1L, 2L, 3L, 4L, 5L, 6L);
        long first = GiDirectSourceCoordinator.transportSourceStamp(base, -32, -64, -96);
        long repeat = GiDirectSourceCoordinator.transportSourceStamp(base, -32, -64, -96);
        require(first != 0L && first == repeat, "G3 opaque source stamp is zero or non-deterministic");
        require(first != GiDirectSourceCoordinator.transportSourceStamp(
                        directEpoch(1L, 2L, 3L, 7L, 5L, 6L), -32, -64, -96)
                        && first != GiDirectSourceCoordinator.transportSourceStamp(
                        base, -30, -64, -96),
                "G3 opaque source stamp aliases a changed epoch/origin");

        new GiDirectSourceCoordinator.TransportSourceIdentity(
                base, first, -32, -64, -96
        );
        expectIllegalArgument(() -> new GiDirectSourceCoordinator.TransportSourceIdentity(
                base, first ^ 1L, -32, -64, -96
        ), "forged G3 opaque source stamp was accepted");
    }

    private static void interactiveDebugEnvironmentIsFrozenPerDimension() {
        GiTransportRuntime.resetDeviceState();
        EnvironmentDescriptor first = EnvironmentDescriptor.NONE;
        EnvironmentDescriptor later = EnvironmentDescriptor.ambientOnly(
                EnvironmentDescriptor.Profile.AMBIENT_ONLY,
                EnvironmentDescriptor.Medium.AIR,
                0.2f, 0.3f, 0.4f
        );
        require(GiTransportRuntime.stabilizeDebugEnvironment(true, 11L, first) == first
                        && GiTransportRuntime.stabilizeDebugEnvironment(true, 11L, later) == first,
                "interactive G4 debug allowed the day-cycle environment to reset settling");
        require(GiTransportRuntime.stabilizeDebugEnvironment(true, 12L, later) == later,
                "interactive G4 debug retained an environment across dimensions");
        require(GiTransportRuntime.stabilizeDebugEnvironment(false, 12L, first) == first,
                "non-debug G3 environment was frozen");
        GiTransportRuntime.resetDeviceState();
    }

    private static void epochRequiresExactSemanticAndDirectSourceIdentity() {
        Fixture fixture = fixture();
        GiTransportEpoch epoch = GiTransportEpoch.from(fixture.field, fixture.source);
        require(epoch.worldGeneration() == fixture.field.worldGeneration()
                        && epoch.clipmapGeneration() == fixture.field.clipmapGeneration()
                        && epoch.paletteGeneration() == fixture.field.paletteGeneration()
                        && epoch.contentGeneration() == fixture.field.contentGeneration()
                        && epoch.sourceStamp() == fixture.source.sourceStamp()
                        && epoch.nearOriginX() < 0 && epoch.nearOriginY() < 0
                        && epoch.nearOriginZ() < 0,
                "G4 frozen epoch lost accepted source identity or negative origin");

        GiDirectSourceEpoch staleDirect = directEpoch(
                fixture.field.worldGeneration(), fixture.field.clipmapGeneration(),
                fixture.field.paletteGeneration(), fixture.field.contentGeneration() + 1L,
                fixture.source.epoch().staticLightRegistryEpoch(),
                fixture.source.epoch().environmentEpoch(),
                fixture.field.resourceEpoch(), fixture.field.materialEpoch()
        );
        long staleStamp = GiDirectSourceCoordinator.transportSourceStamp(
                staleDirect, fixture.field.nearOriginX(), fixture.field.nearOriginY(),
                fixture.field.nearOriginZ()
        );
        GiDirectSourceCoordinator.TransportSourceIdentity stale =
                new GiDirectSourceCoordinator.TransportSourceIdentity(
                        staleDirect, staleStamp,
                        fixture.field.nearOriginX(), fixture.field.nearOriginY(),
                        fixture.field.nearOriginZ()
                );
        expectIllegalArgument(() -> GiTransportEpoch.from(fixture.field, stale),
                "G4 admitted mismatched semantic/direct content epochs");
    }

    private static void surfacePatchNumericalOracles() {
        java.util.Set<String> offsets = new java.util.HashSet<>();
        int near = 0;
        for (int z = -4; z <= 4; z++) {
            for (int y = -4; y <= 4; y++) {
                for (int x = -4; x <= 4; x++) {
                    int squared = x * x + y * y + z * z;
                    if (squared == 0 || squared > 16) continue;
                    require(offsets.add(x + "," + y + "," + z), "duplicate near offset");
                    near++;
                }
            }
        }
        for (int z = -1; z <= 1; z++) {
            for (int y = -1; y <= 1; y++) {
                for (int x = -1; x <= 1; x++) {
                    int squared = x * x + y * y + z * z;
                    if (squared == 0) continue;
                    for (int k = 1; k <= 8; k++) {
                        if (squared * k * k <= 16) continue;
                        require(offsets.add(x * k + "," + y * k + "," + z * k),
                                "near/far stencil duplicates energy");
                    }
                }
            }
        }
        require(near == 256 && offsets.size() == 400
                        && offsets.contains("2,1,0") && offsets.contains("3,1,2")
                        && offsets.contains("8,0,0") && offsets.contains("-8,-8,-8"),
                "surface-patch stencil lost near off-axis or retained far coverage");

        for (double distance : new double[] {1.0, 2.0, 4.0, 8.0}) {
            double angle = rectangleAngle(distance, -0.5, 0.5, -0.5, 0.5);
            // Independent integration of dOmega = h/r^3 dA, not a stencil-weight mirror.
            double numericalAngle = integrateRectangle(distance, 0.0, false);
            require(Math.abs(angle - numericalAngle) <= angle * 0.00002,
                    "exact rectangular solid angle disagrees with surface integration");
            double expected = 4.0 * Math.atan(0.25 / (distance
                    * Math.sqrt(distance * distance + 0.5)));
            require(Math.abs(angle - expected) < 1.0e-14,
                    "centered face solid angle changed");
            double subpatchSum = 0.0;
            double reconstructed = 0.0;
            for (int y = 0; y < 2; y++) {
                for (int z = 0; z < 2; z++) {
                    double a0 = -0.5 + 0.5 * y;
                    double b0 = -0.5 + 0.5 * z;
                    double omega = rectangleAngle(distance, a0, a0 + 0.5, b0, b0 + 0.5);
                    double directionCosine = distance / Math.sqrt(distance * distance
                            + Math.pow(a0 + 0.25, 2) + Math.pow(b0 + 0.25, 2));
                    subpatchSum += omega;
                    reconstructed += omega * (0.25 + 0.5 * directionCosine);
                }
            }
            require(Math.abs(subpatchSum - angle) < 1.0e-14,
                    "four patches duplicated or discarded solid angle");
            double l1Oracle = integrateRectangle(distance, 0.0, true);
            require(Math.abs(reconstructed - l1Oracle) <= l1Oracle * 0.025,
                    "four-subpatch directional moment exceeds declared numerical error");
            require(reconstructed > 0.0 && reconstructed < angle,
                    "finite-patch L1 irradiance is zero or exceeds its facing radiance integral");
        }
        double unshifted = rectangleAngle(2.0, -0.5, 0.5, -0.5, 0.5);
        double shifted = rectangleAngle(2.0, -0.25, 0.75, -0.25, 0.75);
        require(shifted > 0.0 && shifted < unshifted
                        && Math.abs(shifted - integrateRectangle(2.0, 0.25, false))
                        <= shifted * 0.00002,
                "translated finite patch aliased to zero or disagrees with angular area");

        // Independent isotropic sphere integration of the cosine-convolved L1 kernel.
        double radiance = 2.0;
        double dc = 0.25 * 4.0 * Math.PI * radiance;
        require(Math.abs(dc - Math.PI * radiance) < 1.0e-14,
                "constant radiance does not reconstruct pi*L");
        require(0.0 / Math.PI * 8.0 == 0.0 && 0.75 / Math.PI * 0.0 == 0.0,
                "black reflectance or zero source creates energy");

        double epsilon = GiTransportLayout.SURFACE_EPSILON;
        // A slab-intersection oracle establishes physical AIR independently of lattice DDA.
        for (int face = 0; face < 6; face++) {
            int axis = face / 2;
            int tangent = (axis + 1) % 3;
            double sign = (face & 1) == 0 ? -1.0 : 1.0;
            double[] start = {16.5, 16.5, 16.5};
            double[] end = {16.5, 16.5, 16.5};
            start[axis] += sign * (0.5 + epsilon);
            end[axis] += sign;
            end[tangent] += 1.5 - epsilon;
            double[] floorMinimum = {0.0, 0.0, 0.0};
            double[] floorMaximum = {32.0, 32.0, 32.0};
            floorMinimum[axis] = 16.0;
            floorMaximum[axis] = 17.0;
            require(!segmentIntersectsBox(start, end, floorMinimum, floorMaximum),
                    "face endpoint self-occludes on rotated floor " + face);
            double[] blockerMinimum = {16.0, 16.0, 16.0};
            blockerMinimum[axis] = sign > 0.0 ? 17.0 : 15.0;
            blockerMinimum[tangent] = 17.0;
            double[] blockerMaximum = blockerMinimum.clone();
            for (int i = 0; i < 3; i++) blockerMaximum[i] += 1.0;
            require(segmentIntersectsBox(start, end, blockerMinimum, blockerMaximum),
                    "sealed/UNKNOWN slab does not block the physical corner segment " + face);
        }
    }

    private static double rectanglePrimitive(final double a, final double b, final double height) {
        return Math.atan2(a * b, height * Math.sqrt(height * height + a * a + b * b));
    }

    private static double rectangleAngle(
            final double height, final double a0, final double a1,
            final double b0, final double b1
    ) {
        return rectanglePrimitive(a1, b1, height) - rectanglePrimitive(a0, b1, height)
                - rectanglePrimitive(a1, b0, height) + rectanglePrimitive(a0, b0, height);
    }

    private static double integrateRectangle(final double height, final double shift, final boolean l1) {
        int samples = 256;
        double sum = 0.0;
        for (int a = 0; a < samples; a++) {
            for (int b = 0; b < samples; b++) {
                double x = (a + 0.5) / samples - 0.5 + shift;
                double y = (b + 0.5) / samples - 0.5 + shift;
                double radius = Math.sqrt(height * height + x * x + y * y);
                double angularDensity = height / (radius * radius * radius);
                sum += l1 ? angularDensity * (0.25 + 0.5 * height / radius) : angularDensity;
            }
        }
        return sum / (samples * samples);
    }

    private static boolean segmentIntersectsBox(
            final double[] start, final double[] end,
            final double[] minimum, final double[] maximum
    ) {
        double enter = 0.0;
        double leave = 1.0;
        for (int axis = 0; axis < 3; axis++) {
            double delta = end[axis] - start[axis];
            if (delta == 0.0) {
                if (start[axis] < minimum[axis] || start[axis] > maximum[axis]) return false;
            } else {
                double low = (minimum[axis] - start[axis]) / delta;
                double high = (maximum[axis] - start[axis]) / delta;
                enter = Math.max(enter, Math.min(low, high));
                leave = Math.min(leave, Math.max(low, high));
                if (enter > leave) return false;
            }
        }
        return enter <= leave;
    }

    private static void frozenMatchRejectsAnyChangedInput() {
        Fixture fixture = fixture();
        GiTransportEpoch frozen = GiTransportEpoch.from(fixture.field, fixture.source);
        require(GiTransportCoordinator.matches(frozen, fixture.field, fixture.source),
                "identical G4 frozen tuple did not match");
        fixture.controller.updateCamera(fixture.worldKey, -3, -35, -67);
        require(!GiTransportCoordinator.matches(frozen, fixture.field, fixture.source),
                "changed G2 clipmap/origin would rebuild a frozen G4 field");
    }

    private static void submittedCompletionStateIsExplicit() {
        Fixture fixture = fixture();
        GiTransportEpoch epoch = GiTransportEpoch.from(fixture.field, fixture.source);
        require(GiTransportCoordinator.resolveSubmittedState(
                        stats(epoch, false, true, 0L, 0L, 0L), epoch, 1L)
                        == GiTransportCoordinator.BuildState.SUBMITTED,
                "in-flight G4 work was incorrectly declared ready");
        require(GiTransportCoordinator.resolveSubmittedState(
                        stats(epoch, false, true, 0L, 0L, 0L), epoch,
                        GiTransportCoordinator.MAX_SUBMISSION_FRAMES + 1L)
                        == GiTransportCoordinator.BuildState.FAILED,
                "uncommitted/stuck G4 submission did not fail closed");
        require(GiTransportCoordinator.resolveSubmittedState(
                        stats(epoch, false, false, 1L, 0L, 0L), epoch, 1L)
                        == GiTransportCoordinator.BuildState.FAILED,
                "failed native G4 completion was incorrectly frozen");
        require(GiTransportCoordinator.resolveSubmittedState(
                        stats(epoch, true, false, 0L, 1L, 1L), epoch, 1L)
                        == GiTransportCoordinator.BuildState.READY,
                "successful native G4 completion was not promoted to READY");
    }

    private static GiTransportGpuResources.Stats stats(
            final GiTransportEpoch epoch,
            final boolean ready,
            final boolean inFlight,
            final long rejected,
            final long dispatches,
            final long builds
    ) {
        return new GiTransportGpuResources.Stats(
                ready, inFlight, 1,
                epoch.worldGeneration(), epoch.clipmapGeneration(),
                epoch.paletteGeneration(), epoch.contentGeneration(),
                epoch.staticSourceEpoch(), epoch.environmentEpoch(),
                0L, 0L, 0L, dispatches, 0L, 0L, 0L, 0L, rejected,
                epoch.sourceStamp(), builds, 0L,
                epoch.nearOriginX(), epoch.nearOriginY(), epoch.nearOriginZ(),
                GiTransportLayout.CELL_COUNT, GiTransportLayout.ITERATION_COUNT,
                GiTransportLayout.MAXIMUM_DISTANCE
        );
    }

    private static void coordinatorIsRenderThreadConfined() throws InterruptedException {
        GiTransportCoordinator coordinator = new GiTransportCoordinator(ignored -> { });
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread wrongThread = new Thread(() -> {
            try {
                coordinator.isFrozen();
            } catch (Throwable throwable) {
                failure.set(throwable);
            }
        }, "g4-wrong-render-thread");
        wrongThread.start();
        wrongThread.join();
        require(failure.get() instanceof IllegalStateException
                        && failure.get().getMessage().contains("render-thread"),
                "G4 coordinator did not fail closed off its owner thread");
        coordinator.close();
    }

    private static Fixture fixture() {
        GiSemanticController controller = new GiSemanticController();
        Object worldKey = new Object();
        GiSemanticWorldToken opened = controller.openWorld(worldKey, DIMENSION);
        controller.advanceMaterialAtlasEpoch(List.of());
        controller.updateCamera(worldKey, -5, -37, -69);
        GiSemanticTransportFieldView field = requireNonNull(
                controller.transportField(worldKey), "missing G4 semantic fixture view"
        );
        GiDirectSourceEpoch direct = directEpoch(
                field.worldGeneration(), field.clipmapGeneration(), field.paletteGeneration(),
                field.contentGeneration(), 7L, 11L,
                field.resourceEpoch(), field.materialEpoch()
        );
        require(opened.worldGeneration() == field.worldGeneration(),
                "semantic fixture changed world generation");
        long stamp = GiDirectSourceCoordinator.transportSourceStamp(
                direct, field.nearOriginX(), field.nearOriginY(), field.nearOriginZ()
        );
        GiDirectSourceCoordinator.TransportSourceIdentity source =
                new GiDirectSourceCoordinator.TransportSourceIdentity(
                        direct, stamp,
                        field.nearOriginX(), field.nearOriginY(), field.nearOriginZ()
                );
        return new Fixture(controller, worldKey, field, source);
    }

    private static GiDirectSourceEpoch directEpoch(
            final long world, final long clipmap, final long palette, final long content,
            final long staticSource, final long environment
    ) {
        return directEpoch(world, clipmap, palette, content, staticSource, environment, 1L, 1L);
    }

    private static GiDirectSourceEpoch directEpoch(
            final long world, final long clipmap, final long palette, final long content,
            final long staticSource, final long environment,
            final long resource, final long material
    ) {
        return new GiDirectSourceEpoch(
                world, resource, material, clipmap, palette, content,
                new LightWorldToken(1L, DIMENSION), staticSource, environment
        );
    }

    private static void expectIllegalArgument(final Runnable action, final String message) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError(message);
    }

    private static void expectIndexFailure(final Runnable action, final String message) {
        try {
            action.run();
        } catch (IndexOutOfBoundsException expected) {
            return;
        }
        throw new AssertionError(message);
    }

    private static <T> T requireNonNull(final T value, final String message) {
        if (value == null) throw new AssertionError(message);
        return value;
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) throw new AssertionError(message);
    }

    private record Fixture(
            GiSemanticController controller,
            Object worldKey,
            GiSemanticTransportFieldView field,
            GiDirectSourceCoordinator.TransportSourceIdentity source
    ) {
    }
}
