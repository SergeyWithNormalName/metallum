import Foundation
import Metal
import MetalFX
import QuartzCore

/**
 * Generation-local MetalFX lifecycle and presentation owner.
 *
 * It never acquires a drawable or presents from the Java render thread.  A
 * dedicated native worker serializes generated/real output, gates the real
 * member at the measured midpoint, and always attempts that mandatory real
 * member.  The stage-numbered entry points remain deterministic native
 * regression harnesses for the contracts that built the production path.
 */
final class MetallumFrameInterpolationCoordinator: @unchecked Sendable {
    static let ringSize = 3
    static let realOnlySlotIndex = ringSize
    static let generatedPresentationReserveNanoseconds: UInt64 = 1_000_000
    static let probeOpticalInputs =
        ProcessInfo.processInfo.environment["METALLUM_FI_IMAGE_PROBE_INPUTS"] == "1"
    let runtimeImageProbe = MetallumFiRuntimeImageProbe()
    static let maximumProductionTickets = 2
    static let productionAdmissionPhaseDiagnosticsEnabled = ProcessInfo.processInfo
        .environment["METALLUM_L2_TIMING_DETAIL"] == "1"
    /// Phase-only diagnostic: no GPU timing markers or queue-policy changes.
    static let presentationTraceEnabled = ProcessInfo.processInfo
        .environment["METALLUM_FI_PRESENTATION_TRACE"] == "1"
    static let presentationTraceLogQueue = DispatchQueue(
        label: "metallum.fi.presentation-trace", qos: .utility
    )
    static let maximumMandatoryRealRetries = 2
    /// Apple's pacing sample is capped at 100 ms. Sequential gaps inside that
    /// bound skip FI without masquerading as a frame-history discontinuity.
    static let maximumRecoverableProductionTimingGapSeconds = 0.100
    /// Legacy fallback runs on Minecraft's render thread.  Preserve pair order
    /// but drop the fallback after this bounded interval instead of creating a
    /// one-second gameplay hitch under a wedged drawable/presentation path.
    // One display interval is reserved for the real frame.  A generated frame
    // that misses its own slot by more than this small scheduler tolerance is
    // discarded instead of creating a two-present burst immediately before it.
    static let generatedLatenessToleranceNanoseconds: UInt64 = 1_000_000
    /// A committed producer must either reach its GPU-ready signal or fail open.
    /// Drawable availability itself is owned by CAMetalLayer.nextDrawable().
    static let producerSignalWatchdogMaximumNanoseconds: UInt64 = 100_000_000

    let key: Key
    let device: MTLDevice
    let layer: CAMetalLayer
    let state = NSCondition()
    let optionalDrawableQueue = DispatchQueue(label: "Metallum FI optional drawable", qos: .userInteractive)
    var optionalDrawableAcquisitionInFlight = false
    var optionalDrawableTicket: UInt64?
    var optionalDrawable: CAMetalDrawable?
    let schedulerWake = DispatchSemaphore(value: 0)
    let schedulerStopped = DispatchSemaphore(value: 0)
    let schedulerStarted = DispatchSemaphore(value: 0)
    let productionPacingWake = DispatchSemaphore(value: 0)
    let productionPacingStopped = DispatchSemaphore(value: 0)
    let productionPacingStarted = DispatchSemaphore(value: 0)
    let eventListener = MTLSharedEventListener(
        dispatchQueue: DispatchQueue(
            label: "Metallum FI GPU-ready notifications",
            qos: .userInteractive
        )
    )
    let precisionDeadlineTimer = MetallumPrecisionDeadlineTimer()
    let productionDeadlineTimer = MetallumPrecisionDeadlineTimer()
    private lazy var schedulerThread: Thread = Thread { [weak self] in
        self?.runPresentationScheduler()
    }
    private lazy var productionPacingThread: Thread = Thread { [weak self] in
        self?.runProductionPacingScheduler()
    }

    var renderQueue: MTLCommandQueue?
    var presentationQueue: MTLCommandQueue?
    var completionEvent: MTLSharedEvent?
    /// Separate from stage-7's synthetic accounting event.  Producer writes
    /// signal this event on the renderer queue; presentation work waits on it
    /// entirely on-GPU, with no CPU polling or cross-queue race.
    var renderReadyEvent: MTLSharedEvent?
    var interpolationReadyEvent: MTLSharedEvent?
    var realPresentGate: MTLSharedEvent?
    var slots: [Slot] = []
    var acceptingFrames = false
    var shuttingDown = false
    var schedulerExited = false
    var productionPacingExited = false
    var pendingRealFrames = 0
    var pendingPacingWorks = 0
    var resetEpoch: UInt64 = 0
    var textureAllocationCount = 0
    var nextTicket: UInt64 = 1
    var nextRenderReadyEventValue: UInt64 = 1
    var nextInterpolationReadyEventValue: UInt64 = 1
    var nextRealPresentGateValue: UInt64 = 1
    var tickets: [UInt64: Ticket] = [:]
    var pendingUiCompositeWork: UiCompositeWork?
    var sharedUiCompositeEncodes = 0
    var presentationHeadroom: Float = 1.0
    var historyState: HistoryState = .primingFirst
    var previousEncodedSlot: Int?
    var primedPreviousSlot: Int?
    var nextHistorySlot = 0
    // Production history never aliases the stage-6 validation-only history.
    // It owns the last real frame until a following real frame has finished
    // presentation, so the interpolator can never read a texture reused by a
    // still-visible frame.
    var productionHistorySlot: Int?
    /** Exact newest source submitted to MetalFX, distinct from newest accepted real. */
    var productionLastEncodedSource: AcceptedProductionSource?
    var lastAcceptedProductionSource: AcceptedProductionSource?
    /** One isolated 50-100 ms source gap is recoverable; a repeated gap is a slow stream. */
    var productionTimingGapPending = false
    /** One bounded FI admission skip may break image history without invalidating source cadence. */
    var productionBackpressureGapPending = false
    var activeProductionFiJobs = 0
    /** Exactly one G/R pair may own the presentation queue's pacing gate. */
    var activePresentationTicket: UInt64?
    /** Committed presentation composites may outlive a fail-open ticket. */
    var activePresentationCommandBuffers = 0
    var fiReaderLeases: [Int] = []
    var orphanedFiJobs: [UInt64: (predecessor: Int, current: Int)] = [:]
    /// A frame presented by the normal renderer, or a generated member that
    /// missed its slot, breaks adjacency with coordinator-owned history.  The
    /// next production ticket must re-prime instead of interpolating across it.
    var productionNeedsReprime = false
    /// MetalFX keeps private temporal state beyond our texture slots.  Any
    /// visible real-frame discontinuity must reset it on the next FI encode.
    var productionInterpolatorNeedsReset = true
    var productionOnGlassHealth = ProductionOnGlassHealthGate()
    /** Session-local generated drawables confirmed by their presented handler. */
    var productionPresentedGeneratedCount: UInt64 = 0
    /** Throttles diagnostics for completions from a superseded FI history epoch. */
    var staleProductionOnGlassEpochCount: UInt64 = 0
    var reasonCounters = ReasonCounters()
    var nextPresentationID: UInt64 = 1
    var lastPresentationID: UInt64 = 0
    var pacingWork: PacingWork?
    var productionPacingWork: ProductionPacingWork?
    var productionMidpointSignal: ProductionMidpointSignal?
    // Under state: at most 128 detailed receipts, 16 per fixed one-second window.
    var presentationTraceReceiptCount = 0
    var presentationTraceWindowCount = 0
    var presentationTraceWindowStartNs: UInt64 = 0
    var presentationTraceLimitReported = false
    var presentationTracePairedSampleReported = false
    let presentationTraceContextNs = MetallumFrameInterpolationCoordinator.presentationTraceEnabled
        ? MetallumMonotonicClock.nowNanoseconds() : 0
    var pacingRecords: [PacingRecord] = []
    var droppedGeneratedLate = 0
    var maximumPacingHistogramBuckets = 0
    var priorMaximumDrawableCount = 0
    var priorFramebufferOnly: Bool?
    // Keep potentially unavailable MetalFX objects erased at the macOS 14
    // coordinator boundary.  They are conditionally cast only inside a
    // macOS-26 availability region.
    var temporalScaler: AnyObject?
    var interpolator: AnyObject?
    var finalSpatialScaler: MTLFXSpatialScaler?
    var gpuTimingCapturePool: MetallumGpuTimingCapturePool?

    init?(
        key: Key,
        device: MTLDevice,
        layer: CAMetalLayer,
        configureMetalFX: Bool = true
    ) {
        guard key.deviceID == ObjectIdentifier(device), key.layerID == ObjectIdentifier(layer) else {
            return nil
        }
        self.key = key
        self.device = device
        self.layer = layer

        guard let renderQueue = device.makeCommandQueue(),
              let presentationQueue = device.makeCommandQueue(),
              let completionEvent = device.makeSharedEvent(),
              let renderReadyEvent = device.makeSharedEvent(),
              let interpolationReadyEvent = device.makeSharedEvent(),
              let realPresentGate = device.makeSharedEvent() else {
            return nil
        }
        renderQueue.label = "Metallum FI render queue (stage 4)"
        presentationQueue.label = "Metallum FI present queue (stage 4)"
        self.renderQueue = renderQueue
        self.presentationQueue = presentationQueue
        self.completionEvent = completionEvent
        self.renderReadyEvent = renderReadyEvent
        self.interpolationReadyEvent = interpolationReadyEvent
        self.realPresentGate = realPresentGate
        self.gpuTimingCapturePool = MetallumGpuTimingCapturePool(device: device)

        // Active interpolation needs a generated and a real drawable while a
        // previously presented surface may still be retained by CoreAnimation.
        // The coordinator is the only owner allowed to change this setting;
        // release restores the layer's previous pool size.
        priorMaximumDrawableCount = layer.maximumDrawableCount
        layer.maximumDrawableCount = 3
        if runtimeImageProbe.isEnabled {
            priorFramebufferOnly = layer.framebufferOnly
            // CAMetalLayer's production drawable is framebuffer-only.  The
            // opt-in diagnostic needs a GPU blit from the exact composed
            // drawable; keep this readback-only change scoped to the probe.
            layer.framebufferOnly = false
        }

        // This is intentionally an optional preflight.  The coordinator must
        // remain a real-only owner on macOS < 26, unsupported devices, and a
        // nil MetalFX factory result.  No user-facing path can activate this
        // workspace before stage 9.
        if configureMetalFX {
            configureInterpolator()
        }

        if key.isDrawableSized {
            guard allocateTextureRings(device: device) else {
                layer.maximumDrawableCount = priorMaximumDrawableCount
                if let priorFramebufferOnly {
                    layer.framebufferOnly = priorFramebufferOnly
                    self.priorFramebufferOnly = nil
                }
                self.renderQueue = nil
                self.presentationQueue = nil
                self.completionEvent = nil
                self.renderReadyEvent = nil
                self.interpolationReadyEvent = nil
                self.realPresentGate = nil
                return nil
            }
            acceptingFrames = true
        }

        schedulerThread.name = "Metallum Extended ProMotion scheduler"
        schedulerThread.qualityOfService = .userInteractive
        productionPacingThread.name = "Metallum FI midpoint pacing"
        productionPacingThread.qualityOfService = .userInteractive
        schedulerThread.start()
        productionPacingThread.start()
        // Thread.start() is asynchronous; neither worker needs to be running
        // before the coordinator can accept work because its semaphore keeps
        // the first wake pending. Avoid a failable-start path that could let a
        // late weak-self worker race coordinator deinitialization.
        MetallumFrameInterpolationPresentationRegistry.shared.install(self, layer: layer)
    }

    /**
     * Builds the fixed-Temporal Metal 3 effect pair used by the stage-6
     * workspace validation.  Factory failure is expected capability evidence,
     * so it never prevents the real-only coordinator from being created.
     */
    private func configureInterpolator() {
        guard key.isDrawableSized else { return }
        guard #available(macOS 26.0, *) else { return }
        let inputWidth = key.inputWidth
        let inputHeight = key.inputHeight
        guard MTLFXFrameInterpolatorDescriptor.supportsDevice(device) else { return }
        let descriptor = MTLFXFrameInterpolatorDescriptor()
        descriptor.colorTextureFormat = key.pixelFormat
        descriptor.outputTextureFormat = key.pixelFormat
        descriptor.depthTextureFormat = .depth32Float
        descriptor.motionTextureFormat = .rg16Float
        descriptor.inputWidth = inputWidth
        descriptor.inputHeight = inputHeight
        descriptor.outputWidth = key.worldWidth
        descriptor.outputHeight = key.worldHeight
        if key.usesStandaloneInterpolation {
            // Frame Interpolation is a standalone effect for Spatial. Do not
            // cast or attach MTLFXSpatialScaler: it does not implement the
            // FrameInterpolatableScaler protocol.
            descriptor.scaler = nil
            if inputWidth != key.width || inputHeight != key.height {
                guard MTLFXSpatialScalerDescriptor.supportsDevice(device) else { return }
                let spatialDescriptor = MTLFXSpatialScalerDescriptor()
                spatialDescriptor.inputWidth = inputWidth
                spatialDescriptor.inputHeight = inputHeight
                spatialDescriptor.outputWidth = key.width
                spatialDescriptor.outputHeight = key.height
                spatialDescriptor.colorTextureFormat = key.pixelFormat
                spatialDescriptor.outputTextureFormat = key.pixelFormat
                spatialDescriptor.colorProcessingMode = key.pixelFormat == .rgba16Float
                    ? .hdr : .perceptual
                guard let scaler = spatialDescriptor.makeSpatialScaler(device: device) else { return }
                finalSpatialScaler = scaler
            }
        } else {
            // Link to the same scaler that produced the current real frame.
            guard let scaler = temporalScalerForFrameInterpolation(
                device: device,
                sourcePixelFormat: key.pixelFormat,
                inputWidth: inputWidth,
                inputHeight: inputHeight,
                outputWidth: key.width,
                outputHeight: key.height,
                usesDynamicInputContent: key.usesDynamicTemporalInputs
            ) as? MTLFXTemporalScaler else { return }
            descriptor.scaler = scaler
            temporalScaler = scaler
        }
        guard let created = descriptor.makeFrameInterpolator(device: device) else { return }
        interpolator = created
    }

    deinit {
        // Public release drains and joins before the retained native object is
        // released.  This catches an ABI owner that bypassed that contract.
        precondition(
            schedulerExited && productionPacingExited,
            "FI coordinator released without joining its presentation workers"
        )
    }

    private func allocateTextureRings(device: MTLDevice) -> Bool {
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: key.pixelFormat,
            width: key.worldWidth,
            height: key.worldHeight,
            mipmapped: false
        )
        descriptor.storageMode = .private
        // MetalFX reports its concrete requirements after construction.  The
        // fixed ring is allocated once, with the union of producer/composite
        // and effect usage bits; no texture is created per accepted frame.
        descriptor.usage = [.shaderRead, .shaderWrite, .renderTarget]
        let generatedDescriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: key.pixelFormat,
            width: key.worldWidth,
            height: key.worldHeight,
            mipmapped: false
        )
        generatedDescriptor.storageMode = .private
        generatedDescriptor.usage = [.shaderRead, .shaderWrite, .renderTarget]
        let uiDescriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: .rgba8Unorm,
            width: key.drawableWidth,
            height: key.drawableHeight,
            mipmapped: false
        )
        uiDescriptor.storageMode = .private
        uiDescriptor.usage = [.shaderRead, .renderTarget]
        var depthDescriptor: MTLTextureDescriptor?
        var motionDescriptor: MTLTextureDescriptor?
        if #available(macOS 26.0, *) {
            let appleInterpolator = interpolator as? MTLFXFrameInterpolator
            if let appleInterpolator {
                descriptor.usage.formUnion(appleInterpolator.colorTextureUsage)
                generatedDescriptor.usage.formUnion(appleInterpolator.outputTextureUsage)
            }
            if !key.usesDynamicTemporalInputs && appleInterpolator != nil {
                let inputWidth = key.inputWidth
                let inputHeight = key.inputHeight
                depthDescriptor = MTLTextureDescriptor.texture2DDescriptor(
                    pixelFormat: .depth32Float,
                    width: inputWidth,
                    height: inputHeight,
                    mipmapped: false
                )
                depthDescriptor?.storageMode = .private
                depthDescriptor?.usage = MTLTextureUsage.renderTarget.union(appleInterpolator?.depthTextureUsage ?? .shaderRead)
                motionDescriptor = MTLTextureDescriptor.texture2DDescriptor(
                    pixelFormat: .rg16Float,
                    width: inputWidth,
                    height: inputHeight,
                    mipmapped: false
                )
                motionDescriptor?.storageMode = .private
                motionDescriptor?.usage = MTLTextureUsage.renderTarget.union(appleInterpolator?.motionTextureUsage ?? .shaderRead)
            }
        }
        if let finalSpatialScaler {
            descriptor.usage.formUnion(finalSpatialScaler.colorTextureUsage)
            generatedDescriptor.usage.formUnion(finalSpatialScaler.colorTextureUsage)
        }
        var finalSpatialOutputDescriptor: MTLTextureDescriptor?
        if let finalSpatialScaler {
            let outputDescriptor = MTLTextureDescriptor.texture2DDescriptor(
                pixelFormat: key.pixelFormat,
                width: key.width,
                height: key.height,
                mipmapped: false
            )
            outputDescriptor.storageMode = .private
            outputDescriptor.usage = finalSpatialScaler.outputTextureUsage
                .union([.shaderRead, .renderTarget])
            finalSpatialOutputDescriptor = outputDescriptor
        }

        var allocated: [Slot] = []
        allocated.reserveCapacity(Self.ringSize)
        for index in 0..<Self.ringSize {
            guard let realColor = device.makeTexture(descriptor: descriptor),
                  let generatedColor = device.makeTexture(descriptor: generatedDescriptor),
                  let sdrUi = device.makeTexture(descriptor: uiDescriptor),
                  // Exactly one reusable GPU fence belongs to each fixed ring
                  // slot.  It is allocated with the textures, never per frame.
                  let reuseFence = device.makeSharedEvent() else {
                return false
            }
            let finalSpatialOutput: MTLTexture?
            if let finalSpatialOutputDescriptor {
                guard let output = device.makeTexture(descriptor: finalSpatialOutputDescriptor) else {
                    return false
                }
                output.label = "Metallum FI final Spatial output \(index)"
                finalSpatialOutput = output
            } else {
                finalSpatialOutput = nil
            }
            let depth: MTLTexture?
            if let depthDescriptor {
                guard let allocatedDepth = device.makeTexture(descriptor: depthDescriptor) else { return false }
                depth = allocatedDepth
            } else {
                depth = nil
            }
            let motion: MTLTexture?
            if let motionDescriptor {
                guard let allocatedMotion = device.makeTexture(descriptor: motionDescriptor) else { return false }
                motion = allocatedMotion
            } else {
                motion = nil
            }
            realColor.label = "Metallum FI real color \(index)"
            generatedColor.label = "Metallum FI generated color \(index)"
            sdrUi.label = "Metallum FI SDR UI \(index)"
            reuseFence.label = "Metallum FI slot reuse fence \(index)"
            allocated.append(Slot(
                realColor: realColor,
                generatedColor: generatedColor,
                finalSpatialOutput: finalSpatialOutput,
                depth: depth,
                motion: motion,
                sdrUi: sdrUi,
                reuseFence: reuseFence,
                state: .free,
                ownerTicket: nil,
                ownershipEpoch: 0,
                productionSource: nil,
                productionEpoch: 0,
                reusableFenceValue: 0,
                nextFenceSignalValue: 1
            ))
        }
        guard let realOnlyWorld = device.makeTexture(descriptor: descriptor),
              let realOnlyUI = device.makeTexture(descriptor: uiDescriptor),
              let realOnlyFence = device.makeSharedEvent() else { return false }
        let realOnlySpatialOutput = key.usesSpatialInputs
            ? finalSpatialOutputDescriptor.flatMap { device.makeTexture(descriptor: $0) } : nil
        guard !key.usesSpatialInputs || finalSpatialOutputDescriptor == nil || realOnlySpatialOutput != nil
        else { return false }
        realOnlyWorld.label = "Metallum FI ordered real-only world"
        realOnlyUI.label = "Metallum FI ordered real-only UI"
        realOnlyFence.label = "Metallum FI ordered real-only reuse fence"
        allocated.append(Slot(
            realColor: realOnlyWorld, generatedColor: nil,
            finalSpatialOutput: realOnlySpatialOutput, depth: nil, motion: nil,
            sdrUi: realOnlyUI, reuseFence: realOnlyFence, state: .free, ownerTicket: nil,
            ownershipEpoch: 0, productionSource: nil, productionEpoch: 0,
            reusableFenceValue: 0, nextFenceSignalValue: 1
        ))
        slots = allocated
        fiReaderLeases = Array(repeating: 0, count: allocated.count)
        // Each production slot owns only world history (2) and one SDR UI
        // texture.  The validation harness creates its two offscreen composite
        // targets lazily, so production does not retain unused display-sized
        // HDR textures merely to exercise the validation path.
        textureAllocationCount = Self.ringSize * (finalSpatialScaler == nil ? 3 : 4)
            + (realOnlySpatialOutput == nil ? 2 : 3)
        return true
    }
}
