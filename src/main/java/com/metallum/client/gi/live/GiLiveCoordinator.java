package com.metallum.client.gi.live;

import com.metallum.Metallum;
import com.metallum.client.gi.semantic.GiSemanticTransportFieldView;
import com.metallum.client.gi.source.GiDirectSourceCoordinator;
import com.metallum.client.gi.source.GiDirectSourceEpoch;
import com.metallum.client.gi.source.GiDirectSourceLayout;
import com.metallum.client.gi.source.GiDynamicSourceSnapshot;
import com.metallum.client.lighting.AdvancedLightRegistry;
import com.metallum.client.lighting.EnvironmentDescriptor;
import com.metallum.client.lighting.LightWorldToken;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import net.minecraft.core.SectionPos;
import org.jspecify.annotations.Nullable;

import java.lang.foreign.MemorySegment;
import java.util.Objects;
import java.util.function.Consumer;

/** Bounded, source-tick-gated G6 incremental transport and exact-valid publication owner. */
public final class GiLiveCoordinator implements AutoCloseable {
    public static final int STATUS_NO_WORK = 0;
    /** A compatible successor is deferred; the last proven receiver history remains usable. */
    public static final int STATUS_RETAINED_HISTORY = 2;
    /** Typed Metal timeout/OOM recovery is waiting through a bounded submit backoff. */
    public static final int STATUS_RECOVERY_COOLDOWN = -12;
    public static final int STATUS_INPUT_NOT_READY = -7;
    public static final int STATUS_ASYNC_COMPLETION_FAILED = -11;
    static final int FULL_RESET_STABLE_PUBLICATION_SUBMITS = 10;
    // A placed light reaches at most 12.75 blocks from its center. A dense
    // aggregate can add the diagonal between block centers in an 8-block cell.
    private static final int BLOCK_SOURCE_SECTION_PAD = 26;
    // Retained near read masks, G6 packet ownership, per-slot sizes, headers and owner growth.
    static final long LIVE_SCHEDULER_GROWTH_BYTES = 4_096L;
    public static final long G2_G3_ACCOUNTED_BYTES = 19_476_392L
            + LIVE_SCHEDULER_GROWTH_BYTES
            + GiDirectSourceLayout.STATIC_QUERY_BATCH_ACCOUNTED_BYTES
            + com.metallum.client.gi.semantic.GiCoarseTopology.CPU_BYTES
            + 4_833_280L; // G3 proof packet growth plus persistent fine proof buffers.
    /** Resident census includes persistent packets and topology; it excludes retired contexts. */
    public static final long RESIDENT_BUDGET_BYTES = 32L * 1024L * 1024L;
    /** Approved peak allowance includes one retiring G3/G6 native generation. */
    public static final long TOTAL_BUDGET_BYTES = 48L * 1024L * 1024L;
    private static final boolean LATENCY_DIAGNOSTICS_ENABLED =
            "1".equals(System.getenv("METALLUM_BENCHMARK"));
    private static final boolean REFLECTION_MOTION_EPOCH_DIAGNOSTIC =
            "1".equals(System.getenv("METALLUM_REFLECTION_COVERAGE_MOTION_DIAGNOSTIC"));
    private static volatile String reflectionMotionDiagnosticPhase = "ROUTE_SETUP";
    private static volatile int reflectionMotionDiagnosticPhaseFrame = -1;
    private static volatile double reflectionMotionDiagnosticCameraX;
    private static volatile double reflectionMotionDiagnosticCameraY;
    private static volatile double reflectionMotionDiagnosticCameraZ;
    private static final boolean COVERAGE_TRACE_ENABLED = coverageTraceEnabled(
            LATENCY_DIAGNOSTICS_ENABLED, System.getenv("METALLUM_GI_LIVE_COVERAGE_TRACE"));
    static final int COVERAGE_TRACE_MAX_ROWS = 512;
    @Nullable private static final CoverageTraceReceiver COVERAGE_TRACE_RECEIVER =
            COVERAGE_TRACE_ENABLED ? CoverageTraceReceiver.parse(
                    System.getenv("METALLUM_GI_COVERAGE_RECEIVER")) : null;

    /** Read-only phase stamp used only by the opt-in reflection motion diagnostic. */
    public static void setReflectionMotionDiagnosticFrame(
            final String phase, final int phaseFrame, final double cameraX,
            final double cameraY, final double cameraZ
    ) {
        if (!REFLECTION_MOTION_EPOCH_DIAGNOSTIC) return;
        reflectionMotionDiagnosticPhase = Objects.requireNonNull(phase, "phase");
        reflectionMotionDiagnosticPhaseFrame = phaseFrame;
        reflectionMotionDiagnosticCameraX = cameraX;
        reflectionMotionDiagnosticCameraY = cameraY;
        reflectionMotionDiagnosticCameraZ = cameraZ;
    }

    /** Configured rendered surface point and exact Sodium axis face code, 1..6. */
    record CoverageTraceReceiver(double x, double y, double z, int faceCode) {
        CoverageTraceReceiver {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                    || faceCode < 1 || faceCode > 6) {
                throw new IllegalArgumentException("Invalid GI coverage receiver x,y,z,faceCode");
            }
        }

        static @Nullable CoverageTraceReceiver parse(final @Nullable String value) {
            if (value == null || value.isBlank()) return null;
            String[] parts = value.split(",", -1);
            if (parts.length != 4) {
                throw new IllegalArgumentException("GI coverage receiver requires x,y,z,faceCode");
            }
            return new CoverageTraceReceiver(Double.parseDouble(parts[0].strip()),
                    Double.parseDouble(parts[1].strip()), Double.parseDouble(parts[2].strip()),
                    Integer.parseInt(parts[3].strip()));
        }

        long footprint(final int originX, final int originY, final int originZ) {
            int axis = (faceCode - 1) / 2;
            double normal = (faceCode & 1) == 1 ? -1.0 : 1.0;
            // Mirror the vertex receiver's world-space inward face offset before lookup.
            double localX = (x - (axis == 0 ? normal / 1024.0 : 0.0) - originX)
                    / (GiLiveLayout.EDGE * GiDirectSourceLayout.cellSizeBlocks(0));
            double localY = (y - (axis == 1 ? normal / 1024.0 : 0.0) - originY)
                    / (GiLiveLayout.EDGE * GiDirectSourceLayout.cellSizeBlocks(0));
            double localZ = (z - (axis == 2 ? normal / 1024.0 : 0.0) - originZ)
                    / (GiLiveLayout.EDGE * GiDirectSourceLayout.cellSizeBlocks(0));
            if (localX < 0.0 || localX >= 1.0 || localY < 0.0 || localY >= 1.0
                    || localZ < 0.0 || localZ >= 1.0) return 0L;
            return GiLiveReceiverShaderPatcher.exactTrilinearFootprintMask(localX, localY, localZ);
        }
    }

    private enum EpochTransition {
        PROVISIONAL(false, true),
        RETAINED_PROVISIONAL(true, false),
        RETAINED_PROVISIONAL_NEW_LATENCY(true, true),
        FULL_RESET_ROOT_CHILD(false, false),
        AUTHORITATIVE_HANDOFF(true, false),
        AUTHORITATIVE_REBASE(false, false);

        private final boolean retainCapturedBasis;
        private final boolean startsLatency;

        EpochTransition(
                final boolean retainCapturedBasis,
                final boolean startsLatency
        ) {
            this.retainCapturedBasis = retainCapturedBasis;
            this.startsLatency = startsLatency;
        }
    }

    private final Thread ownerThread = Thread.currentThread();
    private final long deviceGeneration;
    private final GiDirectSourceCoordinator direct;
    private final GiLiveGpuResources resources;
    private final GiLivePublication publication = new GiLivePublication();
    private final GiLiveLatencyTracker latency = new GiLiveLatencyTracker();
    private final GiLiveDirtyScheduler scheduler = new GiLiveDirtyScheduler();
    private final GiLiveCompletionTracker completion = new GiLiveCompletionTracker();
    private final GiLiveRecoveryPolicy recoveryPolicy = new GiLiveRecoveryPolicy();
    private final int[][] drainedBricks =
            new int[GiLiveLayout.IN_FLIGHT_SLOTS][GiLiveLayout.MAX_BRICKS_PER_SUBMIT];
    private final GiLiveUpdateClass[] drainedClasses =
            new GiLiveUpdateClass[GiLiveLayout.MAX_BRICKS_PER_SUBMIT];
    private final long[] requiredMasks = new long[GiLiveLayout.CASCADE_COUNT];
    private final long[] conservativeMasks = new long[GiLiveLayout.CASCADE_COUNT];
    private final long[] coalescedMasks = new long[GiLiveLayout.CASCADE_COUNT];
    private final long[] observedAffectedMasks = new long[GiLiveLayout.CASCADE_COUNT];
    private final long[] deferredAffectedMasks = new long[GiLiveLayout.CASCADE_COUNT];
    private final long[] reducedSourceMasks = new long[GiLiveLayout.CASCADE_COUNT];
    private final long[] receiverReductionMasks = new long[GiLiveLayout.CASCADE_COUNT];
    private final long[] reductionSections = new long[AdvancedLightRegistry.GI_REDUCTION_HISTORY_LIMIT];
    @Nullable private LightWorldToken handledReductionWorld;
    private long handledReductionEpoch;
    private final long[] exactMasks = new long[GiLiveLayout.CASCADE_COUNT];
    private final long[] handoffRetainedMasks = new long[GiLiveLayout.CASCADE_COUNT];
    private final long[] authoritativeBaseExactMasks = new long[GiLiveLayout.CASCADE_COUNT];
    private final long[] observedBrickStamps = new long[GiDirectSourceLayout.TOTAL_BRICKS];
    private final long[] observedGeometryMutations = new long[GiLiveLayout.CASCADE_COUNT];
    private final int[] observedOrigins = new int[GiLiveLayout.CASCADE_COUNT * 3];
    /** World grid currently owned by each physical receiver-atlas cascade. */
    private final int[] receiverOrigins = new int[GiLiveLayout.CASCADE_COUNT * 3];
    private final int[] scrollDeltaXBlocks = new int[GiLiveLayout.CASCADE_COUNT];
    private final int[] scrollDeltaYBlocks = new int[GiLiveLayout.CASCADE_COUNT];
    private final int[] scrollDeltaZBlocks = new int[GiLiveLayout.CASCADE_COUNT];
    private final boolean[] scrollCascade = new boolean[GiLiveLayout.CASCADE_COUNT];
    private final GiLiveCascadePreparationState cascadePreparation =
            new GiLiveCascadePreparationState();
    private final boolean[] authoritativeMask = new boolean[GiLiveLayout.CASCADE_COUNT];
    private final GiDirectSourceCoordinator.LiveSource[] authoritativeSources =
            new GiDirectSourceCoordinator.LiveSource[GiLiveLayout.CASCADE_COUNT];

    @Nullable private GiLiveEpoch activeEpoch;
    private GiLiveUpdateClass activeUpdateClass = GiLiveUpdateClass.FULL_RESET;
    private GiLiveLayout.ResetKind activeResetKind = GiLiveLayout.ResetKind.EXPLICIT;
    private boolean activeEpochAuthoritative;
    private boolean preserveExact;
    private int resetCascadeHistoryMask;
    private int nextCascadeToEnqueue;
    private long nextEpochVersion;
    private long logicalSourceTick;
    private long lastInputSourceTick = Long.MIN_VALUE;
    private long firstAffectedSubmitIndex = -1L;
    @Nullable private GiLiveUpdateClass deferredUpdateClass;
    private long deferredFirstAffectedSubmitIndex = -1L;
    private boolean deferredSourceMaskUnknown;
    /** The deferred reset was opened by a missing G3 environment identity. */
    private boolean deferredEnvironmentIdentityUnavailable;
    private boolean capturedBasisAvailable;
    private boolean workAdmissionOccurred;
    private boolean fullResetRootOpen;
    private int fullResetStablePublicationSubmits;
    private long lastFullResetStableSubmit = -1L;
    private boolean admissionLogged;
    private boolean receiverOriginsKnown;
    private boolean geometryStampBaselineValid;
    /** Sticky geometry replay debt, cleared only by a current full G6 cascade receipt. */
    private long pendingGeometryDebtCascadeMask;
    private final long[] geometryDebtSerials = new long[GiLiveLayout.CASCADE_COUNT];
    private final long[] geometryPlanSerials = new long[GiLiveLayout.CASCADE_COUNT];

    // Low-frequency reset/scroll receipts. These primitives let the benchmark distinguish an
    // upstream G3 source wait from G6 remap/admission/completion without allocating per-frame
    // trace objects or changing the fixed latency histogram contract.
    @Nullable private GiLiveUpdateClass latencyDiagnosticClass;
    private long latencyDiagnosticFirstAffectedSubmitIndex = -1L;
    private long latencyDiagnosticBeginSubmitIndex = -1L;
    private long latencyFirstNearScrollRemapSubmitIndex = -1L;
    private long latencyFirstNearSourceSubmitIndex = -1L;
    private long latencyFirstNearAdmissionSubmitIndex = -1L;
    private long latencyDiagnosticEpochTransitions;
    private long latencyStartG3DirectDispatches = -1L;
    private long latencyStartG3Completed = -1L;
    private int latencyStartG3Pending = -1;
    private int latencyStartG3InFlight = -1;
    private long coverageTraceSubmitIndex = -1L;
    private long coverageTraceFirstAffected = -1L;
    private int coverageTraceRows;
    private long coverageTraceDropped;
    private boolean coverageTraceSourceMaskExact;

    private boolean observed;
    @Nullable private String observedDimension;
    private long observedWorld;
    private long observedResource;
    private long observedMaterial;
    private long observedClipmap;
    private long observedPalette;
    private long observedContent;
    private long observedStatic;
    private long observedDynamic;
    private long observedDynamicHash;
    private long observedEnvironmentDigest;
    private boolean observedStaticHealthy;

    public GiLiveCoordinator(
            final MemorySegment device,
            final MemorySegment commandQueue,
            final GiDirectSourceCoordinator direct,
            final long deviceGeneration,
            final Consumer<MemorySegment> deferredRelease
    ) {
        if (deviceGeneration <= 0L) {
            throw new IllegalArgumentException("G6 device generation must be positive");
        }
        this.deviceGeneration = deviceGeneration;
        this.direct = Objects.requireNonNull(direct, "direct");
        this.resources = GiLiveGpuResources.create(
                Objects.requireNonNull(device, "device"),
                Objects.requireNonNull(commandQueue, "commandQueue"),
                direct.liveOwner(), Objects.requireNonNull(deferredRelease, "deferredRelease")
        );
        if (this.resources == null) {
            throw new IllegalStateException("Native G6 live context creation returned null");
        }
        long accounted = accountedBytes();
        if (accounted > RESIDENT_BUDGET_BYTES) {
            this.resources.close();
            throw new IllegalStateException(
                    "G6 resident memory census exceeds the 32 MiB cap: " + accounted
                            + " > " + RESIDENT_BUDGET_BYTES
            );
        }
    }

    /** Encodes one bounded brick batch and grants one allowance per renderer/source tick. */
    public int observeAndEncode(
            final MemorySegment commandBuffer,
            final MemorySegment fence,
            final int inFlightSlot,
            final GiSemanticTransportFieldView field,
            final GiDynamicSourceSnapshot dynamic,
            final EnvironmentDescriptor environment,
            final AdvancedLightRegistry registry,
            final long inputSourceTick,
            final long submitIndex
    ) {
        try {
            return observeAndEncodeCurrent(commandBuffer, fence, inFlightSlot, field, dynamic,
                    environment, registry, inputSourceTick, submitIndex);
        } catch (AdmissionFailure failure) {
            return recoverRejectedAdmission(failure.status, submitIndex);
        }
    }

    private static final class AdmissionFailure extends RuntimeException {
        private final int status;

        private AdmissionFailure(final int status) {
            super("Native G6 invalidation failed with status " + status);
            this.status = status;
        }
    }

    private int observeAndEncodeCurrent(
            final MemorySegment commandBuffer,
            final MemorySegment fence,
            final int inFlightSlot,
            final GiSemanticTransportFieldView field,
            final GiDynamicSourceSnapshot dynamic,
            final EnvironmentDescriptor environment,
            final AdvancedLightRegistry registry,
            final long inputSourceTick,
            final long submitIndex
    ) {
        assertOwnerThread();
        Objects.requireNonNull(field, "field");
        Objects.requireNonNull(dynamic, "dynamic");
        Objects.requireNonNull(environment, "environment");
        Objects.requireNonNull(registry, "registry");
        if (MetalNativeBridge.isNullHandle(commandBuffer)
                || inputSourceTick < 0L || submitIndex < 0L) {
            throw new IllegalArgumentException("Invalid G6 submission input");
        }
        requireDynamicWorld(field, dynamic);
        java.util.Arrays.fill(this.receiverReductionMasks, 0L);
        if (COVERAGE_TRACE_ENABLED) this.coverageTraceSubmitIndex = submitIndex;
        advanceSourceTick(inputSourceTick);
        observeGeometryChanges(field);
        long staticEpoch = this.direct.observedLiveStaticSourceEpoch();
        boolean staticHealthy = this.direct.liveStaticSourceObservationIsCurrent(
                registry, field.world().dimensionId()
        );
        // G3 deliberately coalesces renderer environment samples while an accepted direct
        // generation is still converging. G6 must key invalidation to that admitted identity,
        // not to a newer raw descriptor which the attached direct field cannot yet serve.
        long environmentDigest = this.direct.observedLiveEnvironmentDigest();
        GiLiveGpuResources.Stats stats = this.resources.stats();
        if (this.recoveryPolicy.coolingDown(submitIndex)) {
            publishFinalTelemetry(stats);
            return STATUS_RECOVERY_COOLDOWN;
        }
        if (this.recoveryPolicy.finishCooldownIfDue(submitIndex)) {
            this.completion.resetFailureStreak();
        }
        int retirementStatus = retirePendingBatch(stats, submitIndex);
        if (retirementStatus != GiLiveLayout.STATUS_OK) {
            publishFinalTelemetry(this.resources.stats());
            return retirementStatus;
        }
        traceCoverageSnapshot(stats, "POST_RETIRE");
        LightWorldToken lightWorld = dynamic.epoch().world();
        long reductionEpoch = registry.blockLightReductionEpochForGi(lightWorld);
        boolean reductionPending = reductionEpoch > 0L
                && (!lightWorld.equals(this.handledReductionWorld)
                || reductionEpoch > this.handledReductionEpoch);
        boolean scopeReductionToPhysicalGrid = false;
        if (reductionPending) {
            // While G3 and an older atlas writer converge, suppress the spatial
            // reach of reductions on the grids that terrain is actually sampling.
            if (stats.buildInFlight() || !staticHealthy || staticEpoch < reductionEpoch
                    || !this.direct.copyObservedLiveAffectedBrickMasks(
                            field, staticEpoch, environmentDigest, dynamic.epoch().sourceEpoch(),
                            dynamic.sourceHash(), this.reducedSourceMasks)) {
                publishFinalTelemetry(stats);
                return prepareReceiverReductionMasks(field, registry, lightWorld, stats.receiverVisibleMask())
                        ? STATUS_RETAINED_HISTORY : STATUS_INPUT_NOT_READY;
            }
            for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
                this.reducedSourceMasks[cascade] = expandTransportHalo(this.reducedSourceMasks[cascade]);
            }
            if (!sameObservedOrigins(field) || !receiverOriginsMatch(field)) {
                scopeReductionToPhysicalGrid = prepareReceiverReductionMasks(
                        field, registry, lightWorld, stats.receiverVisibleMask());
            }
        }
        if (!sourceEnvironmentIdentityReady(environmentDigest)) {
            traceCoverageSnapshot(stats, "G3_ENVIRONMENT_UNAVAILABLE");
            // A temporarily unavailable G3 identity cannot authorize new transport work.  A
            // same-world, same-grid atlas is nevertheless still a spatially valid last-proven
            // receiver history: keep it visible while recording a conservative full reset for
            // the eventual successor. Structural/world/origin changes remain exact-zero.
            boolean retainReceiverHistory = unavailableEnvironmentHistoryCanBind(
                    this.fullResetRootOpen,
                    this.observed,
                    sameObservedStructuralRoot(field),
                    sameObservedOrigins(field),
                    this.observedEnvironmentDigest
            );
            if (this.observed) {
                recordDeferredObservation(GiLiveUpdateClass.FULL_RESET, submitIndex);
                this.deferredSourceMaskUnknown = true;
                this.deferredEnvironmentIdentityUnavailable = true;
            }
            publishFinalTelemetry(stats);
            return retainReceiverHistory ? STATUS_RETAINED_HISTORY : STATUS_INPUT_NOT_READY;
        }
        // Missing G3 metadata is not itself a world mutation. If the exact admitted identity
        // returns and every other observed input is unchanged, consume the conservative marker
        // now. Leaving it queued would merge a stale FULL_RESET into the next unrelated block
        // update and briefly zero the receiver long after the transient had recovered.
        if (recoveredUnavailableEnvironmentMatchesObserved(
                this.deferredEnvironmentIdentityUnavailable,
                this.deferredUpdateClass,
                this.observedEnvironmentDigest,
                environmentDigest,
                observationMatchesExceptEnvironment(
                        field, dynamic, staticEpoch, staticHealthy
                )
        )) {
            clearDeferredObservation();
        }
        reconcileExactReadyMasks(stats);
        boolean changed = reductionPending || observationChanged(
                field, dynamic, staticEpoch, staticHealthy, environmentDigest
        );
        if (changed && !reductionPending) {
            GiLiveUpdateClass pendingClass = classifyObservation(
                    field, dynamic, staticEpoch, staticHealthy, environmentDigest
            );
            if (shouldHoldCompletedFullResetPublication(
                    this.fullResetRootOpen, this.activeEpochAuthoritative,
                    stats.allCascadesReady(), sameObservedStructuralRoot(field),
                    sameObservedOrigins(field), pendingClass
            )) {
                recordDeferredObservation(pendingClass, submitIndex);
                recordDeferredSourceMasks(
                        field, dynamic, staticEpoch, staticHealthy, environmentDigest
                );
                // Keep one bounded, fully-exact publication interval observable by terrain and
                // other consumers. Compatible child dirt is accumulated and applied immediately
                // after the interval; scroll and structural reset never enter this path.
                observeCompletion(stats, submitIndex);
                publishFinalTelemetry(stats);
                return STATUS_RETAINED_HISTORY;
            }
        }
        if (changed) {
            // The accepted batch owns shared atlas writes until its asynchronous receipt. An
            // epoch rotation here could capture pre-completion masks while the old encoder later
            // publishes new-origin texels. Consume the receipt first, then coalesce latest input.
            if (stats.buildInFlight()) {
                recordDeferredObservation(
                        classifyObservation(
                                field, dynamic, staticEpoch, staticHealthy, environmentDigest
                        ),
                        submitIndex
                );
                recordDeferredSourceMasks(
                        field, dynamic, staticEpoch, staticHealthy, environmentDigest
                );
                publishFinalTelemetry(stats);
                // The current atlas predates this compatible incremental/scroll successor, but
                // still contains a spatially valid, last-proven field. Keep it visible until the
                // accepted writer retires; beginObservedUpdate will then publish per-brick
                // history masks for the successor. Structural resets remain globally fail-closed.
                return canRetainDeferredHistory(
                        this.deferredUpdateClass, field, environmentDigest
                ) ? STATUS_RETAINED_HISTORY : STATUS_INPUT_NOT_READY;
            }
            beginObservedUpdate(
                    field, dynamic, staticEpoch, staticHealthy, environmentDigest, submitIndex,
                    reductionPending, scopeReductionToPhysicalGrid
            );
            if (reductionPending) {
                this.handledReductionWorld = lightWorld;
                this.handledReductionEpoch = reductionEpoch;
            }
            stats = this.resources.stats();
        } else {
            clearDeferredObservation();
        }
        // Readiness belongs to the final identity observed by this submit. An old epoch becoming
        // ready in the same submit that invalidates it is not a visible recovery receipt.
        observeCompletion(stats, submitIndex);
        publishFinalTelemetry(stats);
        long dynamicEpoch = dynamic.epoch().sourceEpoch();
        long dynamicHash = dynamic.sourceHash();
        if (stats.buildInFlight()) {
            // An observation change, reduction, scroll or remap must always wait for
            // the owned atlas writes. Only continue the same prepared C0 plan.
            if (changed || !staticHealthy || !this.activeEpochAuthoritative
                    || !this.authoritativeMask[0] || !this.cascadePreparation.isPrepared(0)
                    || this.scrollCascade[0] || !this.scheduler.nextBatchIsNear()
                    || !this.completion.canExtend(this.activeEpoch, stats.fieldGeneration(),
                            stats.transportDispatches(), stats.rejectedCount())) {
                return GiLiveLayout.STATUS_BUSY;
            }
            return encodeScheduledBricks(commandBuffer, fence, inFlightSlot, field,
                    inputSourceTick, submitIndex, dynamicEpoch, dynamicHash, stats);
        }
        GiDirectSourceCoordinator.LiveSource available = staticHealthy
                ? firstAvailableSource(
                        commandBuffer, fence, dynamicEpoch, dynamicHash, inputSourceTick,
                        submitIndex
                ) : null;
        boolean compatibleSource = available != null && sourceMatchesObservation(field, available, dynamic);
        if (!compatibleSource && shouldEncodeProvisionalNearScrollRemap(
                this.activeEpochAuthoritative,
                this.activeUpdateClass,
                this.scrollCascade[0],
                this.cascadePreparation.isPrepared(0)
        )) {
            GiLiveEpoch epoch = Objects.requireNonNull(this.activeEpoch, "activeEpoch");
            long dispatchBaseline = stats.transportDispatches();
            long rejectBaseline = stats.rejectedCount();
            int status = this.resources.encodeScrollRemap(
                    commandBuffer, fence, inFlightSlot, epoch, field, 0,
                    this.requiredMasks[0]
            );
            if (!nativeSubmissionAccepted(status)) {
                reportRejectedAdmission(status, epoch, 0, true, true, true);
                return recoverRejectedAdmission(status, submitIndex);
            }
            markFirstNearScrollRemap(submitIndex);
            this.workAdmissionOccurred = true;
            this.capturedBasisAvailable = false;
            this.cascadePreparation.markAcceptedAdmission(0);
            advanceReceiverOrigin(epoch, 0);
            this.completion.admit(
                    0, 0, true, 0L, epoch.version(),
                    dispatchBaseline, rejectBaseline
            );
            publishFinalTelemetry(this.resources.stats());
            return status;
        }

        if (available == null) {
            traceCoverageSnapshot(stats, "G3_SOURCE_UNAVAILABLE");
            // G3 source availability authorizes new writes, while native's current receiver
            // masks authorize retained draws. A transient source gap cannot zero an already
            // authoritative compatible receiver tuple.
            return provisionalReceiverHistoryCanBind(
                    this.activeEpochAuthoritative, this.preserveExact,
                    this.activeUpdateClass, this.cascadePreparation.isPrepared(0)
            ) ? STATUS_NO_WORK : unavailableAuthoritativeSourceStatus(
                    false, stats.receiverVisibleMask()
            );
        }
        if (!compatibleSource) {
            traceCoverageSnapshot(stats, "G3_SOURCE_IDENTITY_MISMATCH");
            return provisionalReceiverHistoryCanBind(
                    this.activeEpochAuthoritative, this.preserveExact,
                    this.activeUpdateClass, this.cascadePreparation.isPrepared(0)
            ) ? STATUS_NO_WORK : unavailableAuthoritativeSourceStatus(
                    false, stats.receiverVisibleMask()
            );
        }
        if (!this.activeEpochAuthoritative
                || !matchesAuthoritative(this.activeEpoch, field, available, dynamic)) {
            installAuthoritativeEpoch(field, available, dynamic, submitIndex);
            stats = this.resources.stats();
            publishFinalTelemetry(stats);
        }

        // A compatible handoff retains the provisional near remap. A coarser cascade with a
        // proven source can refill its atlas while the near direct field is still converging.
        int firstUnplanned = GiLiveLayout.CASCADE_COUNT;
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            if (this.authoritativeMask[cascade]) continue;
            int planStatus = prepareCascadePlan(
                    cascade, commandBuffer, fence, dynamicEpoch, dynamicHash, inputSourceTick,
                    submitIndex
            );
            if (planStatus == STATUS_INPUT_NOT_READY) {
                traceCoverageSnapshot(stats, "G3_PLAN_UNAVAILABLE");
                firstUnplanned = Math.min(firstUnplanned, cascade);
                if (!this.preserveExact) break;
                continue;
            }
            if (planStatus != GiLiveLayout.STATUS_OK) {
                return recoverRejectedAdmission(planStatus, submitIndex);
            }
            enqueueCascade(cascade);
        }
        this.nextCascadeToEnqueue = firstUnplanned;
        // Authoritative plan refinement is synchronous and may restore a fully exact near
        // cascade from the captured basis without dispatching a brick. Sample that final
        // end-of-submit identity; otherwise continuous children can provisional-zero near every
        // frame and hide its restored SLA receipt forever.
        stats = this.resources.stats();
        reconcileExactReadyMasks(stats);
        observeCompletion(stats, submitIndex);
        publishFinalTelemetry(stats);
        if (firstUnplanned < GiLiveLayout.CASCADE_COUNT && this.scheduler.pendingCount() == 0) {
            // With no authoritative cascade, the provisional tuple cannot authorize this frame.
            // Once any current cascade is authoritative, unplanned outer cascades remain exact
            // zero/per-brick fail-closed and the restored near mask is safe to bind visibly.
            return unavailableAuthoritativeSourceStatus(
                    hasAnyAuthoritativePlan(), stats.receiverVisibleMask()
            );
        }
        if (this.scheduler.pendingCount() == 0) return STATUS_NO_WORK;

        return encodeScheduledBricks(commandBuffer, fence, inFlightSlot, field,
                inputSourceTick, submitIndex, dynamicEpoch, dynamicHash, stats);
    }

    private int encodeScheduledBricks(
            final MemorySegment commandBuffer, final MemorySegment fence, final int inFlightSlot,
            final GiSemanticTransportFieldView field, final long inputSourceTick,
            final long submitIndex, final long dynamicEpoch, final long dynamicHash,
            GiLiveGpuResources.Stats stats
    ) {
        GiLiveEpoch epoch = Objects.requireNonNull(this.activeEpoch, "activeEpoch");
        boolean continuation = this.completion.pending();
        int[] bricks = this.drainedBricks[this.completion.dispatchCount()];
        int count = this.scheduler.drainTo(
                epoch, this.logicalSourceTick, bricks, this.drainedClasses
        );
        if (count == 0) return STATUS_NO_WORK;
        int cascade = GiDirectSourceLayout.cascadeForBrickId(bricks[0]);
        long batchMask = 0L;
        for (int index = 0; index < count; index++) {
            if (GiDirectSourceLayout.cascadeForBrickId(bricks[index]) != cascade) {
                this.scheduler.retryBatch(epoch, bricks, count);
                throw new IllegalStateException("G6 near-to-far scheduler crossed cascades");
            }
            int local = bricks[index]
                    - cascade * GiLiveLayout.BRICKS_PER_CASCADE;
            batchMask |= 1L << local;
        }
        GiDirectSourceCoordinator.LiveSource source = this.direct.liveTransportSourceForSubmit(
                cascade, dynamicEpoch, dynamicHash,
                commandBuffer, fence, inputSourceTick
        );
        if (source == null) {
            traceCoverageSnapshot(stats, "G3_SOURCE_RETRY");
            this.scheduler.retryBatch(epoch, bricks, count);
            // Source ownership can advance between planning and the bounded cascade submit. The
            // retry is safe, and a compatible prepared receiver history must not blink to zero
            // for that transient miss. An authoritative scroll handoff resets the Java prepared
            // bit even though native has already remapped all three current receiver masks, so
            // use the actual native per-cascade masks as the stronger fallback proof.
            stats = this.resources.stats();
            return retrySourceHistoryCanBind(
                    this.preserveExact, this.activeUpdateClass,
                    this.cascadePreparation.isPrepared(0)
            ) || hasSampleableReceiverHistory(stats.receiverVisibleMask())
                    ? STATUS_RETAINED_HISTORY : STATUS_INPUT_NOT_READY;
        }
        if (cascade == 0) markFirstNearSource(submitIndex);
        boolean prepare = this.cascadePreparation.requiresPreparation(cascade);
        if (continuation && (cascade != 0 || prepare || this.authoritativeSources[0] == null
                || this.authoritativeSources[0].sourceStamp() != source.sourceStamp()
                || (this.completion.batchMask() & batchMask) != 0L)) {
            this.scheduler.retryBatch(epoch, bricks, count);
            return GiLiveLayout.STATUS_BUSY;
        }
        long dispatchBaseline = stats.transportDispatches();
        long rejectBaseline = stats.rejectedCount();
        int status = this.resources.encodeBricks(
                commandBuffer, fence, inFlightSlot, epoch, source, field,
                batchMask, count, prepare ? this.requiredMasks[cascade] : 0L,
                prepare, this.preserveExact, prepare && this.scrollCascade[cascade], continuation
        );
        if (!nativeSubmissionAccepted(status)) {
            reportRejectedAdmission(status, epoch, cascade, prepare,
                    prepare && this.scrollCascade[cascade], false);
            this.scheduler.retryBatch(epoch, bricks, count);
            if (prepare) {
                // Native may have rolled a failed prepared admission back to exact zero.
                // Conservative Java truth must never retain more coverage than native.
                this.exactMasks[cascade] = 0L;
            }
            return recoverRejectedAdmission(status, submitIndex);
        }
        if (cascade == 0) {
            if (prepare && this.scrollCascade[0]) markFirstNearScrollRemap(submitIndex);
            markFirstNearAdmission(submitIndex);
        }
        this.workAdmissionOccurred = true;
        this.capturedBasisAvailable = false;
        this.cascadePreparation.markAcceptedAdmission(cascade);
        if (prepare) advanceReceiverOrigin(epoch, cascade);
        if (continuation) {
            this.completion.append(count, batchMask);
        } else {
            this.completion.admit(
                    count, cascade, prepare, batchMask, epoch.version(),
                    dispatchBaseline, rejectBaseline
            );
        }
        publishFinalTelemetry(this.resources.stats());
        return status;
    }

    public int bindVertex(
            final MemorySegment renderEncoder, final int inFlightSlot, final boolean carrierSafe
    ) {
        assertOwnerThread();
        return this.resources.bindVertex(renderEncoder, inFlightSlot, carrierSafe,
                this.receiverReductionMasks[0], this.receiverReductionMasks[1], this.receiverReductionMasks[2]);
    }

    private boolean prepareReceiverReductionMasks(
            final GiSemanticTransportFieldView field, final AdvancedLightRegistry registry,
            final LightWorldToken lightWorld, final int visibleMask
    ) {
        if (!this.receiverOriginsKnown || !sameObservedStructuralRoot(field)
                || !hasCompatibleReceiverCascade(field) || !hasSampleableReceiverHistory(visibleMask)) {
            return false;
        }
        long afterEpoch = lightWorld.equals(this.handledReductionWorld) ? this.handledReductionEpoch : 0L;
        int count = registry.copyBlockLightReductionSectionsForGi(lightWorld, afterEpoch, this.reductionSections);
        if (count <= 0) return false;
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            int offset = cascade * 3;
            long affected = 0L;
            for (int index = 0; index < count; index++) {
                affected |= reducedSourceSectionMask(cascade, this.receiverOrigins[offset],
                        this.receiverOrigins[offset + 1], this.receiverOrigins[offset + 2],
                        this.reductionSections[index]);
            }
            this.receiverReductionMasks[cascade] = expandTransportHalo(affected);
        }
        return true;
    }

    static long reducedSourceSectionMask(
            final int cascade, final int originX, final int originY, final int originZ, final long section
    ) {
        int span = GiDirectSourceLayout.BRICK_EDGE_CELLS * GiDirectSourceLayout.cellSizeBlocks(cascade);
        int x = SectionPos.x(section) << 4;
        int y = SectionPos.y(section) << 4;
        int z = SectionPos.z(section) << 4;
        int firstX = firstReductionBrick(x, originX, span);
        int firstY = firstReductionBrick(y, originY, span);
        int firstZ = firstReductionBrick(z, originZ, span);
        int lastX = lastReductionBrick(x, originX, span);
        int lastY = lastReductionBrick(y, originY, span);
        int lastZ = lastReductionBrick(z, originZ, span);
        long mask = 0L;
        for (int bz = firstZ; bz <= lastZ; bz++) {
            for (int by = firstY; by <= lastY; by++) {
                for (int bx = firstX; bx <= lastX; bx++) {
                    int local = GiDirectSourceLayout.brickId(cascade, bx, by, bz)
                            % GiDirectSourceLayout.BRICKS_PER_CASCADE;
                    mask |= 1L << local;
                }
            }
        }
        return mask;
    }

    private static int firstReductionBrick(final int sectionBase, final int origin, final int brickSpan) {
        // A source volume touching the brick boundary is included on both sides.
        return Math.max(0, Math.floorDiv(sectionBase - BLOCK_SOURCE_SECTION_PAD - origin - 1, brickSpan));
    }

    private static int lastReductionBrick(final int sectionBase, final int origin, final int brickSpan) {
        return Math.min(GiDirectSourceLayout.BRICKS_PER_AXIS - 1,
                Math.floorDiv(sectionBase + 16 + BLOCK_SOURCE_SECTION_PAD - origin, brickSpan));
    }

    /** Ephemeral allocation-free telemetry view; consume primitive getters immediately. */
    public GiLiveGpuResources.Stats stats() { assertOwnerThread(); return this.resources.stats(); }
    public GiLivePublication.Snapshot publication() {
        assertOwnerThread(); return this.publication.snapshot();
    }
    public GiLiveLatencyTracker.Snapshot latency(final GiLiveUpdateClass updateClass) {
        assertOwnerThread(); return this.latency.snapshot(updateClass);
    }
    public long accountedBytes() {
        assertOwnerThread();
        long nativeBytes = this.resources.stats().allocatedBytes();
        return Math.addExact(G2_G3_ACCOUNTED_BYTES,
                Math.addExact(nativeBytes, GiLiveLayout.JAVA_PACKET_BYTES));
    }

    /** Benchmark admission only. Conservatively reserve a second native G3/G6 generation. */
    public long nativeRetirementReserveBytes() {
        assertOwnerThread();
        var source = this.direct.nativeStats();
        return source == null ? 0L : Math.addExact(source.accountedBytes(), this.resources.stats().allocatedBytes());
    }

    public static boolean fitsLiveBudgets(long resident, long retirementReserve) {
        return resident > 0L && resident <= RESIDENT_BUDGET_BYTES && retirementReserve > 0L
                && retirementReserve <= TOTAL_BUDGET_BYTES - resident;
    }

    /** Failure-only receipt carries the native guard even when NSLog is not retained. */
    private void reportRejectedAdmission(
            final int status, final GiLiveEpoch epoch, final int cascade,
            final boolean preparing, final boolean scrolling, final boolean remapOnly
    ) {
        if (status != GiLiveLayout.STATUS_REJECTED) return;
        int offset = cascade * 3;
        GiLiveEpoch.Origin next = epoch.origin(cascade);
        GiLiveGpuResources.Stats nativeStats = this.resources.stats();
        Metallum.LOGGER.warn(
                "[GI_G6] rejected admission: epoch={} cascade={} preparing={} scrolling={} "
                        + "remap_only={} class={} preserve={} authoritative={} "
                        + "next_origin=[{},{},{}] physical_origin=[{},{},{}] "
                        + "required_mask={} prepared={} captured_basis={} work_admitted={} "
                        + "native_reason={} native_reason_code={} recovery_kind={}",
                epoch.version(), cascade, preparing, scrolling, remapOnly,
                this.activeUpdateClass, this.preserveExact, this.activeEpochAuthoritative,
                next.x(), next.y(), next.z(), this.receiverOrigins[offset],
                this.receiverOrigins[offset + 1], this.receiverOrigins[offset + 2],
                Long.toHexString(this.requiredMasks[cascade]),
                this.cascadePreparation.isPrepared(cascade),
                this.capturedBasisAvailable, this.workAdmissionOccurred,
                GiLiveAdmissionRecovery.reasonName(nativeStats.lastFailureDomainKind(),
                        nativeStats.lastFailureCode()),
                nativeStats.lastFailureCode(), nativeStats.lastFailureRecoveryKind()
        );
    }

    /** A refused pre-encode admission can rebuild; never retry an ambiguous accepted remap. */
    private int recoverRejectedAdmission(final int status, final long submitIndex) {
        GiLiveGpuResources.Stats stats = this.resources.stats();
        if (!GiLiveAdmissionRecovery.canRebuild(status, stats.lastFailureDomainKind(),
                stats.lastFailureCode(), stats.lastFailureRecoveryKind(), stats.buildInFlight())) {
            return status;
        }
        return scheduleFreshEpochRebuild(stats, submitIndex, status);
    }

    private int scheduleFreshEpochRebuild(
            final GiLiveGpuResources.Stats stats, final long submitIndex, final int terminalStatus
    ) {
        this.recoveryPolicy.observeFailedBatch();
        int backoff = this.recoveryPolicy.schedule(submitIndex);
        if (backoff < 0) return terminalStatus;
        // A complete new observation transaction owns the next rebuild. Until then the caller
        // binds exact zero during cooldown. It cannot retain a rejected or cross-world basis.
        this.observed = false;
        this.capturedBasisAvailable = false;
        this.workAdmissionOccurred = false;
        this.fullResetRootOpen = true;
        this.fullResetStablePublicationSubmits = 0;
        this.lastFullResetStableSubmit = -1L;
        this.activeEpochAuthoritative = false;
        this.completion.clearAccepted();
        this.cascadePreparation.reset();
        clearDeferredObservation();
        Metallum.LOGGER.warn(
                "[GI_G6] bounded fresh-epoch rebuild: reason={} reason_code={} domain={} "
                        + "recovery_kind={} field={} source_tick={} backoff_submits={} attempt={}/{}",
                GiLiveAdmissionRecovery.reasonName(stats.lastFailureDomainKind(),
                        stats.lastFailureCode()),
                stats.lastFailureCode(), stats.lastFailureDomainKind(),
                stats.lastFailureRecoveryKind(), stats.fieldGeneration(), stats.sourceTick(), backoff,
                this.recoveryPolicy.recoveryCount(), GiLiveRecoveryPolicy.MAX_RECOVERIES_PER_EPISODE
        );
        publishFinalTelemetry(stats);
        return STATUS_RECOVERY_COOLDOWN;
    }

    /**
     * Explicit benchmark-only field inspection.  The live identity is retained inside the G6
     * resource owner so callers cannot accidentally pair coordinates with a stale epoch.
     */
    public int beginDebugProbe(
            final int[] cascades,
            final int[] worldXs,
            final int[] worldYs,
            final int[] worldZs
    ) {
        assertOwnerThread();
        return this.resources.beginDebugProbe(cascades, worldXs, worldYs, worldZs);
    }

    /** Non-blocking counterpart to {@link #beginDebugProbe(int[], int[], int[], int[])}. */
    public GiLiveGpuResources.@Nullable DebugProbeCapture pollDebugProbe() {
        assertOwnerThread();
        return this.resources.pollDebugProbe();
    }
    public int debugProbeLastStatus() {
        assertOwnerThread();
        return this.resources.debugProbeLastStatus();
    }
    public boolean admissionLogged() { assertOwnerThread(); return this.admissionLogged; }
    public void markAdmissionLogged() { assertOwnerThread(); this.admissionLogged = true; }

    /** One-shot benchmark-boundary diagnostics; never called from the steady render loop. */
    public String debugSummary() {
        assertOwnerThread();
        GiLiveGpuResources.Stats live = this.resources.stats();
        GiLiveDirtyScheduler.Telemetry schedulerStats = this.scheduler.telemetry();
        com.metallum.client.gi.source.GiDirectDirtyQueue.Telemetry directQueue =
                this.direct.queueTelemetry();
        com.metallum.client.gi.source.GiDirectSourceGpuResources.Stats directNative =
                this.direct.nativeStats();
        return "g6_native={ready=" + live.readyMask()
                + ",field=" + live.fieldGeneration()
                + ",source=" + live.sourceTick()
                + ",dispatches=" + live.transportDispatches()
                + ",cascades=" + live.cascadeBuilds0() + "/"
                + live.cascadeBuilds1() + "/" + live.cascadeBuilds2()
                + ",invalidations=" + live.invalidations() + "}"
                + " g6_queue={pending=" + schedulerStats.pending()
                + ",in_flight=" + schedulerStats.inFlight()
                + ",queued=" + schedulerStats.queued()
                + ",completed=" + schedulerStats.completed()
                + ",discarded=" + schedulerStats.discarded() + "}"
                + " class=" + this.activeUpdateClass
                + " latency_pending={class=" + this.latency.pendingClassification()
                + ",first=" + this.latency.pendingFirstAffectedSubmitIndex() + "}"
                + " authoritative=" + this.activeEpochAuthoritative
                + " basis_available=" + this.capturedBasisAvailable
                + " work_admitted=" + this.workAdmissionOccurred
                + " full_reset_root_open=" + this.fullResetRootOpen
                + " deferred={class=" + this.deferredUpdateClass
                + ",first=" + this.deferredFirstAffectedSubmitIndex
                + ",source_unknown=" + this.deferredSourceMaskUnknown + "}"
                + " next_cascade=" + this.nextCascadeToEnqueue
                + " exact=" + java.util.Arrays.toString(this.exactMasks)
                + " required=" + java.util.Arrays.toString(this.requiredMasks)
                + " base=" + java.util.Arrays.toString(this.authoritativeBaseExactMasks)
                + " prepared=" + this.cascadePreparation.debugSnapshot()
                + " g3_queue={pending=" + directQueue.pending()
                + ",in_flight=" + directQueue.inFlight()
                + ",queued=" + directQueue.queued()
                + ",completed=" + directQueue.completed()
                + ",discarded=" + directQueue.discarded()
                + ",full=" + directQueue.fullVolumeRebuilds() + "}"
                + (directNative == null ? " g3_native=null"
                : " g3_native={ready=" + directNative.ready()
                + ",in_flight=" + directNative.buildInFlight()
                + ",content=" + directNative.contentGeneration()
                + ",direct_dispatches=" + directNative.directInjectDispatches()
                + ",stale=" + directNative.staleRejects()
                + ",rejected=" + directNative.rejectedCount() + "}")
                + " g3_source=" + this.direct.liveSourceDebugSummary(
                        this.observedDynamic, this.observedDynamicHash
                );
    }

    @Override
    public void close() {
        assertOwnerThread();
        if (COVERAGE_TRACE_ENABLED) {
            GiLiveUpdateClass pending = this.latency.pendingClassification();
            if (pending != null) {
                finishCoverageTrace(pending, this.coverageTraceSubmitIndex,
                        this.resources.stats(), "OWNER_CLOSED");
            }
        }
        this.resources.close();
        this.activeEpoch = null;
    }

    private void beginObservedUpdate(
            final GiSemanticTransportFieldView field,
            final GiDynamicSourceSnapshot dynamic,
            final long staticEpoch,
            final boolean staticHealthy,
            final long environmentDigest,
            final long submitIndex,
            final boolean reductionPending,
            final boolean scopeReductionToPhysicalGrid
    ) {
        GiLiveUpdateClass observedUpdateClass = classifyObservation(
                field, dynamic, staticEpoch, staticHealthy, environmentDigest
        );
        // An observation deferred behind an accepted shared-atlas write owns the earliest
        // physical transition. Merge it before deciding whether the visible successor is only a
        // child of an already-open reset root. Otherwise a deferred structural reset followed by
        // a same-root source child can be mistaken for that child and leave an older SCROLL SLA
        // pending until unrelated receiver coverage happens to return.
        observedUpdateClass = GiLiveUpdateClass.merge(
                this.deferredUpdateClass, observedUpdateClass
        );
        // G3's exact reduction mask is in the destination grid. Retained terrain
        // can still sample the source grid until remap, including out-of-overlap slabs.
        boolean reductionNeedsReset = reductionPending && !scopeReductionToPhysicalGrid
                && (!sameObservedOrigins(field) || !receiverOriginsMatch(field));
        if (reductionNeedsReset) observedUpdateClass = GiLiveUpdateClass.FULL_RESET;
        boolean compatibleEnvironmentSuccessor = !reductionNeedsReset
                && hasCompatibleReceiverCascade(field)
                && compatibleEnvironmentSuccessor(
                field, environmentDigest
        );
        boolean retainedFullResetRoot = shouldRetainOpenFullResetChild(
                this.fullResetRootOpen,
                sameObservedStructuralRoot(field), sameObservedOrigins(field),
                this.exactMasks[0] == GiLiveLayout.ALL_BRICKS_MASK,
                observedUpdateClass
        );
        if (observedUpdateClass == GiLiveUpdateClass.FULL_RESET
                && !compatibleEnvironmentSuccessor) {
            this.fullResetRootOpen = true;
            this.fullResetStablePublicationSubmits = 0;
            this.lastFullResetStableSubmit = -1L;
        }
        long affectedSubmitIndex = this.deferredFirstAffectedSubmitIndex >= 0L
                ? this.deferredFirstAffectedSubmitIndex : submitIndex;
        boolean sourceIdentityChanged = sourceIdentityChanged(
                dynamic, staticEpoch, staticHealthy, environmentDigest
        );
        if (reductionPending
                && (observedUpdateClass != GiLiveUpdateClass.FULL_RESET || compatibleEnvironmentSuccessor)) {
            for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
                long mask = scopeReductionToPhysicalGrid
                        ? this.receiverReductionMasks[cascade] : this.reducedSourceMasks[cascade];
                if (mask == 0L) continue;
                int status = this.resources.discardReceiverHistory(cascade, mask);
                if (status != GiLiveLayout.STATUS_OK) throw new AdmissionFailure(status);
            }
        }
        // The persistent mask now belongs to the native atlas. Never apply an
        // old-grid draw mask after a remap, or revive a basis captured before removal.
        java.util.Arrays.fill(this.receiverReductionMasks, 0L);
        if (!scopeReductionToPhysicalGrid && shouldRetainPendingBasis(
                this.activeUpdateClass,
                this.capturedBasisAvailable,
                observedUpdateClass,
                this.workAdmissionOccurred
        )) {
            beginRetainedProvisionalOverlap(
                    field, dynamic, staticEpoch, staticHealthy, environmentDigest,
                    observedUpdateClass, sourceIdentityChanged, reductionPending,
                    submitIndex, affectedSubmitIndex
            );
            clearDeferredObservation();
            return;
        }
        this.activeUpdateClass = observedUpdateClass;
        this.preserveExact = this.activeUpdateClass != GiLiveUpdateClass.FULL_RESET
                || compatibleEnvironmentSuccessor;
        if (!this.receiverOriginsKnown || !this.preserveExact) {
            resetReceiverOrigins(field);
        }
        computeProvisionalMasks(field);
        boolean exactAffectedMasks = copyCombinedAffectedMasks(
                field, dynamic, staticEpoch, staticHealthy, environmentDigest
        );
        if (COVERAGE_TRACE_ENABLED) this.coverageTraceSourceMaskExact = exactAffectedMasks;
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            long conservative = this.requiredMasks[cascade];
            long retained = this.preserveExact && (this.resetCascadeHistoryMask & (1 << cascade)) == 0
                    ? this.exactMasks[cascade] : 0L;
            if (this.preserveExact && this.scrollCascade[cascade]) {
                retained = scrollRetainedExactMask(
                        retained, cascade,
                        this.scrollDeltaXBlocks[cascade],
                        this.scrollDeltaYBlocks[cascade],
                        this.scrollDeltaZBlocks[cascade]
                );
            }
            this.handoffRetainedMasks[cascade] = retained;
            long stickyKnown = stickyKnownPhysicalDirt(
                    this.activeUpdateClass,
                    conservative,
                    this.observedAffectedMasks[cascade], exactAffectedMasks
            );
            long affected = provisionalAffectedMask(
                    this.activeUpdateClass,
                    conservative,
                    this.observedAffectedMasks[cascade], exactAffectedMasks,
                    sourceIdentityChanged
            );
            if (reductionPending && this.preserveExact) {
                stickyKnown |= this.reducedSourceMasks[cascade];
                affected |= this.reducedSourceMasks[cascade];
            }
            affected |= unplannedGeometryMask(cascade);
            // Keep every transition relative to this newly captured G6 basis. G3 may advance
            // independently before G6 admits its first batch, so latest-only source dirt is not
            // sufficient for a later provisional handoff.
            // An unavailable G3 mask makes provisional visibility zero, but it is not itself
            // physical dirt. Keep only CPU-proven semantic/exact-source dirt sticky so the later
            // authoritative handoff can recover captured unaffected bricks.
            this.conservativeMasks[cascade] = stickyKnown;
            this.requiredMasks[cascade] = affected;
            // Native provisional scroll coverage remains zero until the remap encoder completes.
            this.exactMasks[cascade] = this.preserveExact && !this.scrollCascade[cascade]
                    ? retained & ~this.requiredMasks[cascade] : 0L;
        }
        this.activeResetKind = resetKindFor(
                this.activeUpdateClass, field, staticEpoch, staticHealthy
        );
        this.activeEpochAuthoritative = false;
        GiLiveEpoch provisional = epochFromObservation(
                field, positiveOrOne(staticEpoch), dynamic.epoch().sourceEpoch(),
                positiveDigest(environmentDigest)
        );
        beginEpoch(
                provisional, submitIndex, affectedSubmitIndex,
                retainedFullResetRoot ? EpochTransition.FULL_RESET_ROOT_CHILD
                        : EpochTransition.PROVISIONAL
        );
        resetProvisionalPlanState();
        this.capturedBasisAvailable = this.preserveExact;
        this.workAdmissionOccurred = false;
        rememberObservation(field, dynamic, staticEpoch, staticHealthy, environmentDigest);
        clearDeferredObservation();
        if (COVERAGE_TRACE_ENABLED) traceCoverageSnapshot(this.resources.stats(), "PROVISIONAL");
    }

    /**
     * Coalesces same-origin block/source dirt before this provisional chain admits GPU work. The
     * original per-cascade snapshot remains the only exact basis; after any accepted batch the
     * caller waits for its receipt and starts a new chain from the completed physical atlas.
     */
    private void beginRetainedProvisionalOverlap(
            final GiSemanticTransportFieldView field,
            final GiDynamicSourceSnapshot dynamic,
            final long staticEpoch,
            final boolean staticHealthy,
            final long environmentDigest,
            final GiLiveUpdateClass observedUpdateClass,
            final boolean sourceIdentityChanged,
            final boolean reductionPending,
            final long publicationSubmitIndex,
            final long affectedSubmitIndex
    ) {
        if (this.firstAffectedSubmitIndex < 0L) {
            throw new IllegalStateException("G6 retained provisional basis is unavailable");
        }
        computeCoalescedMasks(field, observedUpdateClass, this.coalescedMasks);
        boolean exactAffectedMasks = copyCombinedAffectedMasks(
                field, dynamic, staticEpoch, staticHealthy, environmentDigest
        );
        if (COVERAGE_TRACE_ENABLED) this.coverageTraceSourceMaskExact = exactAffectedMasks;
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            this.conservativeMasks[cascade] |= this.coalescedMasks[cascade];
            long stickyKnown = stickyKnownPhysicalDirt(
                    observedUpdateClass,
                    this.conservativeMasks[cascade],
                    this.observedAffectedMasks[cascade], exactAffectedMasks
            );
            long affected = retainedProvisionalAffectedMask(
                    observedUpdateClass,
                    this.conservativeMasks[cascade],
                    this.observedAffectedMasks[cascade],
                    exactAffectedMasks,
                    sourceIdentityChanged
            );
            if (reductionPending) {
                stickyKnown |= this.reducedSourceMasks[cascade];
                affected |= this.reducedSourceMasks[cascade];
            }
            affected |= unplannedGeometryMask(cascade);
            // Sticky union is relative to G6's captured atlas, not merely G3's latest
            // direct-field epoch. A G3 brick may already have advanced A->B before B->C, while
            // the unprepared G6 receiver still contains A and therefore needs both transitions.
            this.conservativeMasks[cascade] = stickyKnown;
            // Native may still hold the pre-plan basis when an accepted plan has
            // not dispatched yet. Do not let its older exact bits reappear.
            this.requiredMasks[cascade] = requiredToConverge(
                    this.handoffRetainedMasks[cascade], affected);
            this.exactMasks[cascade] = this.scrollCascade[cascade]
                    ? 0L : this.handoffRetainedMasks[cascade] & ~affected;
        }
        this.activeUpdateClass = GiLiveUpdateClass.merge(
                this.activeUpdateClass, observedUpdateClass
        );
        this.preserveExact = this.activeUpdateClass != GiLiveUpdateClass.FULL_RESET;
        if (this.activeUpdateClass == GiLiveUpdateClass.STATIC_SOURCE) {
            this.activeResetKind = GiLiveLayout.ResetKind.SOURCE;
        }
        GiLiveEpoch provisional = epochFromObservation(
                field, positiveOrOne(staticEpoch), dynamic.epoch().sourceEpoch(),
                positiveDigest(environmentDigest)
        );
        boolean startsLatency = !this.fullResetRootOpen && !this.latency.hasPending();
        if (this.latency.hasPending()) {
            // The tracker preserves unfinished scroll/full-reset barriers, while a newer
            // incremental epoch owns last-event attribution. This historical SLA index is kept
            // separate from the current publication submit, which must never move backwards.
            beginLatencyPending(observedUpdateClass, affectedSubmitIndex, publicationSubmitIndex);
            this.firstAffectedSubmitIndex = this.latency.pendingFirstAffectedSubmitIndex();
        }
        beginEpoch(
                provisional, publicationSubmitIndex, affectedSubmitIndex,
                startsLatency ? EpochTransition.RETAINED_PROVISIONAL_NEW_LATENCY
                        : EpochTransition.RETAINED_PROVISIONAL);
        resetProvisionalPlanState();
        rememberObservation(field, dynamic, staticEpoch, staticHealthy, environmentDigest);
        if (COVERAGE_TRACE_ENABLED) traceCoverageSnapshot(this.resources.stats(), "PROVISIONAL_CHILD");
    }

    private void installAuthoritativeEpoch(
            final GiSemanticTransportFieldView field,
            final GiDirectSourceCoordinator.LiveSource source,
            final GiDynamicSourceSnapshot dynamic,
            final long publicationSubmitIndex
    ) {
        if (!source.epoch().staticLightWorld().equals(dynamic.epoch().world())) {
            throw new IllegalArgumentException(
                    "G6 authoritative G3 source belongs to another L3 light world"
            );
        }
        GiLiveEpoch authoritative = epochFromSource(field, source, dynamic);
        GiLiveEpoch queuedEpoch = this.scheduler.activeEpoch();
        boolean rebasePendingScheduler = shouldRebasePendingScheduler(
                queuedEpoch, authoritative, this.activeUpdateClass,
                this.preserveExact, this.completion.pending(),
                this.scheduler.inFlightCount(), this.scheduler.ownedCount()
        );
        EpochTransition handoff = this.workAdmissionOccurred
                ? EpochTransition.AUTHORITATIVE_REBASE
                : EpochTransition.AUTHORITATIVE_HANDOFF;
        if (handoff == EpochTransition.AUTHORITATIVE_REBASE) {
            for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
                this.handoffRetainedMasks[cascade] = this.exactMasks[cascade];
                this.scrollCascade[cascade] = scrollRemapPendingAfterProvisionalRebase(
                        this.scrollCascade[cascade],
                        this.cascadePreparation.isPrepared(cascade)
                );
            }
        }
        beginEpoch(
                authoritative, publicationSubmitIndex, this.firstAffectedSubmitIndex,
                handoff
        );
        this.activeEpochAuthoritative = true;
        this.workAdmissionOccurred = false;
        if (rebasePendingScheduler) {
            this.scheduler.rebaseLiveInputEpoch(authoritative);
        } else {
            this.scheduler.rotateEpoch(authoritative);
        }
        this.nextCascadeToEnqueue = 0;
        this.cascadePreparation.reset();
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            this.authoritativeMask[cascade] = false;
            this.authoritativeSources[cascade] = null;
        }
        if (COVERAGE_TRACE_ENABLED) traceCoverageSnapshot(this.resources.stats(), "AUTHORITATIVE_HANDOFF");
    }

    private void beginEpoch(
            final GiLiveEpoch epoch,
            final long publicationSubmitIndex,
            final long latencyFirstAffectedSubmitIndex,
            final EpochTransition transition
    ) {
        GiLiveEpoch previousEpoch = this.activeEpoch;
        this.publication.beginEpoch(
                epoch, this.activeUpdateClass, publicationSubmitIndex
        );
        int resetHistoryMask = this.resetCascadeHistoryMask;
        this.resetCascadeHistoryMask = 0;
        int status = this.resources.invalidatePlanned(
                epoch, this.activeResetKind, this.logicalSourceTick,
                this.preserveExact,
                transition.retainCapturedBasis && this.preserveExact,
                this.scrollCascade, this.requiredMasks, resetHistoryMask
        );
        if (status != GiLiveLayout.STATUS_OK) {
            throw new AdmissionFailure(status);
        }
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            if ((resetHistoryMask & (1 << cascade)) != 0) {
                advanceReceiverOrigin(epoch, cascade);
            }
        }
        this.activeEpoch = epoch;
        this.completion.beginEpoch();
        if (transition != EpochTransition.AUTHORITATIVE_HANDOFF) {
            this.activeEpochAuthoritative = false;
        }
        if (transition.startsLatency) {
            beginLatencyPending(
                    this.activeUpdateClass, latencyFirstAffectedSubmitIndex,
                    publicationSubmitIndex
            );
            // An unfinished FULL_RESET is the root transaction. Child content/source epochs may
            // advance publication identity, but they must never retarget its SLA start.
            this.firstAffectedSubmitIndex = this.latency.pendingFirstAffectedSubmitIndex();
        }
        noteLatencyEpochTransition();
        logReflectionMotionEpochTransition(previousEpoch, epoch, transition,
                publicationSubmitIndex, latencyFirstAffectedSubmitIndex, status);
    }

    private void logReflectionMotionEpochTransition(
            final @Nullable GiLiveEpoch previous,
            final GiLiveEpoch next,
            final EpochTransition transition,
            final long publicationSubmitIndex,
            final long affectedSubmitIndex,
            final int invalidateStatus
    ) {
        if (!REFLECTION_MOTION_EPOCH_DIAGNOSTIC
                || !"MEASURE".equals(reflectionMotionDiagnosticPhase)
                || !tracksCurrentResetOrScrollLatency()) return;
        Metallum.LOGGER.info(
                "METALLUM_REFLECTION_GI_EPOCH phase={} phase_frame={} camera={},{},{} "
                        + "class={} pending={} transition={} reset={} authoritative={} preserve_exact={} "
                        + "submit={} affected={} first={} invalidation_status={} epoch_transitions={} "
                        + "old_version={} new_version={} changed={} old_origin={} new_origin={} "
                        + "old_sources={} new_sources={} "
                        + "g3_near={} g6_admit={} ready={} queue={}/{} completion_pending={}",
                reflectionMotionDiagnosticPhase, reflectionMotionDiagnosticPhaseFrame,
                reflectionMotionDiagnosticCameraX, reflectionMotionDiagnosticCameraY,
                reflectionMotionDiagnosticCameraZ,
                this.activeUpdateClass, this.latencyDiagnosticClass, transition, this.activeResetKind,
                this.activeEpochAuthoritative, this.preserveExact,
                publicationSubmitIndex, affectedSubmitIndex,
                this.latency.pendingFirstAffectedSubmitIndex(), invalidateStatus,
                this.latencyDiagnosticEpochTransitions,
                previous == null ? 0L : previous.version(), next.version(),
                epochIdentityDelta(previous, next), epochOrigins(previous), epochOrigins(next),
                epochSources(previous), epochSources(next),
                this.latencyFirstNearSourceSubmitIndex, this.latencyFirstNearAdmissionSubmitIndex,
                this.resources.stats().readyMask(), this.scheduler.pendingCount(),
                this.scheduler.inFlightCount(), this.completion.pending());
    }

    private static String epochIdentityDelta(
            final @Nullable GiLiveEpoch previous, final GiLiveEpoch next
    ) {
        if (previous == null) return "initial";
        return "world=" + (!previous.sameWorld(next))
                + ",resource=" + (previous.resourceEpoch() != next.resourceEpoch())
                + ",material=" + (previous.materialEpoch() != next.materialEpoch())
                + ",clipmap=" + (previous.clipmapGeneration() != next.clipmapGeneration())
                + ",palette=" + (previous.paletteGeneration() != next.paletteGeneration())
                + ",content=" + (previous.contentGeneration() != next.contentGeneration())
                + ",static=" + (previous.staticSourceEpoch() != next.staticSourceEpoch())
                + ",dynamic=" + (previous.dynamicSourceEpoch() != next.dynamicSourceEpoch())
                + ",environment=" + (previous.environmentEpoch() != next.environmentEpoch())
                + ",origin=" + (!previous.cascade0Origin().equals(next.cascade0Origin())
                        || !previous.cascade1Origin().equals(next.cascade1Origin())
                        || !previous.cascade2Origin().equals(next.cascade2Origin()));
    }

    private static String epochOrigins(final @Nullable GiLiveEpoch epoch) {
        return epoch == null ? "none" : origin(epoch.cascade0Origin()) + ";"
                + origin(epoch.cascade1Origin()) + ";" + origin(epoch.cascade2Origin());
    }

    private static String origin(final GiLiveEpoch.Origin origin) {
        return origin.x() + "," + origin.y() + "," + origin.z();
    }

    private static String epochSources(final @Nullable GiLiveEpoch epoch) {
        return epoch == null ? "none" : epoch.staticSourceEpoch() + "/"
                + epoch.dynamicSourceEpoch() + "/" + epoch.environmentEpoch() + "/"
                + epoch.contentGeneration();
    }

    private void resetProvisionalPlanState() {
        this.nextCascadeToEnqueue = 0;
        this.cascadePreparation.reset();
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            this.authoritativeMask[cascade] = false;
        }
    }

    private int retirePendingBatch(
            final GiLiveGpuResources.Stats stats,
            final long submitIndex
    ) {
        GiLiveCompletionTracker.State state = this.completion.classify(
                this.activeEpoch, stats.buildInFlight(), stats.fieldGeneration(),
                stats.transportDispatches(), stats.rejectedCount()
        );
        if (state == GiLiveCompletionTracker.State.IDLE
                || state == GiLiveCompletionTracker.State.IN_FLIGHT) {
            // The caller defers observation rotation while this accepted shared-atlas write is
            // in flight, then consumes its exact receipt before capturing a successor basis.
            return GiLiveLayout.STATUS_OK;
        }
        if (state == GiLiveCompletionTracker.State.STALE_COMPLETION) {
            // Epoch rotation owns the discard accounting. Never complete/retry old ownership and
            // never let a stale receipt alter the current epoch's completion-failure budget.
            this.completion.clearAccepted();
            return GiLiveLayout.STATUS_OK;
        }

        GiLiveEpoch epoch = this.activeEpoch;
        if (state == GiLiveCompletionTracker.State.COMPLETED_CURRENT && epoch != null) {
            GiLiveDirtyScheduler.CompletionResult result = GiLiveDirtyScheduler.CompletionResult.COMPLETED;
            if (!this.completion.remapOnly()) {
                for (int packet = 0; packet < this.completion.dispatchCount(); packet++) {
                    result = this.scheduler.completeBatch(
                            epoch, this.drainedBricks[packet], this.completion.batchCount(packet));
                    if (result != GiLiveDirtyScheduler.CompletionResult.COMPLETED) break;
                }
            }
            if (result != GiLiveDirtyScheduler.CompletionResult.COMPLETED) {
                failClosedPreparedBatch();
                this.completion.clearAccepted();
                return STATUS_ASYNC_COMPLETION_FAILED;
            }
            int cascade = this.completion.cascade();
            if (this.completion.remapOnly()) {
                this.exactMasks[cascade] = this.handoffRetainedMasks[cascade]
                        & ~this.requiredMasks[cascade];
                // The exact current receipt proves that this atlas is now on its destination
                // grid. A remap relocates the captured basis without adding transport energy;
                // a compatible source child must not recapture the visibility-masked zero.
                // Native refreshes the same strict basis from its old origin at the handoff.
                this.scrollCascade[cascade] = false;
                if (canReuseCompletedScrollRemapBasis(
                        this.completion.remapOnly(), this.preserveExact,
                        this.activeEpochAuthoritative, this.activeUpdateClass)) {
                    this.capturedBasisAvailable = true;
                    this.workAdmissionOccurred = false;
                }
            } else if (this.completion.preparedCascade()) {
                this.exactMasks[cascade] = this.authoritativeBaseExactMasks[cascade];
            }
            this.scrollCascade[cascade] =
                    GiLiveCascadePreparationState.pendingScrollAfterCurrentPreparation(
                            this.scrollCascade[cascade], this.completion.preparedCascade());
            this.exactMasks[cascade] |= this.completion.batchMask();
            traceCoverageSnapshot(stats, this.completion.remapOnly()
                    ? "REMAP_COMPLETED" : "TRANSPORT_COMPLETED");
            acknowledgeFullyExactCascade(cascade);
            this.completion.clearAccepted();
            this.completion.recordSuccess();
            this.recoveryPolicy.observeSuccessfulBatch();
            return GiLiveLayout.STATUS_OK;
        }
        if (state == GiLiveCompletionTracker.State.FAILED_CURRENT && epoch != null) {
            boolean retryWouldRepeatScrollRemap = retryWouldRepeatNonIdempotentScroll(
                    this.completion.preparedCascade(),
                    this.scrollCascade[this.completion.cascade()]
            );
            // Continuations never prepare, clear or remap. On one attributed failure,
            // retry the whole idempotent group using its original queue ownership.
            GiLiveDirtyScheduler.CompletionResult result = GiLiveDirtyScheduler.CompletionResult.COMPLETED;
            if (!this.completion.remapOnly()) {
                for (int packet = 0; packet < this.completion.dispatchCount(); packet++) {
                    result = this.scheduler.retryBatch(
                            epoch, this.drainedBricks[packet], this.completion.batchCount(packet));
                    if (result != GiLiveDirtyScheduler.CompletionResult.COMPLETED) break;
                }
            }
            failClosedPreparedBatch();
            this.completion.clearAccepted();
            if (result != GiLiveDirtyScheduler.CompletionResult.COMPLETED) {
                logAsyncFailure(stats, "terminal: retry ownership is not safe");
                return STATUS_ASYNC_COMPLETION_FAILED;
            }
            // The failed command buffer may have applied part of a non-idempotent remap.
            // Never retry that remap. Only an exact current completed, typed transient failure
            // can discard its coverage and start a new zero-covered epoch after bounded backoff.
            if (retryWouldRepeatScrollRemap) {
                if (GiLiveAdmissionRecovery.canRebuildCompletedScroll(
                        stats.lastFailureDomainKind(), stats.lastFailureRecoveryKind(),
                        true, stats.buildInFlight())) {
                    return scheduleFreshEpochRebuild(stats, submitIndex,
                            STATUS_ASYNC_COMPLETION_FAILED);
                }
                logAsyncFailure(stats, "terminal: ambiguous/non-transient scroll failure");
                return STATUS_ASYNC_COMPLETION_FAILED;
            }
            if (stats.lastFailureRecoveryKind() == GiLiveLayout.ERROR_RECOVERY_NONE) {
                logAsyncFailure(stats, "terminal: native error is not allowlisted");
                return STATUS_ASYNC_COMPLETION_FAILED;
            }
            this.recoveryPolicy.observeFailedBatch();
            if (this.completion.recordFailure()) {
                int backoff = this.recoveryPolicy.schedule(submitIndex);
                if (backoff < 0) {
                    logAsyncFailure(stats, "terminal: bounded recovery budget exhausted");
                    return STATUS_ASYNC_COMPLETION_FAILED;
                }
                logAsyncFailure(stats, "retrying after " + backoff + " submits; recovery "
                        + this.recoveryPolicy.recoveryCount() + "/"
                        + GiLiveRecoveryPolicy.MAX_RECOVERIES_PER_EPISODE
                        + " in this unhealthy episode");
                return STATUS_RECOVERY_COOLDOWN;
            }
            logAsyncFailure(stats, "retrying the exact failed batch");
            return GiLiveLayout.STATUS_OK;
        }

        // Unchanged, regressed, double-advanced or cross-counter receipts cannot prove whether
        // native published this batch. Stop production GI rather than retrying ambiguous work.
        failClosedPreparedBatch();
        this.completion.clearAccepted();
        return STATUS_ASYNC_COMPLETION_FAILED;
    }

    private static void logAsyncFailure(
            final GiLiveGpuResources.Stats stats,
            final String disposition
    ) {
        String domain = switch (stats.lastFailureDomainKind()) {
            case GiLiveLayout.ERROR_DOMAIN_METAL_COMMAND_BUFFER -> "MTLCommandBufferErrorDomain";
            case GiLiveLayout.ERROR_DOMAIN_OTHER -> "other native NSError domain";
            default -> "missing NSError domain";
        };
        Metallum.LOGGER.warn(
                "[GI_G6] async completion failed: domain={} code={} status={} recovery_kind={} disposition={}",
                domain, stats.lastFailureCode(), stats.lastFailureStatus(),
                stats.lastFailureRecoveryKind(), disposition
        );
    }

    private void failClosedPreparedBatch() {
        if (!this.completion.pending() || !this.completion.preparedCascade()) return;
        int cascade = this.completion.cascade();
        this.cascadePreparation.markUnprepared(cascade);
        this.exactMasks[cascade] = 0L;
        this.resources.markCascadeUnprepared(cascade);
    }

    private void reconcileExactReadyMasks(final GiLiveGpuResources.Stats stats) {
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            if ((stats.readyMask() & (1 << cascade)) != 0) {
                this.exactMasks[cascade] = GiLiveLayout.ALL_BRICKS_MASK;
            }
        }
    }

    private int prepareCascadePlan(
            final int cascade,
            final MemorySegment commandBuffer,
            final MemorySegment fence,
            final long dynamicEpoch,
            final long dynamicHash,
            final long sourceTick,
            final long submitIndex
    ) {
        GiDirectSourceCoordinator.LiveSource source = this.direct.liveTransportSourceForSubmit(
                cascade, dynamicEpoch, dynamicHash, commandBuffer, fence, sourceTick
        );
        if (source == null) return STATUS_INPUT_NOT_READY;
        if (cascade == 0) markFirstNearSource(submitIndex);
        long affected = authoritativePlanAffectedMask(
                this.conservativeMasks[cascade], source.affectedBrickMask()
        );
        affected |= unplannedGeometryMask(cascade);
        GiLiveEpoch.Origin target = Objects.requireNonNull(this.activeEpoch).origin(cascade);
        int physicalOffset = cascade * 3;
        boolean retainPrepared = this.cascadePreparation.canRefineResidentPlan(
                cascade, this.preserveExact,
                this.receiverOriginsKnown
                        && this.receiverOrigins[physicalOffset] == target.x()
                        && this.receiverOrigins[physicalOffset + 1] == target.y()
                        && this.receiverOrigins[physicalOffset + 2] == target.z());
        boolean pendingScroll = this.scrollCascade[cascade] && !retainPrepared;
        long baseExact = this.preserveExact
                ? (retainPrepared ? this.exactMasks[cascade]
                    : this.handoffRetainedMasks[cascade]) & ~affected : 0L;
        this.authoritativeBaseExactMasks[cascade] = baseExact;
        this.requiredMasks[cascade] = requiredToConverge(baseExact, affected);
        this.exactMasks[cascade] = pendingScroll ? 0L : baseExact;
        this.authoritativeMask[cascade] = true;
        int status = this.resources.planCascade(
                Objects.requireNonNull(this.activeEpoch, "activeEpoch"),
                cascade,
                this.preserveExact, pendingScroll, retainPrepared, this.requiredMasks[cascade]
        );
        if (status != GiLiveLayout.STATUS_OK) {
            reportRejectedAdmission(status, this.activeEpoch, cascade, !retainPrepared,
                    pendingScroll, false);
            return status;
        }
        this.scrollCascade[cascade] = pendingScroll;
        this.cascadePreparation.markAcceptedPlan(cascade, retainPrepared);
        this.geometryPlanSerials[cascade] = this.geometryDebtSerials[cascade];
        this.authoritativeSources[cascade] = source;
        // The accepted native plan and fixed scheduler queue now own every non-exact brick.
        // Advance the retained basis at the same boundary before dropping sticky pre-plan dirt;
        // a same-tick child can therefore never resurrect an affected queued brick as exact.
        this.handoffRetainedMasks[cascade] = baseExact;
        this.conservativeMasks[cascade] = conservativeMaskAfterAcceptedPlan(
                this.preserveExact, this.conservativeMasks[cascade],
                source.affectedBrickMask()
        );
        // The native plan now durably owns every unfinished affected brick through its exact /
        // required masks. Clearing G3's transfer accumulator prevents the same historical dirt
        // from erasing completed progress on the next same-root streaming child. A mismatch
        // leaves G3 ownership intact and is therefore conservative rather than stale.
        this.direct.transferLiveAffectedBrickMask(
                cascade, source, commandBuffer, fence, sourceTick
        );
        if (COVERAGE_TRACE_ENABLED) traceCoverageSnapshot(this.resources.stats(), "CASCADE_PLAN");
        return GiLiveLayout.STATUS_OK;
    }

    /**
     * Advances G3's cumulative-mask baseline only after an authoritative asynchronous G6 build
     * has made this whole cascade exact. G3 revalidates its current native/source identity; a
     * source advance between admission and completion therefore leaves the accumulator intact.
     */
    private void acknowledgeFullyExactCascade(final int cascade) {
        if (!this.activeEpochAuthoritative
                || this.exactMasks[cascade] != GiLiveLayout.ALL_BRICKS_MASK) {
            return;
        }
        if ((this.pendingGeometryDebtCascadeMask & (1L << cascade)) != 0L
                && !geometryDebtReceiptMayClear(
                        this.geometryPlanSerials[cascade], this.geometryDebtSerials[cascade])) {
            return;
        }
        GiLiveEpoch epoch = this.activeEpoch;
        GiDirectSourceCoordinator.LiveSource source = this.authoritativeSources[cascade];
        if (epoch == null || source == null
                || !matchesAuthoritativeSourceIdentity(epoch, source)) {
            return;
        }
        if (this.direct.acknowledgeLiveAffectedBrickMask(cascade, source)) {
            this.authoritativeSources[cascade] = null;
            this.pendingGeometryDebtCascadeMask &= ~(1L << cascade);
        }
    }

    static boolean matchesAuthoritativeSourceIdentity(
            final GiLiveEpoch active,
            final GiDirectSourceCoordinator.LiveSource source
    ) {
        Objects.requireNonNull(active, "active");
        Objects.requireNonNull(source, "source");
        GiDirectSourceEpoch direct = source.epoch();
        if (!active.dimensionId().equals(direct.staticLightWorld().dimensionId())
                || active.worldGeneration() != direct.g2WorldGeneration()
                || active.resourceEpoch() != direct.g2ResourceEpoch()
                || active.materialEpoch() != direct.g2MaterialEpoch()
                || active.clipmapGeneration() != direct.g2ClipmapGeneration()
                || active.paletteGeneration() != direct.g2PaletteGeneration()
                || active.contentGeneration() != direct.g2ContentGeneration()
                || active.staticSourceEpoch() != direct.staticLightRegistryEpoch()
                || active.dynamicSourceEpoch() != source.dynamicSourceEpoch()
                || active.environmentEpoch() != direct.environmentEpoch()) {
            return false;
        }
        for (int index = 0; index < 9; index++) {
            GiLiveEpoch.Origin origin = active.origin(index / 3);
            int expected = switch (index % 3) {
                case 0 -> origin.x();
                case 1 -> origin.y();
                default -> origin.z();
            };
            if (source.originComponent(index) != expected) return false;
        }
        return true;
    }

    private void enqueueCascade(final int cascade) {
        GiLiveEpoch epoch = Objects.requireNonNull(this.activeEpoch);
        long mask = this.requiredMasks[cascade];
        int base = cascade * GiLiveLayout.BRICKS_PER_CASCADE;
        for (int local = 0; local < GiLiveLayout.BRICKS_PER_CASCADE; local++) {
            if ((mask & (1L << local)) != 0L) {
                this.scheduler.enqueue(epoch, base + local,
                        this.activeUpdateClass, this.logicalSourceTick);
            }
        }
    }

    private boolean hasAnyAuthoritativePlan() {
        for (boolean planned : this.authoritativeMask) {
            if (planned) return true;
        }
        return false;
    }

    private GiDirectSourceCoordinator.@Nullable LiveSource firstAvailableSource(
            final MemorySegment commandBuffer,
            final MemorySegment fence,
            final long dynamicEpoch,
            final long dynamicHash,
            final long sourceTick,
            final long submitIndex
    ) {
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            GiDirectSourceCoordinator.LiveSource source =
                    this.direct.liveTransportSourceForSubmit(
                            cascade, dynamicEpoch, dynamicHash,
                            commandBuffer, fence, sourceTick
                    );
            if (source != null) {
                if (cascade == 0) markFirstNearSource(submitIndex);
                return source;
            }
        }
        return null;
    }

    private void beginLatencyPending(
            final GiLiveUpdateClass classification,
            final long firstAffectedSubmitIndex,
            final long observationSubmitIndex
    ) {
        this.latency.beginPending(classification, firstAffectedSubmitIndex);
        if (!LATENCY_DIAGNOSTICS_ENABLED) return;
        GiLiveUpdateClass pending = this.latency.pendingClassification();
        long pendingFirst = this.latency.pendingFirstAffectedSubmitIndex();
        if ((pending != GiLiveUpdateClass.SCROLL
                && pending != GiLiveUpdateClass.FULL_RESET)
                || (pending == this.latencyDiagnosticClass
                && pendingFirst == this.latencyDiagnosticFirstAffectedSubmitIndex)) {
            return;
        }
        this.latencyDiagnosticClass = pending;
        this.latencyDiagnosticFirstAffectedSubmitIndex = pendingFirst;
        this.latencyDiagnosticBeginSubmitIndex = observationSubmitIndex;
        this.latencyFirstNearScrollRemapSubmitIndex = -1L;
        this.latencyFirstNearSourceSubmitIndex = -1L;
        this.latencyFirstNearAdmissionSubmitIndex = -1L;
        this.latencyDiagnosticEpochTransitions = 0L;
        com.metallum.client.gi.source.GiDirectDirtyQueue.Telemetry queue =
                this.direct.queueTelemetry();
        com.metallum.client.gi.source.GiDirectSourceGpuResources.Stats nativeStats =
                this.direct.nativeStats();
        this.latencyStartG3DirectDispatches = nativeStats == null
                ? -1L : nativeStats.directInjectDispatches();
        this.latencyStartG3Completed = queue.completed();
        this.latencyStartG3Pending = queue.pending();
        this.latencyStartG3InFlight = queue.inFlight();
    }

    private void noteLatencyEpochTransition() {
        if (tracksCurrentResetOrScrollLatency()) {
            this.latencyDiagnosticEpochTransitions = Math.incrementExact(
                    this.latencyDiagnosticEpochTransitions
            );
        }
    }

    private void markFirstNearScrollRemap(final long submitIndex) {
        if (tracksCurrentResetOrScrollLatency()
                && this.latencyFirstNearScrollRemapSubmitIndex < 0L) {
            this.latencyFirstNearScrollRemapSubmitIndex = submitIndex;
        }
    }

    private void markFirstNearSource(final long submitIndex) {
        if (tracksCurrentResetOrScrollLatency()
                && this.latencyFirstNearSourceSubmitIndex < 0L) {
            this.latencyFirstNearSourceSubmitIndex = submitIndex;
        }
    }

    private void markFirstNearAdmission(final long submitIndex) {
        if (tracksCurrentResetOrScrollLatency()
                && this.latencyFirstNearAdmissionSubmitIndex < 0L) {
            this.latencyFirstNearAdmissionSubmitIndex = submitIndex;
        }
    }

    private boolean tracksCurrentResetOrScrollLatency() {
        GiLiveUpdateClass pending = this.latency.pendingClassification();
        return pending != null
                && pending == this.latencyDiagnosticClass
                && this.latency.pendingFirstAffectedSubmitIndex()
                == this.latencyDiagnosticFirstAffectedSubmitIndex;
    }

    private void logResetOrScrollLatencySample(
            final GiLiveUpdateClass classification,
            final long readySubmitIndex,
            final GiLiveGpuResources.Stats live
    ) {
        if (!LATENCY_DIAGNOSTICS_ENABLED
                || (classification != GiLiveUpdateClass.SCROLL
                && classification != GiLiveUpdateClass.FULL_RESET)) {
            return;
        }
        com.metallum.client.gi.source.GiDirectDirtyQueue.Telemetry queue =
                this.direct.queueTelemetry();
        com.metallum.client.gi.source.GiDirectSourceGpuResources.Stats nativeStats =
                this.direct.nativeStats();
        long g3Dispatches = nativeStats == null ? -1L : nativeStats.directInjectDispatches();
        long first = this.latency.pendingFirstAffectedSubmitIndex();
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=GI_G6_LATENCY_SAMPLE class={} "
                        + "first={} diagnostic_begin={} remap={} "
                        + "g3_near={} g6_near_admit={} ready={} total={} source_wait={} "
                        + "receiver_wait={} completion_wait={} epoch_transitions={} "
                        + "g3_dispatch_start={} g3_dispatch_ready={} g3_dispatch_delta={} "
                        + "g3_completed_start={} g3_completed_ready={} "
                        + "g3_pending_start={} g3_pending_ready={} "
                        + "g3_in_flight_start={} g3_in_flight_ready={} "
                        + "g6_pending={} g6_in_flight={} exact_near={} ready_mask={} "
                        + "field={} source_tick={} active_class={} reset_kind={} "
                        + "full_reset_root={} authoritative={}",
                classification, first, this.latencyDiagnosticBeginSubmitIndex,
                this.latencyFirstNearScrollRemapSubmitIndex,
                this.latencyFirstNearSourceSubmitIndex,
                this.latencyFirstNearAdmissionSubmitIndex,
                readySubmitIndex, readySubmitIndex - first,
                submitDelta(first, this.latencyFirstNearSourceSubmitIndex),
                submitDelta(this.latencyFirstNearSourceSubmitIndex, readySubmitIndex),
                submitDelta(this.latencyFirstNearAdmissionSubmitIndex, readySubmitIndex),
                this.latencyDiagnosticEpochTransitions,
                this.latencyStartG3DirectDispatches, g3Dispatches,
                counterDelta(this.latencyStartG3DirectDispatches, g3Dispatches),
                this.latencyStartG3Completed, queue.completed(),
                this.latencyStartG3Pending, queue.pending(),
                this.latencyStartG3InFlight, queue.inFlight(),
                this.scheduler.pendingCount(), this.scheduler.inFlightCount(),
                Long.toHexString(this.exactMasks[0]), live.readyMask(),
                live.fieldGeneration(), live.sourceTick(), this.activeUpdateClass,
                this.activeResetKind, this.fullResetRootOpen,
                this.activeEpochAuthoritative
        );
    }

    private void clearLatencyDiagnostic() {
        this.latencyDiagnosticClass = null;
        this.latencyDiagnosticFirstAffectedSubmitIndex = -1L;
        this.latencyDiagnosticBeginSubmitIndex = -1L;
        this.latencyFirstNearScrollRemapSubmitIndex = -1L;
        this.latencyFirstNearSourceSubmitIndex = -1L;
        this.latencyFirstNearAdmissionSubmitIndex = -1L;
        this.latencyDiagnosticEpochTransitions = 0L;
        this.latencyStartG3DirectDispatches = -1L;
        this.latencyStartG3Completed = -1L;
        this.latencyStartG3Pending = -1;
        this.latencyStartG3InFlight = -1;
    }

    private static long submitDelta(final long first, final long second) {
        return first < 0L || second < first ? -1L : second - first;
    }

    private static long counterDelta(final long first, final long second) {
        return first < 0L || second < first ? -1L : second - first;
    }

    private void observeCompletion(final GiLiveGpuResources.Stats stats, final long submitIndex) {
        if (this.activeEpoch == null
                || stats.fieldGeneration() != this.activeEpoch.version()) return;
        GiLiveUpdateClass pending = this.latency.pendingClassification();
        if (pending != null && latencyRecoveryIsReceiverVisible(
                pending, this.exactMasks[0], (stats.readyMask() & 1) != 0
        )) {
            long recoverySubmits = submitIndex
                    - this.latency.pendingFirstAffectedSubmitIndex();
            if (recoverySubmits > pending.p99SubmitLimit()) {
                Metallum.LOGGER.warn(
                        "[GI_G6] receiver-visible {} SLA breach: submits={} first={} ready={} "
                                + "field={} source_tick={} exact_near={} ready_mask={} "
                                + "receiver_visible_mask={} "
                                + "active_class={} reset_kind={} full_reset_root={} authoritative={} "
                                + "queue_pending={} queue_in_flight={} next_cascade={}",
                        pending, recoverySubmits,
                        this.latency.pendingFirstAffectedSubmitIndex(),
                        submitIndex, stats.fieldGeneration(), stats.sourceTick(),
                        Long.toHexString(this.exactMasks[0]), stats.readyMask(),
                        stats.receiverVisibleMask(),
                        this.activeUpdateClass, this.activeResetKind, this.fullResetRootOpen,
                        this.activeEpochAuthoritative, this.scheduler.pendingCount(),
                        this.scheduler.inFlightCount(), this.nextCascadeToEnqueue
                );
            }
            logResetOrScrollLatencySample(pending, submitIndex, stats);
            finishCoverageTrace(pending, submitIndex, stats, "RECOVERED");
            this.latency.recordPendingReady(submitIndex);
            clearLatencyDiagnostic();
        }
        if (stats.allCascadesReady()) {
            this.publication.publishReady(this.activeEpoch, submitIndex);
            if (this.fullResetRootOpen && this.activeEpochAuthoritative
                    && this.lastFullResetStableSubmit != submitIndex) {
                this.fullResetStablePublicationSubmits++;
                this.lastFullResetStableSubmit = submitIndex;
            }
            if (shouldCloseOpenFullResetRoot(
                    this.fullResetRootOpen, this.activeEpochAuthoritative, true,
                    this.fullResetStablePublicationSubmits
            )) {
                this.fullResetRootOpen = false;
                this.fullResetStablePublicationSubmits = 0;
                this.lastFullResetStableSubmit = -1L;
            }
        } else if (this.fullResetRootOpen) {
            this.fullResetStablePublicationSubmits = 0;
            this.lastFullResetStableSubmit = -1L;
        }
    }

    /**
     * Matches the predeclared SLA to the exact coverage consumed by the vertex receiver.
     * Incremental changes recover only when every affected near brick is exact again, represented
     * by native's full-cascade ready bit. Scroll/reset starts from incompatible zero coverage and
     * recovers once the first current exact near brick is admitted; all-cascade convergence stays
     * the independent publication/root-closure barrier below.
     */
    static boolean latencyRecoveryIsReceiverVisible(
            final GiLiveUpdateClass classification,
            final long exactNearMask,
            final boolean nearCascadeFullyReady
    ) {
        Objects.requireNonNull(classification, "classification");
        if (classification == GiLiveUpdateClass.SCROLL
                || classification == GiLiveUpdateClass.FULL_RESET) {
            return exactNearMask != 0L;
        }
        return nearCascadeFullyReady;
    }

    private void publishFinalTelemetry(final GiLiveGpuResources.Stats stats) {
        traceCoverageSnapshot(stats, "PUBLICATION");
        long accounted = Math.addExact(G2_G3_ACCOUNTED_BYTES,
                Math.addExact(stats.allocatedBytes(), GiLiveLayout.JAVA_PACKET_BYTES));
        GiLiveRuntime.publishFinalTelemetry(
                this.deviceGeneration,
                stats.readyMask(), stats.buildInFlight(), stats.staleRejects(),
                stats.rejectedCount(), accounted, stats.fieldGeneration(), stats.sourceTick(),
                this.latency.sampleCount(GiLiveUpdateClass.BLOCK),
                this.latency.p95Submits(GiLiveUpdateClass.BLOCK),
                this.latency.p99Submits(GiLiveUpdateClass.BLOCK),
                this.latency.meetsSla(GiLiveUpdateClass.BLOCK),
                this.latency.sampleCount(GiLiveUpdateClass.STATIC_SOURCE),
                this.latency.p95Submits(GiLiveUpdateClass.STATIC_SOURCE),
                this.latency.p99Submits(GiLiveUpdateClass.STATIC_SOURCE),
                this.latency.meetsSla(GiLiveUpdateClass.STATIC_SOURCE),
                this.latency.sampleCount(GiLiveUpdateClass.SCROLL),
                this.latency.p95Submits(GiLiveUpdateClass.SCROLL),
                this.latency.p99Submits(GiLiveUpdateClass.SCROLL),
                this.latency.meetsSla(GiLiveUpdateClass.SCROLL),
                this.latency.sampleCount(GiLiveUpdateClass.FULL_RESET),
                this.latency.p95Submits(GiLiveUpdateClass.FULL_RESET),
                this.latency.p99Submits(GiLiveUpdateClass.FULL_RESET),
                this.latency.meetsSla(GiLiveUpdateClass.FULL_RESET),
                this.scheduler.queuedTotal(), this.scheduler.completedTotal(),
                this.scheduler.discardedTotal(), this.scheduler.pendingCount(),
                this.scheduler.inFlightCount(), this.scheduler.algebraIsExact()
        );
    }

    /** Diagnostic-only CPU state trace. It never claims per-brick GPU history or pixel readiness. */
    private void traceCoverageSnapshot(final GiLiveGpuResources.Stats live, final String stage) {
        if (!COVERAGE_TRACE_ENABLED) return;
        GiLiveUpdateClass pending = this.latency.pendingClassification();
        if (pending != GiLiveUpdateClass.SCROLL && pending != GiLiveUpdateClass.FULL_RESET) return;
        long first = this.latency.pendingFirstAffectedSubmitIndex();
        if (first != this.coverageTraceFirstAffected) {
            this.coverageTraceFirstAffected = first;
            this.coverageTraceRows = 0;
            this.coverageTraceDropped = 0L;
        }
        // Reserve the final row for an explicit end/dropped count even under prolonged churn.
        if (!coverageTraceSnapshotFits(this.coverageTraceRows)) {
            this.coverageTraceDropped++;
            return;
        }
        this.coverageTraceRows++;
        var directQueue = this.direct.queueTelemetry();
        var directNative = this.direct.nativeStats();
        long footprint = COVERAGE_TRACE_RECEIVER == null || !this.receiverOriginsKnown ? 0L
                : COVERAGE_TRACE_RECEIVER.footprint(this.receiverOrigins[0],
                        this.receiverOrigins[1], this.receiverOrigins[2]);
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=GI_G6_COVERAGE_TRACE evidence=CPU_EXACT_MASK "
                        + "stage={} class={} first={} submit={} row={} dropped={} "
                        + "field={} source_tick={} observed_world={} observed_content={} "
                        + "observed_clipmap={} observed_static={} observed_dynamic={} "
                        + "observed_environment={} c0_origin={},{},{} exact_near={} "
                        + "ready_mask={} receiver_visible_mask={} receiver_configured={} "
                        + "receiver_point={},{},{} receiver_face={} "
                        + "receiver_footprint={} receiver_exact={} captured_basis={} "
                        + "work_admitted={} authoritative={} active_class={} source_mask_unknown={} "
                        + "provisional_source_mask_exact={} required_near={} conservative_near={} "
                        + "basis_near={} c0_prepared={} c0_scroll={} "
                        + "g3_pending={} g3_in_flight={} g3_completed={} g3_dispatches={} "
                        + "g6_pending={} g6_in_flight={} next_cascade={}",
                stage, pending, first, this.coverageTraceSubmitIndex,
                this.coverageTraceRows, this.coverageTraceDropped,
                live.fieldGeneration(), live.sourceTick(), this.observedWorld, this.observedContent,
                this.observedClipmap, this.observedStatic, this.observedDynamic,
                this.observedEnvironmentDigest, this.receiverOrigins[0], this.receiverOrigins[1],
                this.receiverOrigins[2], Long.toHexString(this.exactMasks[0]),
                live.readyMask(), live.receiverVisibleMask(), COVERAGE_TRACE_RECEIVER != null,
                COVERAGE_TRACE_RECEIVER == null ? null : COVERAGE_TRACE_RECEIVER.x(),
                COVERAGE_TRACE_RECEIVER == null ? null : COVERAGE_TRACE_RECEIVER.y(),
                COVERAGE_TRACE_RECEIVER == null ? null : COVERAGE_TRACE_RECEIVER.z(),
                COVERAGE_TRACE_RECEIVER == null ? 0 : COVERAGE_TRACE_RECEIVER.faceCode(),
                Long.toHexString(footprint), exactReceiverFootprintCovered(this.exactMasks[0], footprint),
                this.capturedBasisAvailable, this.workAdmissionOccurred, this.activeEpochAuthoritative,
                this.activeUpdateClass, this.deferredSourceMaskUnknown,
                this.coverageTraceSourceMaskExact, Long.toHexString(this.requiredMasks[0]),
                Long.toHexString(this.conservativeMasks[0]), Long.toHexString(this.handoffRetainedMasks[0]),
                this.cascadePreparation.isPrepared(0), this.scrollCascade[0],
                directQueue.pending(), directQueue.inFlight(), directQueue.completed(),
                directNative == null ? -1L : directNative.directInjectDispatches(),
                this.scheduler.pendingCount(), this.scheduler.inFlightCount(), this.nextCascadeToEnqueue
        );
    }

    private void finishCoverageTrace(final GiLiveUpdateClass pending, final long submit,
                                     final GiLiveGpuResources.Stats live, final String reason) {
        if (!COVERAGE_TRACE_ENABLED || (pending != GiLiveUpdateClass.SCROLL
                && pending != GiLiveUpdateClass.FULL_RESET)) return;
        traceCoverageSnapshot(live, reason);
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=GI_G6_COVERAGE_TRACE_END evidence=CPU_EXACT_MASK "
                        + "reason={} class={} first={} submit={} rows={} dropped={} ready_mask={} "
                        + "receiver_visible_mask={}",
                reason, pending, this.coverageTraceFirstAffected, submit,
                this.coverageTraceRows + 1, this.coverageTraceDropped,
                live.readyMask(), live.receiverVisibleMask());
    }

    static boolean coverageTraceSnapshotFits(final int rows) {
        return rows >= 0 && rows < COVERAGE_TRACE_MAX_ROWS - 1;
    }

    static boolean coverageTraceEnabled(final boolean benchmark, final @Nullable String trace) {
        return benchmark && "1".equals(trace);
    }

    static boolean exactReceiverFootprintCovered(final long exactMask, final long footprint) {
        return footprint != 0L && (exactMask & footprint) == footprint;
    }

    private void computeProvisionalMasks(final GiSemanticTransportFieldView field) {
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            this.scrollCascade[cascade] = false;
            this.scrollDeltaXBlocks[cascade] = 0;
            this.scrollDeltaYBlocks[cascade] = 0;
            this.scrollDeltaZBlocks[cascade] = 0;
            this.requiredMasks[cascade] = 0L;
        }
        if (!this.observed || this.activeUpdateClass == GiLiveUpdateClass.FULL_RESET) {
            for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
                this.requiredMasks[cascade] = GiLiveLayout.ALL_BRICKS_MASK;
            }
            // A compatible environment successor rebuilds every direct/transport brick but
            // preserves the existing receiver history. Outer cascades may still occupy an
            // earlier physical grid even when the latest two observations share their origins.
            // Keep their physical remap plan: preserved non-scrolling preparation requires
            // identical retained origins in native, including an empty strict exact mask.
            if (this.observed && this.preserveExact) computePhysicalScrollPlan(field);
            return;
        }
        // Event attribution stays tied to the newly observed semantic/source mutation. A
        // receiver cascade that still occupies an older physical grid nevertheless keeps its
        // remap plan across those successor epochs. Reclassifying every source receipt as a new
        // SCROLL churned the near barrier and delayed visible recovery until the next movement.
        computePhysicalScrollPlan(field);
        if (this.activeUpdateClass == GiLiveUpdateClass.STATIC_SOURCE) {
            // Source dirt is supplied by G3's exact per-cascade affected masks. A simultaneous
            // semantic content receipt remains independently CPU-provable and must stay sticky
            // even while that source mask is unavailable.
            if (this.observedContent != field.contentGeneration()) {
                mergeChangedBlockMasks(field, this.requiredMasks);
            }
            return;
        }
        if (this.activeUpdateClass == GiLiveUpdateClass.SCROLL) {
            return;
        }
        mergeChangedBlockMasks(field, this.requiredMasks);
    }

    private void computePhysicalScrollPlan(final GiSemanticTransportFieldView field) {
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            if (!physicalScrollBasisCompatible(field, cascade)) {
                this.resetCascadeHistoryMask |= 1 << cascade;
                this.requiredMasks[cascade] = GiLiveLayout.ALL_BRICKS_MASK;
                continue;
            }
            int offset = cascade * 3;
            int dx = field.originComponent(offset) - this.receiverOrigins[offset];
            int dy = field.originComponent(offset + 1) - this.receiverOrigins[offset + 1];
            int dz = field.originComponent(offset + 2) - this.receiverOrigins[offset + 2];
            this.scrollDeltaXBlocks[cascade] = dx;
            this.scrollDeltaYBlocks[cascade] = dy;
            this.scrollDeltaZBlocks[cascade] = dz;
            this.scrollCascade[cascade] = dx != 0 || dy != 0 || dz != 0;
            if (this.scrollCascade[cascade]) {
                this.requiredMasks[cascade] |= expandTransportHalo(
                        scrollExposedMask(cascade, dx, dy, dz)
                );
            }
        }
    }

    private void computeCoalescedMasks(
            final GiSemanticTransportFieldView field,
            final GiLiveUpdateClass observedUpdateClass,
            final long[] destination
    ) {
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            destination[cascade] = 0L;
        }
        if (observedUpdateClass == GiLiveUpdateClass.STATIC_SOURCE) {
            if (this.observedContent != field.contentGeneration()) {
                computeChangedBlockMasks(field, destination);
            }
            return;
        }
        if (observedUpdateClass != GiLiveUpdateClass.BLOCK) {
            throw new IllegalArgumentException(
                    "G6 retained provisional overlap must be block/source-only"
            );
        }
        computeChangedBlockMasks(field, destination);
    }

    private void computeChangedBlockMasks(
            final GiSemanticTransportFieldView field,
            final long[] destination
    ) {
        for (int brick = 0; brick < GiDirectSourceLayout.TOTAL_BRICKS; brick++) {
            if (field.brickContentStamp(brick) != this.observedBrickStamps[brick]) {
                int cascade = GiDirectSourceLayout.cascadeForBrickId(brick);
                destination[cascade] |= 1L
                        << (brick - cascade * GiLiveLayout.BRICKS_PER_CASCADE);
            }
        }
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            destination[cascade] = expandTransportHalo(destination[cascade]);
        }
    }

    /**
     * Captures G2 occlusion changes before G3's source identity can catch up. G3 may still be
     * retiring a previous accepted batch and return BUSY before it inspects this field. Each
     * changed geometry brick creates replay debt for its entire cascade because a changed
     * occluder can affect rays originating outside the changed brick's local halo. Keep this
     * debt separate from the receiver history, which the current geometry can sample until
     * the compatible atlas bricks are replaced.
     */
    private void observeGeometryChanges(final GiSemanticTransportFieldView field) {
        long changedCascades = 0L;
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            long stamp = field.geometryMutationGeneration(cascade);
            if (this.geometryStampBaselineValid
                    && stamp != this.observedGeometryMutations[cascade]) {
                changedCascades |= 1L << cascade;
            }
            this.observedGeometryMutations[cascade] = stamp;
        }
        this.geometryStampBaselineValid = true;
        if (changedCascades == 0L) return;
        this.pendingGeometryDebtCascadeMask = mergeGeometryDebtCascadeMask(
                this.pendingGeometryDebtCascadeMask, changedCascades
        );
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            if ((changedCascades & (1L << cascade)) != 0L) {
                this.geometryDebtSerials[cascade]++;
            }
        }
    }

    static long changedGeometryCascadeMask(
            final long[] previous,
            final long[] next
    ) {
        Objects.requireNonNull(previous, "previous");
        Objects.requireNonNull(next, "next");
        if (previous.length != GiLiveLayout.CASCADE_COUNT
                || next.length != GiLiveLayout.CASCADE_COUNT) {
            throw new IllegalArgumentException("G6 geometry generations do not match cascade topology");
        }
        long changed = 0L;
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            if (previous[cascade] != next[cascade]) {
                changed |= 1L << cascade;
            }
        }
        return changed;
    }

    static long mergeGeometryDebtCascadeMask(
            final long pendingMask,
            final long newlyChangedMask
    ) {
        long validMask = (1L << GiLiveLayout.CASCADE_COUNT) - 1L;
        if ((pendingMask & ~validMask) != 0L || (newlyChangedMask & ~validMask) != 0L) {
            throw new IllegalArgumentException("G6 geometry debt cascade mask is invalid");
        }
        return pendingMask | newlyChangedMask;
    }

    private long unplannedGeometryMask(final int cascade) {
        return unplannedGeometryMask(this.pendingGeometryDebtCascadeMask, cascade,
                this.geometryPlanSerials[cascade], this.geometryDebtSerials[cascade]);
    }

    /**
     * A new occluder invalidates the whole cascade once. After plan admission the
     * native required mask and the retained exact basis already exclude every
     * unfinished brick. Reapplying ALL on each unrelated source epoch would
     * erase completed batches faster than the cascade could converge. Keep the
     * debt pending for acknowledgment and fence newer geometry even while BUSY.
     */
    static long unplannedGeometryMask(final long cascadeMask, final int cascade,
                                      final long plannedSerial, final long currentSerial) {
        return plannedSerial == currentSerial ? 0L : geometryDebtBrickMask(cascadeMask, cascade);
    }

    static long geometryDebtBrickMask(final long cascadeMask, final int cascade) {
        if (cascade < 0 || cascade >= GiLiveLayout.CASCADE_COUNT
                || (cascadeMask & ~((1L << GiLiveLayout.CASCADE_COUNT) - 1L)) != 0L) {
            throw new IllegalArgumentException("G6 geometry debt query is invalid");
        }
        return (cascadeMask & (1L << cascade)) != 0L
                ? GiLiveLayout.ALL_BRICKS_MASK : 0L;
    }

    static boolean geometryDebtReceiptMayClear(
            final long plannedSerial,
            final long currentDebtSerial
    ) {
        return plannedSerial == currentDebtSerial;
    }

    private void mergeChangedBlockMasks(
            final GiSemanticTransportFieldView field, final long[] destination
    ) {
        java.util.Arrays.fill(this.coalescedMasks, 0L);
        computeChangedBlockMasks(field, this.coalescedMasks);
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            destination[cascade] |= this.coalescedMasks[cascade];
        }
    }

    static long expandTransportHalo(final long coreMask) {
        long expanded = coreMask;
        for (int brick = 0; brick < 64; brick++) {
            if ((coreMask & (1L << brick)) == 0L) continue;
            int x = brick & 3;
            int y = (brick >> 2) & 3;
            int z = brick >> 4;
            for (int dz = -1; dz <= 1; dz++) for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int nx = x + dx, ny = y + dy, nz = z + dz;
                    if (nx >= 0 && nx < 4 && ny >= 0 && ny < 4 && nz >= 0 && nz < 4) {
                        expanded |= 1L << ((nz * 4 + ny) * 4 + nx);
                    }
                }
            }
        }
        return expanded;
    }

    /** Never lets a source-only refinement erase semantic reset/block/scroll work. */
    static long authoritativeAffectedMask(
            final GiLiveUpdateClass updateClass,
            final long conservativeMask,
            final long affectedMask,
            final boolean exactAffectedMaskAvailable
    ) {
        if (!exactAffectedMaskAvailable || updateClass == GiLiveUpdateClass.FULL_RESET) {
            return conservativeMask;
        }
        long sourceMask = expandTransportHalo(affectedMask);
        return updateClass == GiLiveUpdateClass.STATIC_SOURCE
                ? sourceMask : conservativeMask | sourceMask;
    }

    /** Source drift with no exact G3 affected mask invalidates every provisional receiver brick. */
    static long provisionalAffectedMask(
            final GiLiveUpdateClass updateClass,
            final long conservativeMask,
            final long affectedMask,
            final boolean exactAffectedMaskAvailable,
            final boolean sourceIdentityChanged
    ) {
        if (sourceIdentityChanged && !exactAffectedMaskAvailable) {
            return GiLiveLayout.ALL_BRICKS_MASK;
        }
        if (exactAffectedMaskAvailable) {
            return stickyKnownAffectedMask(
                    updateClass, conservativeMask, affectedMask, true
            );
        }
        return authoritativeAffectedMask(
                updateClass, conservativeMask, affectedMask, exactAffectedMaskAvailable
        );
    }

    /** Unknown source identity is a temporary visibility barrier, never sticky physical dirt. */
    static long stickyKnownAffectedMask(
            final GiLiveUpdateClass updateClass,
            final long conservativeMask,
            final long affectedMask,
            final boolean exactAffectedMaskAvailable
    ) {
        Objects.requireNonNull(updateClass, "updateClass");
        return exactAffectedMaskAvailable
                ? conservativeMask | expandTransportHalo(affectedMask)
                : conservativeMask;
    }

    /**
     * A structural FULL_RESET has no compatible exact basis, so its ALL visibility requirement
     * belongs to exact/requiredToConverge rather than sticky incremental dirt. Incremental and
     * scroll transitions keep their CPU-proven semantic/source masks normally.
     */
    static long stickyKnownPhysicalDirt(
            final GiLiveUpdateClass updateClass,
            final long conservativeMask,
            final long affectedMask,
            final boolean exactAffectedMaskAvailable
    ) {
        return updateClass == GiLiveUpdateClass.FULL_RESET
                ? 0L : stickyKnownAffectedMask(
                        updateClass, conservativeMask,
                        affectedMask, exactAffectedMaskAvailable
                );
    }

    /** Final G3 refinement never erases dirt accumulated relative to G6's captured basis. */
    static long authoritativePlanAffectedMask(
            final long conservativeMask,
            final long authoritativeSourceMask
    ) {
        return conservativeMask | expandTransportHalo(authoritativeSourceMask);
    }

    /** Drops pre-plan dirt once native exact/required plus the fixed queue durably own it. */
    static long conservativeMaskAfterAcceptedPlan(
            final boolean preserveExact,
            final long conservativeMask,
            final long transferredSourceMask
    ) {
        // The arguments document the ownership being transferred. The result is deliberately
        // empty for both incremental and reset plans: baseExact has already removed every bit
        // in their union, while requiredToConverge keeps every non-exact brick queued.
        return 0L;
    }

    /**
     * A source identity with no exact G3 mask must provisionally hide every cascade. The retained
     * scroll basis is kept separately so the later authoritative plan can recover unaffected
     * cells without turning this temporary fail-closed mask into permanent full-volume dirt.
     */
    static long retainedProvisionalAffectedMask(
            final GiLiveUpdateClass observedUpdateClass,
            final long conservativeMask,
            final long affectedSourceMask,
            final boolean exactAffectedMaskAvailable,
            final boolean sourceIdentityChanged
    ) {
        if (observedUpdateClass != GiLiveUpdateClass.BLOCK
                && observedUpdateClass != GiLiveUpdateClass.STATIC_SOURCE) {
            throw new IllegalArgumentException(
                    "G6 retained provisional overlap must be block/source-only"
            );
        }
        if (sourceIdentityChanged && !exactAffectedMaskAvailable) {
            return GiLiveLayout.ALL_BRICKS_MASK;
        }
        return exactAffectedMaskAvailable
                ? conservativeMask | expandTransportHalo(affectedSourceMask)
                : conservativeMask;
    }

    /**
     * Admitted work blocks reuse while in flight. A confirmed remap-only completion can reopen
     * the relocated basis; physical transport completion can never reopen that captured basis.
     */
    static boolean shouldRetainPendingBasis(
            final GiLiveUpdateClass activeUpdateClass,
            final boolean capturedBasisAvailable,
            final GiLiveUpdateClass observedUpdateClass,
            final boolean workAdmissionOccurred
    ) {
        // A compatible environment reset can preserve receiver history for display,
        // but all its bricks still need new lighting. Recapture the strict masks
        // and physical scroll instead of promoting the pre-reset basis to exact.
        return activeUpdateClass != null
                && activeUpdateClass != GiLiveUpdateClass.FULL_RESET
                && capturedBasisAvailable
                && (observedUpdateClass == GiLiveUpdateClass.BLOCK
                || observedUpdateClass == GiLiveUpdateClass.STATIC_SOURCE)
                && !workAdmissionOccurred;
    }

    static boolean canReuseCompletedScrollRemapBasis(
            final boolean remapOnly,
            final boolean preserveExact,
            final boolean activeEpochAuthoritative,
            final GiLiveUpdateClass activeUpdateClass
    ) {
        return remapOnly && preserveExact && !activeEpochAuthoritative
                && activeUpdateClass == GiLiveUpdateClass.SCROLL;
    }

    /**
     * Same-grid content/source churn remains inside the earliest unfinished reset root. A
     * bounded origin move is also a root child while near lacks a fully exact compatible basis;
     * once near is complete it is an independently visible scroll and receives its own SLA.
     */
    static boolean shouldRetainOpenFullResetChild(
            final boolean fullResetRootOpen,
            final boolean sameStructuralRoot,
            final boolean sameOrigins,
            final boolean nearCascadeFullyReady,
            final GiLiveUpdateClass childUpdateClass
    ) {
        if (!fullResetRootOpen || !sameStructuralRoot) return false;
        if (childUpdateClass == GiLiveUpdateClass.SCROLL) {
            return !nearCascadeFullyReady;
        }
        return !nearCascadeFullyReady && sameOrigins
                && (childUpdateClass == GiLiveUpdateClass.BLOCK
                || childUpdateClass == GiLiveUpdateClass.STATIC_SOURCE);
    }

    static boolean shouldCloseOpenFullResetRoot(
            final boolean fullResetRootOpen,
            final boolean activeEpochAuthoritative,
            final boolean allCascadesReady,
            final int stablePublicationSubmits
    ) {
        if (stablePublicationSubmits < 0) {
            throw new IllegalArgumentException("Negative G6 full-reset stability count");
        }
        return fullResetRootOpen && activeEpochAuthoritative && allCascadesReady
                && stablePublicationSubmits >= FULL_RESET_STABLE_PUBLICATION_SUBMITS;
    }

    static boolean shouldHoldCompletedFullResetPublication(
            final boolean fullResetRootOpen,
            final boolean activeEpochAuthoritative,
            final boolean allCascadesReady,
            final boolean sameStructuralRoot,
            final boolean sameOrigins,
            final GiLiveUpdateClass pendingClass
    ) {
        return fullResetRootOpen && activeEpochAuthoritative && allCascadesReady
                && sameStructuralRoot && sameOrigins
                && (pendingClass == GiLiveUpdateClass.BLOCK
                || pendingClass == GiLiveUpdateClass.STATIC_SOURCE);
    }

    static boolean shouldRebasePendingScheduler(
            final @Nullable GiLiveEpoch queuedEpoch,
            final GiLiveEpoch authoritative,
            final GiLiveUpdateClass updateClass,
            final boolean preserveExact,
            final boolean completionPending,
            final int inFlightBricks,
            final int ownedBricks
    ) {
        Objects.requireNonNull(authoritative, "authoritative");
        Objects.requireNonNull(updateClass, "updateClass");
        if (inFlightBricks < 0 || ownedBricks < 0 || inFlightBricks > ownedBricks) {
            throw new IllegalArgumentException("Invalid G6 scheduler ownership for rebase");
        }
        return queuedEpoch != null
                && ownedBricks > 0
                && inFlightBricks == 0
                && !completionPending
                && preserveExact
                && (updateClass == GiLiveUpdateClass.BLOCK
                || updateClass == GiLiveUpdateClass.STATIC_SOURCE)
                && authoritative.isSameGridInputSuccessorOf(queuedEpoch);
    }

    static boolean shouldEncodeProvisionalNearScrollRemap(
            final boolean authoritative,
            final GiLiveUpdateClass updateClass,
            final boolean nearScroll,
            final boolean nearPrepared
    ) {
        return !authoritative
                && updateClass == GiLiveUpdateClass.SCROLL
                && nearScroll
                && !nearPrepared;
    }

    /** Only a native OK submission may become an asynchronous completion receipt. */
    static boolean nativeSubmissionAccepted(final int status) {
        return status == GiLiveLayout.STATUS_OK;
    }

    /** A provisional near remap cannot silently consume pending outer-cascade scrolls. */
    static boolean scrollRemapPendingAfterProvisionalRebase(
            final boolean scrolling,
            final boolean provisionalRemapPrepared
    ) {
        return scrolling && !provisionalRemapPrepared;
    }

    /**
     * A compatible receiver tuple is safe before any brick becomes exact. Native keeps its
     * receiver mask separate from exact publication: same-origin invalidation retains it
     * immediately, while scroll makes it usable only after the remap encoder has been admitted
     * ahead of terrain draws. Requiring a non-zero exact mask here made ordinary walking bind
     * global zero for several frames even though compatible receiver history already existed.
     */
    static boolean provisionalReceiverHistoryCanBind(
            final boolean authoritative,
            final boolean preserveExact,
            final GiLiveUpdateClass updateClass,
            final boolean nearPrepared
    ) {
        Objects.requireNonNull(updateClass, "updateClass");
        return !authoritative && preserveExact
                && (updateClass != GiLiveUpdateClass.SCROLL || nearPrepared);
    }

    static int unavailableAuthoritativeSourceStatus(
            final boolean authoritativePlanAvailable,
            final int receiverVisibleMask
    ) {
        if (!hasSampleableReceiverHistory(receiverVisibleMask)) {
            return STATUS_INPUT_NOT_READY;
        }
        return authoritativePlanAvailable ? STATUS_NO_WORK : STATUS_RETAINED_HISTORY;
    }

    /**
     * Native proves sampleability independently per cascade and per brick. An unavailable outer
     * source cannot veto a current near footprint; the vertex receiver rejects every uncovered
     * footprint itself. Full-cascade ready bits remain a separate convergence contract.
     */
    static boolean hasSampleableReceiverHistory(final int receiverVisibleMask) {
        if ((receiverVisibleMask & ~GiLiveLayout.READY_MASK_ALL) != 0) {
            throw new IllegalArgumentException("G6 receiver-visible mask is out of range");
        }
        return receiverVisibleMask != 0;
    }

    /** Includes unfinished work inherited from a superseded epoch, not only its latest dirt. */
    static long requiredToConverge(
            final long retainedCompatibleExactMask,
            final long affectedMask
    ) {
        return ~(retainedCompatibleExactMask & ~affectedMask);
    }

    /** Exact Java mirror of native scrollRetainedMask, expressed in block-space deltas. */
    static long scrollRetainedExactMask(
            final long previousMask,
            final int cascade,
            final int dxBlocks,
            final int dyBlocks,
            final int dzBlocks
    ) {
        int cellSize = GiDirectSourceLayout.cellSizeBlocks(cascade);
        if (dxBlocks % cellSize != 0 || dyBlocks % cellSize != 0
                || dzBlocks % cellSize != 0) return 0L;
        int dx = dxBlocks / cellSize;
        int dy = dyBlocks / cellSize;
        int dz = dzBlocks / cellSize;
        if (Math.abs(dx) >= 32 || Math.abs(dy) >= 32 || Math.abs(dz) >= 32) return 0L;
        long result = 0L;
        for (int destinationBrick = 0; destinationBrick < 64; destinationBrick++) {
            int brickX = destinationBrick & 3;
            int brickY = (destinationBrick >> 2) & 3;
            int brickZ = destinationBrick >> 4;
            boolean compatible = true;
            for (int cornerZIndex = 0; cornerZIndex < 2; cornerZIndex++) {
                int cornerZ = cornerZIndex * 7;
                for (int cornerYIndex = 0; cornerYIndex < 2; cornerYIndex++) {
                    int cornerY = cornerYIndex * 7;
                    for (int cornerXIndex = 0; cornerXIndex < 2; cornerXIndex++) {
                        int cornerX = cornerXIndex * 7;
                        int sourceX = brickX * 8 + cornerX + dx;
                        int sourceY = brickY * 8 + cornerY + dy;
                        int sourceZ = brickZ * 8 + cornerZ + dz;
                        if (sourceX < 0 || sourceX >= 32 || sourceY < 0 || sourceY >= 32
                                || sourceZ < 0 || sourceZ >= 32) {
                            compatible = false;
                            continue;
                        }
                        int sourceBrick = (sourceZ >> 3) << 4
                                | (sourceY >> 3) << 2 | (sourceX >> 3);
                        if ((previousMask & (1L << sourceBrick)) == 0L) {
                            compatible = false;
                        }
                    }
                }
            }
            if (compatible) result |= 1L << destinationBrick;
        }
        return result;
    }

    /** Mirrors the native same-origin plan refinement used after provisional -> authoritative. */
    static long exactMaskAfterPlan(
            final long retainedExactMask,
            final long requiredMask,
            final boolean scrolling
    ) {
        return scrolling ? 0L : retainedExactMask & ~requiredMask;
    }

    /** Per-cascade retained tuple selection for provisional -> authoritative handoff. */
    static long retainedExactForTransition(
            final long preProvisionalExactMask,
            final long currentExactMask,
            final boolean retainCapturedBasis
    ) {
        return retainCapturedBasis ? preProvisionalExactMask : currentExactMask;
    }

    private static long scrollExposedMask(
            final int cascade, final int dxBlocks, final int dyBlocks, final int dzBlocks
    ) {
        int cellSize = GiDirectSourceLayout.cellSizeBlocks(cascade);
        if (dxBlocks % cellSize != 0 || dyBlocks % cellSize != 0
                || dzBlocks % cellSize != 0) return GiLiveLayout.ALL_BRICKS_MASK;
        int dx = dxBlocks / cellSize, dy = dyBlocks / cellSize, dz = dzBlocks / cellSize;
        long mask = 0L;
        for (int brick = 0; brick < 64; brick++) {
            int x0 = (brick & 3) * 8 + dx;
            int y0 = ((brick >> 2) & 3) * 8 + dy;
            int z0 = (brick >> 4) * 8 + dz;
            if (x0 < 0 || x0 + 7 >= 32 || y0 < 0 || y0 + 7 >= 32
                    || z0 < 0 || z0 + 7 >= 32) mask |= 1L << brick;
        }
        return mask;
    }

    private GiLiveEpoch epochFromObservation(
            final GiSemanticTransportFieldView field, final long staticEpoch,
            final long dynamicEpoch, final long environmentEpoch
    ) {
        return new GiLiveEpoch(nextVersion(), field.world().dimensionId(),
                field.worldGeneration(), field.resourceEpoch(), field.materialEpoch(),
                field.clipmapGeneration(), field.paletteGeneration(), field.contentGeneration(),
                staticEpoch, dynamicEpoch, environmentEpoch,
                origin(field, 0), origin(field, 1), origin(field, 2));
    }

    private GiLiveEpoch epochFromSource(
            final GiSemanticTransportFieldView field,
            final GiDirectSourceCoordinator.LiveSource source,
            final GiDynamicSourceSnapshot dynamic
    ) {
        GiDirectSourceEpoch directEpoch = source.epoch();
        return new GiLiveEpoch(nextVersion(), field.world().dimensionId(),
                directEpoch.g2WorldGeneration(), directEpoch.g2ResourceEpoch(),
                directEpoch.g2MaterialEpoch(), directEpoch.g2ClipmapGeneration(),
                directEpoch.g2PaletteGeneration(), directEpoch.g2ContentGeneration(),
                directEpoch.staticLightRegistryEpoch(), dynamic.epoch().sourceEpoch(),
                directEpoch.environmentEpoch(),
                origin(source, 0), origin(source, 1), origin(source, 2));
    }

    private long nextVersion() {
        this.nextEpochVersion = Math.incrementExact(this.nextEpochVersion);
        return this.nextEpochVersion;
    }

    private static GiLiveEpoch.Origin origin(
            final GiSemanticTransportFieldView field, final int cascade
    ) {
        int offset = cascade * 3;
        return new GiLiveEpoch.Origin(field.originComponent(offset),
                field.originComponent(offset + 1), field.originComponent(offset + 2));
    }

    private static GiLiveEpoch.Origin origin(
            final GiDirectSourceCoordinator.LiveSource source, final int cascade
    ) {
        int offset = cascade * 3;
        return new GiLiveEpoch.Origin(source.originComponent(offset),
                source.originComponent(offset + 1), source.originComponent(offset + 2));
    }

    private boolean observationChanged(
            final GiSemanticTransportFieldView field, final GiDynamicSourceSnapshot dynamic,
            final long staticEpoch, final boolean staticHealthy, final long environmentDigest
    ) {
        if (!this.observed) return true;
        if (!Objects.equals(this.observedDimension, field.world().dimensionId())
                || this.observedWorld != field.worldGeneration()
                || this.observedResource != field.resourceEpoch()
                || this.observedMaterial != field.materialEpoch()
                || this.observedClipmap != field.clipmapGeneration()
                || this.observedPalette != field.paletteGeneration()
                || this.observedContent != field.contentGeneration()
                || this.observedStatic != staticEpoch
                || this.observedStaticHealthy != staticHealthy
                || this.observedDynamic != dynamic.epoch().sourceEpoch()
                || this.observedDynamicHash != dynamic.sourceHash()
                || this.observedEnvironmentDigest != environmentDigest) return true;
        for (int index = 0; index < this.observedOrigins.length; index++) {
            if (this.observedOrigins[index] != field.originComponent(index)) return true;
        }
        return false;
    }

    private boolean observationMatchesExceptEnvironment(
            final GiSemanticTransportFieldView field,
            final GiDynamicSourceSnapshot dynamic,
            final long staticEpoch,
            final boolean staticHealthy
    ) {
        if (!this.observed
                || !Objects.equals(this.observedDimension, field.world().dimensionId())
                || this.observedWorld != field.worldGeneration()
                || this.observedResource != field.resourceEpoch()
                || this.observedMaterial != field.materialEpoch()
                || this.observedClipmap != field.clipmapGeneration()
                || this.observedPalette != field.paletteGeneration()
                || this.observedContent != field.contentGeneration()
                || this.observedStatic != staticEpoch
                || this.observedStaticHealthy != staticHealthy
                || this.observedDynamic != dynamic.epoch().sourceEpoch()
                || this.observedDynamicHash != dynamic.sourceHash()) {
            return false;
        }
        return sameObservedOrigins(field);
    }

    /** State-machine boundary for {@code valid D -> unavailable -> valid D}. */
    static boolean recoveredUnavailableEnvironmentMatchesObserved(
            final boolean deferredUnavailable,
            final GiLiveUpdateClass deferredClass,
            final long observedDigest,
            final long returnedDigest,
            final boolean allOtherInputsMatch
    ) {
        return deferredUnavailable
                && deferredClass == GiLiveUpdateClass.FULL_RESET
                && observedDigest != 0L
                && returnedDigest == observedDigest
                && allOtherInputsMatch;
    }

    private boolean sameObservedStructuralRoot(final GiSemanticTransportFieldView field) {
        return this.observed
                && Objects.equals(this.observedDimension, field.world().dimensionId())
                && this.observedWorld == field.worldGeneration()
                && this.observedResource == field.resourceEpoch()
                && this.observedMaterial == field.materialEpoch()
                && this.observedPalette == field.paletteGeneration();
    }

    private boolean sameObservedOrigins(final GiSemanticTransportFieldView field) {
        if (!this.observed) return false;
        for (int index = 0; index < this.observedOrigins.length; index++) {
            if (this.observedOrigins[index] != field.originComponent(index)) return false;
        }
        return true;
    }

    private boolean sourceIdentityChanged(
            final GiDynamicSourceSnapshot dynamic,
            final long staticEpoch,
            final boolean staticHealthy,
            final long environmentDigest
    ) {
        return !this.observed
                || this.observedStatic != staticEpoch
                || this.observedStaticHealthy != staticHealthy
                || this.observedDynamic != dynamic.epoch().sourceEpoch()
                || this.observedDynamicHash != dynamic.sourceHash()
                || this.observedEnvironmentDigest != environmentDigest;
    }

    private void recordDeferredObservation(
            final GiLiveUpdateClass updateClass,
            final long submitIndex
    ) {
        if (submitIndex < 0L) {
            throw new IllegalArgumentException("G6 deferred observation submit is invalid");
        }
        if (this.deferredUpdateClass == null) {
            this.deferredFirstAffectedSubmitIndex = submitIndex;
        } else if (submitIndex < this.deferredFirstAffectedSubmitIndex) {
            throw new IllegalArgumentException("G6 deferred observation moved backwards");
        }
        this.deferredUpdateClass = GiLiveUpdateClass.merge(
                this.deferredUpdateClass, updateClass
        );
    }

    private void recordDeferredSourceMasks(
            final GiSemanticTransportFieldView field,
            final GiDynamicSourceSnapshot dynamic,
            final long staticEpoch,
            final boolean staticHealthy,
            final long environmentDigest
    ) {
        if (!sourceIdentityChanged(dynamic, staticEpoch, staticHealthy, environmentDigest)) {
            return;
        }
        for (int index = 0; index < this.observedOrigins.length; index++) {
            if (field.originComponent(index) != this.observedOrigins[index]) {
                // Brick bits are only comparable inside the same cascade coordinate system.
                // A scroll observed while an older-origin batch is in flight therefore needs a
                // conservative successor, not a union of masks from two different grids.
                this.deferredSourceMaskUnknown = true;
                return;
            }
        }
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            this.observedAffectedMasks[cascade] = 0L;
        }
        boolean exact = this.direct.copyObservedLiveAffectedBrickMasks(
                field, staticHealthy ? staticEpoch : 0L, environmentDigest,
                dynamic.epoch().sourceEpoch(), dynamic.sourceHash(),
                this.observedAffectedMasks
        );
        if (!exact) {
            this.deferredSourceMaskUnknown = true;
            return;
        }
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            this.deferredAffectedMasks[cascade] |= this.observedAffectedMasks[cascade];
        }
    }

    private boolean copyCombinedAffectedMasks(
            final GiSemanticTransportFieldView field,
            final GiDynamicSourceSnapshot dynamic,
            final long staticEpoch,
            final boolean staticHealthy,
            final long environmentDigest
    ) {
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            this.observedAffectedMasks[cascade] = 0L;
        }
        boolean exact = this.direct.copyObservedLiveAffectedBrickMasks(
                field, staticHealthy ? staticEpoch : 0L, environmentDigest,
                dynamic.epoch().sourceEpoch(), dynamic.sourceHash(),
                this.observedAffectedMasks
        );
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            this.observedAffectedMasks[cascade] |= this.deferredAffectedMasks[cascade];
        }
        return exact && !this.deferredSourceMaskUnknown;
    }

    private void clearDeferredObservation() {
        this.deferredUpdateClass = null;
        this.deferredFirstAffectedSubmitIndex = -1L;
        this.deferredSourceMaskUnknown = false;
        this.deferredEnvironmentIdentityUnavailable = false;
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            this.deferredAffectedMasks[cascade] = 0L;
        }
    }

    private GiLiveUpdateClass classifyObservation(
            final GiSemanticTransportFieldView field, final GiDynamicSourceSnapshot dynamic,
            final long staticEpoch, final boolean staticHealthy, final long environmentDigest
    ) {
        if (!this.observed
                || !Objects.equals(this.observedDimension, field.world().dimensionId())
                || this.observedWorld != field.worldGeneration()
                || this.observedResource != field.resourceEpoch()
                || this.observedMaterial != field.materialEpoch()
                || this.observedPalette != field.paletteGeneration()) {
            return GiLiveUpdateClass.FULL_RESET;
        }
        // The three physical grids advance independently. A lagging cascade may lose the
        // overlap even during a small camera step, while other cascades still cover the scene.
        if (!hasCompatibleReceiverCascade(field)) return GiLiveUpdateClass.FULL_RESET;
        boolean originsChanged = false;
        for (int index = 0; index < this.observedOrigins.length; index++) {
            int next = field.originComponent(index);
            if (next == this.observedOrigins[index]) continue;
            originsChanged = true;
        }
        if (originsChanged || this.observedClipmap != field.clipmapGeneration()) {
            // Native remaps the physical 32-cell volume, including multi-brick overlap.
            // Cascades without physical overlap receive their own reset in the scroll plan.
            return GiLiveUpdateClass.SCROLL;
        }
        boolean contentChanged = this.observedContent != field.contentGeneration();
        boolean environmentChanged = this.observedEnvironmentDigest != environmentDigest;
        boolean sourceChanged = this.observedStatic != staticEpoch
                || this.observedStaticHealthy != staticHealthy
                || this.observedDynamic != dynamic.epoch().sourceEpoch()
                || this.observedDynamicHash != dynamic.sourceHash()
                || environmentChanged;
        if (contentChanged || sourceChanged) {
            return classifyIncrementalObservation(
                    contentChanged, sourceChanged, environmentChanged
            );
        }
        return GiLiveUpdateClass.BLOCK;
    }

    private boolean hasCompatibleReceiverCascade(final GiSemanticTransportFieldView field) {
        if (!this.receiverOriginsKnown) return true;
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            if (physicalScrollBasisCompatible(field, cascade)) return true;
        }
        return false;
    }

    private boolean physicalScrollBasisCompatible(
            final GiSemanticTransportFieldView field,
            final int cascade
    ) {
        int offset = cascade * 3;
        for (int index = offset; index < offset + 3; index++) {
            if (!physicalScrollComponentCompatible(
                    cascade, field.originComponent(index), this.receiverOrigins[index])) return false;
        }
        return true;
    }

    private boolean receiverOriginsMatch(final GiSemanticTransportFieldView field) {
        if (!this.receiverOriginsKnown) return false;
        for (int index = 0; index < this.receiverOrigins.length; index++) {
            if (field.originComponent(index) != this.receiverOrigins[index]) return false;
        }
        return true;
    }

    /** Native scroll alignment/range admission mirrored without overflowing block deltas. */
    static boolean physicalScrollComponentCompatible(
            final int cascade, final int nextOrigin, final int physicalOrigin
    ) {
        int cellSize = GiDirectSourceLayout.cellSizeBlocks(cascade);
        long delta = (long) nextOrigin - physicalOrigin;
        return delta % cellSize == 0 && Math.abs(delta / cellSize) < 32L;
    }

    /** Environment irradiance changes every direct-field brick and keeps the global SLA class. */
    static GiLiveUpdateClass classifyIncrementalObservation(
            final boolean contentChanged,
            final boolean sourceChanged,
            final boolean environmentChanged
    ) {
        if (environmentChanged) return GiLiveUpdateClass.FULL_RESET;
        return GiLiveUpdateClass.merge(
                contentChanged ? GiLiveUpdateClass.BLOCK : null,
                sourceChanged ? GiLiveUpdateClass.STATIC_SOURCE : null
        );
    }

    private GiLiveLayout.ResetKind resetKindFor(
            final GiLiveUpdateClass updateClass, final GiSemanticTransportFieldView field,
            final long staticEpoch, final boolean staticHealthy
    ) {
        if (!this.observed || this.observedWorld != field.worldGeneration()
                || !Objects.equals(this.observedDimension, field.world().dimensionId())) {
            return GiLiveLayout.ResetKind.WORLD;
        }
        if (updateClass == GiLiveUpdateClass.FULL_RESET) {
            boolean originJump = false;
            for (int index = 0; index < this.observedOrigins.length; index++) {
                originJump |= this.observedOrigins[index] != field.originComponent(index);
            }
            return originJump ? GiLiveLayout.ResetKind.TELEPORT
                    : GiLiveLayout.ResetKind.EXPLICIT;
        }
        if (updateClass == GiLiveUpdateClass.SCROLL) return GiLiveLayout.ResetKind.SCROLL;
        if (updateClass == GiLiveUpdateClass.STATIC_SOURCE
                || this.observedStatic != staticEpoch
                || this.observedStaticHealthy != staticHealthy) {
            return GiLiveLayout.ResetKind.SOURCE;
        }
        return GiLiveLayout.ResetKind.EXPLICIT;
    }

    private void rememberObservation(
            final GiSemanticTransportFieldView field, final GiDynamicSourceSnapshot dynamic,
            final long staticEpoch, final boolean staticHealthy, final long environmentDigest
    ) {
        this.observed = true;
        this.observedDimension = field.world().dimensionId();
        this.observedWorld = field.worldGeneration();
        this.observedResource = field.resourceEpoch();
        this.observedMaterial = field.materialEpoch();
        this.observedClipmap = field.clipmapGeneration();
        this.observedPalette = field.paletteGeneration();
        this.observedContent = field.contentGeneration();
        this.observedStatic = staticEpoch;
        this.observedStaticHealthy = staticHealthy;
        this.observedDynamic = dynamic.epoch().sourceEpoch();
        this.observedDynamicHash = dynamic.sourceHash();
        this.observedEnvironmentDigest = environmentDigest;
        for (int index = 0; index < this.observedOrigins.length; index++) {
            this.observedOrigins[index] = field.originComponent(index);
        }
        for (int brick = 0; brick < this.observedBrickStamps.length; brick++) {
            this.observedBrickStamps[brick] = field.brickContentStamp(brick);
        }
        for (int cascade = 0; cascade < GiLiveLayout.CASCADE_COUNT; cascade++) {
            this.observedGeometryMutations[cascade] = field.geometryMutationGeneration(cascade);
        }
        this.geometryStampBaselineValid = true;
    }

    private void resetReceiverOrigins(final GiSemanticTransportFieldView field) {
        for (int index = 0; index < this.receiverOrigins.length; index++) {
            this.receiverOrigins[index] = field.originComponent(index);
        }
        this.receiverOriginsKnown = true;
    }

    /**
     * Native changes the physical atlas grid when it accepts a prepared encode. The encoder is
     * ordered before terrain draws in the same command buffer; an asynchronous failure makes the
     * whole G6 runtime invalid, so Java can advance this mirror at admission without ambiguity.
     */
    private void advanceReceiverOrigin(final GiLiveEpoch epoch, final int cascade) {
        GiLiveEpoch.Origin origin = epoch.origin(cascade);
        int offset = cascade * 3;
        this.receiverOrigins[offset] = origin.x();
        this.receiverOrigins[offset + 1] = origin.y();
        this.receiverOrigins[offset + 2] = origin.z();
        this.receiverOriginsKnown = true;
    }

    private void advanceSourceTick(final long inputSourceTick) {
        if (this.lastInputSourceTick == Long.MIN_VALUE) this.logicalSourceTick = inputSourceTick;
        else if (inputSourceTick > this.lastInputSourceTick) {
            this.logicalSourceTick = Math.addExact(
                    this.logicalSourceTick, inputSourceTick - this.lastInputSourceTick);
        } else if (inputSourceTick < this.lastInputSourceTick) {
            this.logicalSourceTick = Math.incrementExact(this.logicalSourceTick);
        }
        this.lastInputSourceTick = inputSourceTick;
    }

    private static boolean matchesAuthoritative(
            final @Nullable GiLiveEpoch active, final GiSemanticTransportFieldView field,
            final GiDirectSourceCoordinator.LiveSource source,
            final GiDynamicSourceSnapshot dynamic
    ) {
        if (active == null) return false;
        GiDirectSourceEpoch direct = source.epoch();
        if (!active.dimensionId().equals(field.world().dimensionId())
                || active.worldGeneration() != direct.g2WorldGeneration()
                || active.resourceEpoch() != direct.g2ResourceEpoch()
                || active.materialEpoch() != direct.g2MaterialEpoch()
                || active.clipmapGeneration() != direct.g2ClipmapGeneration()
                || active.paletteGeneration() != direct.g2PaletteGeneration()
                || active.contentGeneration() != direct.g2ContentGeneration()
                || active.staticSourceEpoch() != direct.staticLightRegistryEpoch()
                || active.dynamicSourceEpoch() != dynamic.epoch().sourceEpoch()
                || active.environmentEpoch() != direct.environmentEpoch()) return false;
        for (int index = 0; index < 9; index++) {
            GiLiveEpoch.Origin origin = active.origin(index / 3);
            int expected = switch (index % 3) {
                case 0 -> origin.x();
                case 1 -> origin.y();
                default -> origin.z();
            };
            if (source.originComponent(index) != expected
                    || field.originComponent(index) != expected) return false;
        }
        return true;
    }

    private static boolean sourceMatchesObservation(
            final GiSemanticTransportFieldView field,
            final GiDirectSourceCoordinator.LiveSource source,
            final GiDynamicSourceSnapshot dynamic
    ) {
        GiDirectSourceEpoch direct = source.epoch();
        if (!field.world().dimensionId().equals(direct.staticLightWorld().dimensionId())
                || field.worldGeneration() != direct.g2WorldGeneration()
                || field.resourceEpoch() != direct.g2ResourceEpoch()
                || field.materialEpoch() != direct.g2MaterialEpoch()
                || field.clipmapGeneration() != direct.g2ClipmapGeneration()
                || field.paletteGeneration() != direct.g2PaletteGeneration()
                || field.contentGeneration() != direct.g2ContentGeneration()
                || source.dynamicSourceEpoch() != dynamic.epoch().sourceEpoch()
                || source.dynamicSourceHash() != dynamic.sourceHash()) {
            return false;
        }
        for (int index = 0; index < 9; index++) {
            if (source.originComponent(index) != field.originComponent(index)) return false;
        }
        return true;
    }

    private static void requireDynamicWorld(
            final GiSemanticTransportFieldView field, final GiDynamicSourceSnapshot dynamic
    ) {
        if (!dynamic.epoch().world().dimensionId().equals(field.world().dimensionId())) {
            throw new IllegalArgumentException("G6 dynamic sources belong to another world");
        }
    }

    private static long positiveDigest(final long digest) {
        long positive = digest & Long.MAX_VALUE;
        return positive == 0L ? 1L : positive;
    }
    static boolean sourceEnvironmentIdentityReady(final long digest) {
        return digest != 0L;
    }
    static boolean unavailableEnvironmentHistoryCanBind(
            final boolean fullResetRootOpen,
            final boolean observed,
            final boolean sameStructuralRoot,
            final boolean sameOrigins,
            final long previousEnvironmentDigest
    ) {
        return !fullResetRootOpen && observed && sameStructuralRoot && sameOrigins
                && sourceEnvironmentIdentityReady(previousEnvironmentDigest);
    }
    static boolean retrySourceHistoryCanBind(
            final boolean preserveExact,
            final GiLiveUpdateClass updateClass,
            final boolean nearPrepared
    ) {
        return provisionalReceiverHistoryCanBind(
                false, preserveExact, updateClass, nearPrepared
        );
    }
    private boolean canRetainDeferredHistory(
            final GiLiveUpdateClass updateClass,
            final GiSemanticTransportFieldView field,
            final long environmentDigest
    ) {
        return deferredHistoryCanBind(
                updateClass, this.observed, sameObservedStructuralRoot(field),
                hasCompatibleReceiverCascade(field)
                        && compatibleEnvironmentSuccessor(field, environmentDigest)
        );
    }
    static boolean deferredHistoryCanBind(
            final GiLiveUpdateClass updateClass,
            final boolean observed,
            final boolean sameStructuralRoot,
            final boolean compatibleEnvironmentSuccessor
    ) {
        return observed && sameStructuralRoot && updateClass != null
                && (updateClass != GiLiveUpdateClass.FULL_RESET
                || compatibleEnvironmentSuccessor);
    }
    private boolean compatibleEnvironmentSuccessor(
            final GiSemanticTransportFieldView field,
            final long environmentDigest
    ) {
        return compatibleEnvironmentSuccessor(
                this.fullResetRootOpen, this.observed,
                sameObservedStructuralRoot(field), sameObservedOrigins(field),
                this.observedEnvironmentDigest, environmentDigest
        );
    }
    static boolean compatibleEnvironmentSuccessor(
            final boolean fullResetRootOpen,
            final boolean observed,
            final boolean sameStructuralRoot,
            final boolean sameOrigins,
            final long previousEnvironmentDigest,
            final long nextEnvironmentDigest
    ) {
        return !fullResetRootOpen && observed && sameStructuralRoot && sameOrigins
                && previousEnvironmentDigest != nextEnvironmentDigest;
    }
    static boolean retryWouldRepeatNonIdempotentScroll(
            final boolean preparedCascade, final boolean scrollCascade
    ) {
        return preparedCascade && scrollCascade;
    }
    private static long positiveOrOne(final long value) { return value > 0L ? value : 1L; }
    private void assertOwnerThread() {
        if (Thread.currentThread() != this.ownerThread) {
            throw new IllegalStateException("G6 live coordinator is render-thread confined");
        }
    }
}
