import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

final class MetallumSpatialWorkspace {
    let sourcePixelFormat: MTLPixelFormat
    let inputWidth: Int
    let inputHeight: Int
    let outputWidth: Int
    let outputHeight: Int
    let inputPixelFormat: MTLPixelFormat
    let outputPixelFormat: MTLPixelFormat
    let colorProcessingMode: MTLFXSpatialScalerColorProcessingMode
    let convertsLinearToPerceptual: Bool
    let scaler: MTLFXSpatialScaler
    let perceptualInput: MTLTexture?
    var output: MTLTexture?
    weak var outputCommandBuffer: MTLCommandBuffer?
    let usesDirectOutput: Bool
    var preparedUiSeed: MetallumPreparedHdrUiSeed?

    init(
        sourcePixelFormat: MTLPixelFormat,
        inputWidth: Int,
        inputHeight: Int,
        outputWidth: Int,
        outputHeight: Int,
        inputPixelFormat: MTLPixelFormat,
        outputPixelFormat: MTLPixelFormat,
        colorProcessingMode: MTLFXSpatialScalerColorProcessingMode,
        convertsLinearToPerceptual: Bool,
        scaler: MTLFXSpatialScaler,
        perceptualInput: MTLTexture?,
        output: MTLTexture?,
        usesDirectOutput: Bool
    ) {
        self.sourcePixelFormat = sourcePixelFormat
        self.inputWidth = inputWidth
        self.inputHeight = inputHeight
        self.outputWidth = outputWidth
        self.outputHeight = outputHeight
        self.inputPixelFormat = inputPixelFormat
        self.outputPixelFormat = outputPixelFormat
        self.colorProcessingMode = colorProcessingMode
        self.convertsLinearToPerceptual = convertsLinearToPerceptual
        self.scaler = scaler
        self.perceptualInput = perceptualInput
        self.output = output
        self.outputCommandBuffer = nil
        self.usesDirectOutput = usesDirectOutput
        self.preparedUiSeed = nil
    }
}

/** Emits only bounded, environment-gated presenter anomalies. */
final class MetallumPresentDiagnosticBudget: @unchecked Sendable {
    static let enabled = ProcessInfo.processInfo.environment["METALLUM_PRESENT_FRESHNESS_DIAGNOSTIC"] == "1"
    static let shared = MetallumPresentDiagnosticBudget()
    private let lock = NSLock()
    private var total = 0
    private var perAnomaly: [String: Int] = [:]

    func emit(_ anomaly: String, fields: String) {
        guard Self.enabled else { return }
        lock.lock()
        defer { lock.unlock() }
        let anomalyCount = perAnomaly[anomaly, default: 0]
        guard anomalyCount < 8, total < 32 else { return }
        perAnomaly[anomaly] = anomalyCount + 1
        total += 1
        NSLog("[metallum] PRESENT_FRESHNESS anomaly=%@ %@", anomaly, fields)
    }
}

func emitStaleSpatialFallbackReceipt(
    commandBuffer: MTLCommandBuffer,
    targetTexture: MTLTexture,
    sourceTexture: MTLTexture,
    sceneTexture: MTLTexture?,
    outputMode: Int32,
    sourceEncoding: Int32,
    materialGenerationActive: Int32,
    branch: String
) {
    guard MetallumPresentDiagnosticBudget.enabled else { return }
    let commandBufferAddress = objectAddress(commandBuffer)
    guard let workspace = NativeState.spatialWorkspaces[objectAddress(commandBuffer.device)],
          let encodedCommandBuffer = workspace.outputCommandBuffer,
          let output = workspace.output,
          objectAddress(encodedCommandBuffer) != commandBufferAddress,
          objectAddress(output) == objectAddress(targetTexture) else {
        return
    }
    let sceneExtent = sceneTexture.map { "\($0.width)x\($0.height)" } ?? "none"
    let encodedCommandBufferText = String(objectAddress(encodedCommandBuffer))
    let fields = "cb=\(commandBufferAddress) encode_cb=\(encodedCommandBufferText) output=\(objectAddress(output)) target=\(objectAddress(targetTexture)) branch=\(branch) mode=\(outputMode) source_encoding=\(sourceEncoding) material_hdr=\(materialGenerationActive) source=\(sourceTexture.width)x\(sourceTexture.height) scene=\(sceneExtent) target_extent=\(targetTexture.width)x\(targetTexture.height)"
    MetallumPresentDiagnosticBudget.shared.emit("stale-spatial-target-fallback", fields: fields)
}

final class MetallumTemporalWorkspace {
    let sourcePixelFormat: MTLPixelFormat
    let inputWidth: Int
    let inputHeight: Int
    let outputWidth: Int
    let outputHeight: Int
    let scaler: MTLFXTemporalScaler
    /// Fixed-size color input for MetalFX's built-in dynamic-resolution path.
    /// Fixed-preset workspaces leave this nil and bind the world texture directly.
    let dynamicColorInput: MTLTexture?
    var firstPersonInputs: (motion: MTLTexture, reactive: MTLTexture)?
    let output: MTLTexture
    weak var outputCommandBuffer: MTLCommandBuffer?
    var preparedUiSeed: MetallumPreparedHdrUiSeed?
    var lastUseToken: UInt64

    init(
        sourcePixelFormat: MTLPixelFormat,
        inputWidth: Int,
        inputHeight: Int,
        outputWidth: Int,
        outputHeight: Int,
        scaler: MTLFXTemporalScaler,
        dynamicColorInput: MTLTexture?,
        output: MTLTexture
    ) {
        self.sourcePixelFormat = sourcePixelFormat
        self.inputWidth = inputWidth
        self.inputHeight = inputHeight
        self.outputWidth = outputWidth
        self.outputHeight = outputHeight
        self.scaler = scaler
        self.dynamicColorInput = dynamicColorInput
        self.output = output
        self.outputCommandBuffer = nil
        self.preparedUiSeed = nil
        self.lastUseToken = 0
    }
}

/// Keeps one previous world-depth image for temporal disocclusion rejection.
/// The image stays entirely GPU-private.  Histories are keyed by physical
/// extent so a DRS generation change never forces a fresh render-thread
/// allocation when an extent is revisited.
final class MetallumTemporalDepthHistory {
    let width: Int
    let height: Int
    let texture: MTLTexture
    var isValid: Bool
    var jitter: SIMD2<Float>
    var activeExtent: SIMD2<Float>
    var frameId: UInt64?
    var lastUseToken: UInt64

    init(width: Int, height: Int, texture: MTLTexture) {
        self.width = width
        self.height = height
        self.texture = texture
        self.isValid = false
        self.jitter = .zero
        self.activeExtent = SIMD2(Float(width), Float(height))
        self.frameId = nil
        self.lastUseToken = 0
    }
}

/// Dynamic Temporal inputs need a display-sized depth texture because the
/// Java motion/reactive ring is likewise kept at one fixed physical extent.
/// Each frame copies only the current low-resolution content rectangle into
/// this texture; MetalFX receives the same rectangle through inputContent*.
final class MetallumTemporalInputDepth {
    let width: Int
    let height: Int
    let texture: MTLTexture
    var lastUseToken: UInt64

    init(width: Int, height: Int, texture: MTLTexture) {
        self.width = width
        self.height = height
        self.texture = texture
        self.lastUseToken = 0
    }
}
