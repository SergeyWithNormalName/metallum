import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

struct MetallumPresentUniforms {
    var mode: UInt32
    var sourceEncoding: UInt32
    var diagnosticPattern: UInt32
    var currentHeadroom: Float
    var hdrStrength: Float
    var bloomStrength: Float
    var sceneAvailable: UInt32
    var uiAvailable: UInt32
    var semanticAvailable: UInt32
}

struct MetallumHdrExtractUniforms {
    var sourceEncoding: UInt32
    var semanticAvailable: UInt32
    var sourceSize: SIMD2<UInt32>
    var histogramEnabled: UInt32
    var _padding0: UInt32
}

struct MetallumHdrUiBackdropUniforms {
    var sourceEncoding: UInt32
}

struct MetallumMenuBlurUniforms {
    var blurDirection: SIMD2<Float>
    var radius: Float
    var currentHeadroom: Float
}

struct MetallumHdrUiBackdropPipelineKey: Hashable {
    let depthFormat: UInt
    let stencilFormat: UInt
}

struct MetallumHdrUiCompareUniforms {
    var sourceEncoding: UInt32
    var seededUiAvailable: UInt32
    var scaleScene: UInt32
    var _padding0: UInt32
}

struct MetallumHdrHistogramReduceUniforms {
    var currentHeadroom: Float
    var deltaTime: Float
    var forceReset: UInt32
    var _padding0: UInt32
}

struct MetallumColorGradingUniforms {
    var tonemapOperator: UInt32
    var exposureEv: Float
    var autoExposureEnabled: UInt32
    var autoExposureMinEv: Float

    var autoExposureMaxEv: Float
    var autoExposureSpeed: Float
    var contrast: Float
    var saturation: Float

    var vibrance: Float
    var whiteBalanceTemp: Float
    var whiteBalanceTint: Float
    var vignetteStrength: Float

    var lutStrength: Float
    var lutSize: Float
    var _padding0: Float
    var _padding1: Float

    var lutDomainMin: SIMD4<Float>
    var lutDomainMax: SIMD4<Float>

    static let defaults = MetallumColorGradingUniforms(
        tonemapOperator: 0,
        exposureEv: 0.0,
        autoExposureEnabled: 0,
        autoExposureMinEv: -2.0,
        autoExposureMaxEv: 2.0,
        autoExposureSpeed: 2.5,
        contrast: 1.0,
        saturation: 1.0,
        vibrance: 0.0,
        whiteBalanceTemp: 0.0,
        whiteBalanceTint: 0.0,
        vignetteStrength: 0.0,
        lutStrength: 1.0,
        lutSize: 2.0,
        _padding0: 0.0,
        _padding1: 0.0,
        lutDomainMin: SIMD4<Float>(0.0, 0.0, 0.0, 0.0),
        lutDomainMax: SIMD4<Float>(1.0, 1.0, 1.0, 0.0)
    )
}

struct MetallumAutoExposureUniforms {
    var enabled: UInt32
    var minEv: Float
    var maxEv: Float
    var speed: Float
    var deltaTime: Float
    var forceReset: UInt32
    var _padding0: UInt32 = 0
    var _padding1: UInt32 = 0
}

struct MetallumCachedLutEntry {
    let texture: MTLTexture
    let size: UInt32
    let domainMin: SIMD3<Float>
    let domainMax: SIMD3<Float>
}

final class MetallumPostProcessDeviceState {
    var uniforms: MetallumColorGradingUniforms = .defaults
    let autoExposureBuffer: MTLBuffer
    let autoExposurePipeline: MTLComputePipelineState?
    let identityLutTexture: MTLTexture
    let lutSampler: MTLSamplerState
    var activeLutKey: UInt64 = 0
    var activeLutTexture: MTLTexture
    var lutCache: [UInt64: MetallumCachedLutEntry] = [:]
    var lutOrder: [UInt64] = []

    init(
        autoExposureBuffer: MTLBuffer,
        autoExposurePipeline: MTLComputePipelineState?,
        identityLutTexture: MTLTexture,
        lutSampler: MTLSamplerState
    ) {
        self.autoExposureBuffer = autoExposureBuffer
        self.autoExposurePipeline = autoExposurePipeline
        self.identityLutTexture = identityLutTexture
        self.lutSampler = lutSampler
        self.activeLutTexture = identityLutTexture
    }
}

struct MetallumHdrAdaptiveState {
    var breakpoint: Float
    var inferredPeak: Float
    var medianLog2: Float
    var p90Log2: Float
    var p99Log2: Float
    var brightCoverage: Float
    var currentHeadroom: Float
    var valid: UInt32
}

final class MetallumHdrPipelines {
    let extract: MTLRenderPipelineState
    let histogramReduce: MTLComputePipelineState
    let blur: MTLComputePipelineState
    let uiCompare: MTLRenderPipelineState
    let uiDilate: MTLRenderPipelineState

    init(
        extract: MTLRenderPipelineState,
        histogramReduce: MTLComputePipelineState,
        blur: MTLComputePipelineState,
        uiCompare: MTLRenderPipelineState,
        uiDilate: MTLRenderPipelineState
    ) {
        self.extract = extract
        self.histogramReduce = histogramReduce
        self.blur = blur
        self.uiCompare = uiCompare
        self.uiDilate = uiDilate
    }
}

final class MetallumActualHdrPipelines {
    let extract: MTLRenderPipelineState
    let exposureReduce: MTLComputePipelineState
    let blur: MTLComputePipelineState
    let uiCompare: MTLRenderPipelineState
    let uiDilate: MTLRenderPipelineState

    init(
        extract: MTLRenderPipelineState,
        exposureReduce: MTLComputePipelineState,
        blur: MTLComputePipelineState,
        uiCompare: MTLRenderPipelineState,
        uiDilate: MTLRenderPipelineState
    ) {
        self.extract = extract
        self.exposureReduce = exposureReduce
        self.blur = blur
        self.uiCompare = uiCompare
        self.uiDilate = uiDilate
    }
}

final class MetallumUiBackdropPipelines {
    let standard: MTLRenderPipelineState
    let vertexFunction: MTLFunction
    let fragmentFunction: MTLFunction
    var attachmentVariants: [MetallumHdrUiBackdropPipelineKey: MTLRenderPipelineState] = [:]

    init(
        standard: MTLRenderPipelineState,
        vertexFunction: MTLFunction,
        fragmentFunction: MTLFunction
    ) {
        self.standard = standard
        self.vertexFunction = vertexFunction
        self.fragmentFunction = fragmentFunction
    }
}

final class MetallumMenuBlurPipelines {
    let compose: MTLRenderPipelineState
    let blur: MTLRenderPipelineState
    let resolve: MTLRenderPipelineState

    init(
        compose: MTLRenderPipelineState,
        blur: MTLRenderPipelineState,
        resolve: MTLRenderPipelineState
    ) {
        self.compose = compose
        self.blur = blur
        self.resolve = resolve
    }
}

/// Display-sized intermediates for the coherent menu blur.
///
/// This intentionally is not part of `MetallumHdrWorkspace`: a Temporal
/// frame has a render-resolution HDR workspace but a display-resolution
/// MetalFX output. The menu blur always operates on the latter.
final class MetallumMenuBlurWorkspace {
    var first: MTLTexture?
    var second: MTLTexture?
    weak var resolvedCommandBuffer: MTLCommandBuffer?
    var resolvedSourceAddress: UInt = 0
    var resolvedWorld: MTLTexture?

    init() {
        self.first = nil
        self.second = nil
    }
}

final class MetallumHdrWorkspace {
    let renderContractMode: UInt32
    let sourceWidth: Int
    let sourceHeight: Int
    var displayWidth: Int
    var displayHeight: Int
    let emission: MTLTexture
    let bloom: MTLTexture
    var worldComposite: MTLTexture?
    weak var worldCompositeCommandBuffer: MTLCommandBuffer?
    var displayWorldComposite: MTLTexture?
    var uiMaskA: MTLTexture?
    var uiMaskB: MTLTexture?
    let histogram: MTLBuffer
    let adaptiveState: MTLBuffer
    var lastHistogramUptime: TimeInterval?
    var histogramNeedsInitialization: Bool

    init(
        renderContractMode: UInt32,
        sourceWidth: Int,
        sourceHeight: Int,
        displayWidth: Int,
        displayHeight: Int,
        emission: MTLTexture,
        bloom: MTLTexture,
        histogram: MTLBuffer,
        adaptiveState: MTLBuffer
    ) {
        self.renderContractMode = renderContractMode
        self.sourceWidth = sourceWidth
        self.sourceHeight = sourceHeight
        self.displayWidth = displayWidth
        self.displayHeight = displayHeight
        self.emission = emission
        self.bloom = bloom
        self.worldComposite = nil
        self.worldCompositeCommandBuffer = nil
        self.uiMaskA = nil
        self.uiMaskB = nil
        self.histogram = histogram
        self.adaptiveState = adaptiveState
        self.lastHistogramUptime = nil
        self.histogramNeedsInitialization = true
    }
}

/// Device-owned actual-HDR exposure history.  Unlike bloom, histogram and UI
/// textures, this scalar state has no source-extent dependency and remains
/// valid when a compatible renderer generation recreates those textures.
final class MetallumActualHdrAdaptiveHistory {
    let adaptiveState: MTLBuffer
    var lastHistogramUptime: TimeInterval?

    init(adaptiveState: MTLBuffer) {
        self.adaptiveState = adaptiveState
        self.lastHistogramUptime = nil
    }
}

/// Display-sized world intermediate used when a title/menu frame has UI but
/// no scene input. This deliberately stays separate from `MetallumHdrWorkspace`:
/// UI-only frames must not allocate HDR bloom, histogram, or exposure state.
final class MetallumUiOnlyWorldTexture {
    let width: Int
    let height: Int
    let texture: MTLTexture

    init(width: Int, height: Int, texture: MTLTexture) {
        self.width = width
        self.height = height
        self.texture = texture
    }
}

struct MetallumPreparedHdrUiSeed {
    weak var commandBuffer: MTLCommandBuffer?
    let sourceTextureAddress: UInt
    let destinationTextureAddress: UInt
    let sourceWidth: Int
    let sourceHeight: Int
    let outputWidth: Int
    let outputHeight: Int
    let output: MTLTexture
}

struct MetallumHdrOutputs {
    let emission: MTLTexture
    let bloom: MTLTexture
    let uiMask: MTLTexture
    let adaptiveState: MTLBuffer
}

struct MetallumHdrWorldOutputs {
    let emission: MTLTexture
    let bloom: MTLTexture
    let adaptiveState: MTLBuffer
}
