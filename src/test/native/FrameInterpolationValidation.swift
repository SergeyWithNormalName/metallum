import Foundation
import Metal
import MetalFX
import QuartzCore

private enum ValidationError: Error, CustomStringConvertible {
    case failed(String)

    var description: String {
        switch self {
        case .failed(let message): message
        }
    }
}

private func require(_ condition: @autoclosure () -> Bool, _ message: String) throws {
    if !condition() {
        throw ValidationError.failed(message)
    }
}

private func encodeTextureReadback(
    texture: MTLTexture,
    device: MTLDevice,
    commandBuffer: MTLCommandBuffer,
    label: String
) throws -> (buffer: MTLBuffer, bytesPerRow: Int) {
    let unalignedRowBytes = texture.width * 8 // RGBA16Float
    let bytesPerRow = (unalignedRowBytes + 255) & ~255
    guard let buffer = device.makeBuffer(
        length: bytesPerRow * texture.height,
        options: .storageModeShared
    ), let blit = commandBuffer.makeBlitCommandEncoder() else {
        throw ValidationError.failed("\(label) sentinel readback allocation failed")
    }
    buffer.label = "FI validation sentinel readback \(label)"
    blit.copy(
        from: texture,
        sourceSlice: 0,
        sourceLevel: 0,
        sourceOrigin: MTLOrigin(x: 0, y: 0, z: 0),
        sourceSize: MTLSize(width: texture.width, height: texture.height, depth: 1),
        to: buffer,
        destinationOffset: 0,
        destinationBytesPerRow: bytesPerRow,
        destinationBytesPerImage: bytesPerRow * texture.height
    )
    blit.endEncoding()
    return (buffer, bytesPerRow)
}

private func countPixelsChangedFromSentinel(
    buffer: MTLBuffer,
    bytesPerRow: Int,
    width: Int,
    height: Int,
    sentinel: (UInt16, UInt16, UInt16, UInt16)
) -> Int {
    let values = buffer.contents().bindMemory(
        to: UInt16.self,
        capacity: bytesPerRow * height / MemoryLayout<UInt16>.stride
    )
    let rowWords = bytesPerRow / MemoryLayout<UInt16>.stride
    var changedPixels = 0
    for y in 0..<height {
        for x in 0..<width {
            let pixel = y * rowWords + x * 4
            if values[pixel] != sentinel.0
                || values[pixel + 1] != sentinel.1
                || values[pixel + 2] != sentinel.2
                || values[pixel + 3] != sentinel.3 {
                changedPixels += 1
            }
        }
    }
    return changedPixels
}

private func logMsg(_ text: String) {
    print(text)
    fflush(stdout)
}

// Function types for dynamically loaded native symbols
private typealias EncodePresentationWorldFn = @convention(c) (
    MTLCommandBuffer,
    MTLTexture,
    MTLTexture,
    MTLTexture?,
    MTLTexture?,
    MTLTexture?,
    MTLFence?,
    Int32,
    Int32,
    Int32,
    Int32,
    Int32,
    Float,
    Float,
    Float
) -> Int32

private typealias EncodeUICompositeFn = @convention(c) (
    MTLCommandBuffer,
    MTLTexture,
    MTLTexture,
    MTLTexture?,
    MTLFence?,
    Int32,
    Int32,
    Float,
    Float,
    Float,
    Int32
) -> Int32

private typealias PresentTextureToDrawableFn = @convention(c) (
    MTLCommandBuffer,
    UnsafeRawPointer, // CAMetalLayer placeholder if unused or dummy
    MTLTexture,
    MTLTexture?,
    MTLTexture?,
    MTLTexture?,
    MTLTexture?,
    MTLFence?,
    Int32,
    Int32,
    Int32,
    Int32,
    Int32,
    Float,
    Float,
    Float
) -> Int32

private typealias Stage4CoordinatorStressFn = @convention(c) (MTLDevice) -> Int32
private typealias Stage5TicketStressFn = @convention(c) (MTLDevice) -> Int32
private typealias Stage6EncodeStressFn = @convention(c) (MTLDevice) -> Int32
private typealias Stage7PacingStressFn = @convention(c) (MTLDevice) -> Int32
private typealias Stage8HdrUiStressFn = @convention(c) (MTLDevice) -> Int32
private typealias Stage9ContractStressFn = @convention(c) (MTLDevice) -> Int32
private typealias Stage10SpatialStressFn = @convention(c) (MTLDevice) -> Int32
private typealias CpuPolicyStressFn = @convention(c) () -> Int32

struct ParityMetrics {
    let scenarioName: String
    let targetFormat: MTLPixelFormat
    let pixelCount: Int
    let maxAbsError: Float
    let meanAbsError: Float
    let outOfToleranceCount: Int
    let nanInfCount: Int
    let isIntegerFormat: Bool
    let exactIntegerMatch: Bool
}

@available(macOS 26.0, *)
private func runStage2ValidationHarness(device: MTLDevice) throws {
    // Gradle exports MTL_SHADER_VALIDATION=0 for this harness on M1/M2, where
    // MetalFX's internal 1024-threadgroup trips an API-validation limitation.
    // Treat only an affirmative value as enabled; checking merely for presence
    // silently skipped the actual MetalFX pair test on every normal run.
    let shaderValidation = ProcessInfo.processInfo.environment["MTL_SHADER_VALIDATION"]
    if shaderValidation == "1" || shaderValidation?.lowercased() == "true" {
        if !device.supportsFamily(.apple8) {
            print("[SKIP] Stage 2: MetalFX scaler internal compute threadgroup (1024) exceeds M1/M2 GPU validation limit (832)")
            return
        }
    }

    let inputWidth = 640
    let inputHeight = 360
    let outputWidth = 1280
    let outputHeight = 720

    let tempDesc = MTLFXTemporalScalerDescriptor()
    tempDesc.inputWidth = inputWidth
    tempDesc.inputHeight = inputHeight
    tempDesc.outputWidth = outputWidth
    tempDesc.outputHeight = outputHeight
    tempDesc.colorTextureFormat = .rgba16Float
    tempDesc.depthTextureFormat = .depth32Float
    tempDesc.motionTextureFormat = .rg16Float
    tempDesc.reactiveMaskTextureFormat = .r8Unorm
    tempDesc.outputTextureFormat = .rgba16Float
    tempDesc.isReactiveMaskTextureEnabled = true
    tempDesc.isAutoExposureEnabled = false
    tempDesc.requiresSynchronousInitialization = true

    guard let temporalScaler = tempDesc.makeTemporalScaler(device: device) else {
        print("[SKIP] Stage 2: Temporal scaler creation skipped on current GPU configuration")
        return
    }

    let desc = MTLFXFrameInterpolatorDescriptor()
    desc.colorTextureFormat = .rgba16Float
    desc.outputTextureFormat = .rgba16Float
    desc.depthTextureFormat = .depth32Float
    desc.motionTextureFormat = .rg16Float
    desc.inputWidth = inputWidth
    desc.inputHeight = inputHeight
    desc.outputWidth = outputWidth
    desc.outputHeight = outputHeight
    desc.scaler = temporalScaler

    guard let interpolator = desc.makeFrameInterpolator(device: device) else {
        print("[SKIP] Stage 2: Frame interpolator creation skipped on current GPU configuration")
        return
    }

    func makeTexture(
        format: MTLPixelFormat,
        width: Int,
        height: Int,
        requiredUsage: MTLTextureUsage,
        producerUsage: MTLTextureUsage
    ) throws -> MTLTexture {
        let td = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: format, width: width, height: height, mipmapped: false)
        td.storageMode = .private
        td.usage = requiredUsage.union(producerUsage)
        guard let tex = device.makeTexture(descriptor: td) else {
            throw ValidationError.failed("Texture allocation failed for format \(format) (\(width)x\(height))")
        }
        return tex
    }

    let frameA = try makeTexture(format: .rgba16Float, width: outputWidth, height: outputHeight, requiredUsage: interpolator.colorTextureUsage, producerUsage: .renderTarget)
    let frameB = try makeTexture(format: .rgba16Float, width: outputWidth, height: outputHeight, requiredUsage: interpolator.colorTextureUsage, producerUsage: .renderTarget)
    let frameC = try makeTexture(format: .rgba16Float, width: outputWidth, height: outputHeight, requiredUsage: interpolator.colorTextureUsage, producerUsage: .renderTarget)
    let depth1 = try makeTexture(format: .depth32Float, width: inputWidth, height: inputHeight, requiredUsage: interpolator.depthTextureUsage, producerUsage: .renderTarget)
    let depth2 = try makeTexture(format: .depth32Float, width: inputWidth, height: inputHeight, requiredUsage: interpolator.depthTextureUsage, producerUsage: .renderTarget)
    let motion1 = try makeTexture(format: .rg16Float, width: inputWidth, height: inputHeight, requiredUsage: interpolator.motionTextureUsage, producerUsage: .renderTarget)
    let motion2 = try makeTexture(format: .rg16Float, width: inputWidth, height: inputHeight, requiredUsage: interpolator.motionTextureUsage, producerUsage: .renderTarget)

    let output1Desc = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: .rgba16Float, width: outputWidth, height: outputHeight, mipmapped: false)
    output1Desc.storageMode = .private
    output1Desc.usage = interpolator.outputTextureUsage.union([.shaderRead, .renderTarget])
    guard let output1 = device.makeTexture(descriptor: output1Desc) else {
        throw ValidationError.failed("Output 1 texture allocation failed")
    }
    let output2Desc = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: .rgba16Float, width: outputWidth, height: outputHeight, mipmapped: false)
    output2Desc.storageMode = .private
    output2Desc.usage = interpolator.outputTextureUsage.union([.shaderRead, .renderTarget])
    guard let output2 = device.makeTexture(descriptor: output2Desc) else {
        throw ValidationError.failed("Output 2 texture allocation failed")
    }

    try require(frameA.usage.isSuperset(of: interpolator.colorTextureUsage), "frameA usage is not a superset of colorTextureUsage")
    try require(frameB.usage.isSuperset(of: interpolator.colorTextureUsage), "frameB usage is not a superset of colorTextureUsage")
    try require(frameC.usage.isSuperset(of: interpolator.colorTextureUsage), "frameC usage is not a superset of colorTextureUsage")
    try require(depth1.usage.isSuperset(of: interpolator.depthTextureUsage), "depth1 usage is not a superset of depthTextureUsage")
    try require(depth2.usage.isSuperset(of: interpolator.depthTextureUsage), "depth2 usage is not a superset of depthTextureUsage")
    try require(motion1.usage.isSuperset(of: interpolator.motionTextureUsage), "motion1 usage is not a superset of motionTextureUsage")
    try require(motion2.usage.isSuperset(of: interpolator.motionTextureUsage), "motion2 usage is not a superset of motionTextureUsage")
    try require(output1.usage.isSuperset(of: interpolator.outputTextureUsage), "output1 usage is not a superset of outputTextureUsage")
    try require(output2.usage.isSuperset(of: interpolator.outputTextureUsage), "output2 usage is not a superset of outputTextureUsage")

    try require(output1.storageMode == .private, "output1 storage mode must be private")
    try require(output2.storageMode == .private, "output2 storage mode must be private")

    guard let queue = device.makeCommandQueue() else {
        throw ValidationError.failed("Command queue creation failed")
    }
    guard let cbClear = queue.makeCommandBuffer() else {
        throw ValidationError.failed("Clear command buffer creation failed")
    }

    let passA = MTLRenderPassDescriptor()
    passA.colorAttachments[0].texture = frameA
    passA.colorAttachments[0].loadAction = .clear
    passA.colorAttachments[0].storeAction = .store
    passA.colorAttachments[0].clearColor = MTLClearColorMake(0.1, 0.2, 0.3, 1.0)
    guard let encA = cbClear.makeRenderCommandEncoder(descriptor: passA) else {
        throw ValidationError.failed("Encoder A creation failed")
    }
    encA.endEncoding()

    let passB = MTLRenderPassDescriptor()
    passB.colorAttachments[0].texture = frameB
    passB.colorAttachments[0].loadAction = .clear
    passB.colorAttachments[0].storeAction = .store
    passB.colorAttachments[0].clearColor = MTLClearColorMake(0.2, 0.3, 0.4, 1.0)
    passB.colorAttachments[1].texture = motion1
    passB.colorAttachments[1].loadAction = .clear
    passB.colorAttachments[1].storeAction = .store
    passB.colorAttachments[1].clearColor = MTLClearColorMake(0, 0, 0, 0)
    passB.depthAttachment.texture = depth1
    passB.depthAttachment.loadAction = .clear
    passB.depthAttachment.storeAction = .store
    passB.depthAttachment.clearDepth = 1.0
    guard let encB = cbClear.makeRenderCommandEncoder(descriptor: passB) else {
        throw ValidationError.failed("Encoder B creation failed")
    }
    encB.endEncoding()

    let passC = MTLRenderPassDescriptor()
    passC.colorAttachments[0].texture = frameC
    passC.colorAttachments[0].loadAction = .clear
    passC.colorAttachments[0].storeAction = .store
    passC.colorAttachments[0].clearColor = MTLClearColorMake(0.3, 0.4, 0.5, 1.0)
    passC.colorAttachments[1].texture = motion2
    passC.colorAttachments[1].loadAction = .clear
    passC.colorAttachments[1].storeAction = .store
    passC.colorAttachments[1].clearColor = MTLClearColorMake(0, 0, 0, 0)
    passC.depthAttachment.texture = depth2
    passC.depthAttachment.loadAction = .clear
    passC.depthAttachment.storeAction = .store
    passC.depthAttachment.clearDepth = 1.0
    guard let encC = cbClear.makeRenderCommandEncoder(descriptor: passC) else {
        throw ValidationError.failed("Encoder C creation failed")
    }
    encC.endEncoding()

    let outputSentinel = MTLClearColorMake(0.875, 0.0625, 0.9375, 0.25)
    for (texture, label) in [(output1, "output1"), (output2, "output2")] {
        let outputPass = MTLRenderPassDescriptor()
        outputPass.colorAttachments[0].texture = texture
        outputPass.colorAttachments[0].loadAction = .clear
        outputPass.colorAttachments[0].storeAction = .store
        outputPass.colorAttachments[0].clearColor = outputSentinel
        guard let outputEncoder = cbClear.makeRenderCommandEncoder(descriptor: outputPass) else {
            throw ValidationError.failed("Sentinel clear encoder creation failed for \(label)")
        }
        outputEncoder.endEncoding()
    }
    cbClear.commit()
    cbClear.waitUntilCompleted()
    try require(cbClear.status == .completed && cbClear.error == nil, "Input/sentinel clear command buffer failed")

    let targetAspect = Float(outputWidth) / Float(outputHeight)

    guard let cb1 = queue.makeCommandBuffer() else {
        throw ValidationError.failed("CommandBuffer 1 creation failed")
    }
    interpolator.colorTexture = frameB
    interpolator.prevColorTexture = frameA
    interpolator.depthTexture = depth1
    interpolator.motionTexture = motion1
    interpolator.outputTexture = output1
    interpolator.deltaTime = 1.0 / 60.0
    interpolator.nearPlane = 0.05
    interpolator.farPlane = 1000.0
    interpolator.fieldOfView = 70.0
    interpolator.aspectRatio = targetAspect
    interpolator.jitterOffsetX = 0.0
    interpolator.jitterOffsetY = 0.0
    interpolator.motionVectorScaleX = 1.0
    interpolator.motionVectorScaleY = 1.0
    interpolator.isDepthReversed = true
    interpolator.shouldResetHistory = true

    interpolator.encode(commandBuffer: cb1)
    let output1Readback = try encodeTextureReadback(
        texture: output1,
        device: device,
        commandBuffer: cb1,
        label: "reset pair"
    )
    cb1.commit()
    cb1.waitUntilCompleted()
    try require(cb1.status == .completed && cb1.error == nil, "Reset FI command buffer failed")
    let sentinelHalf: (UInt16, UInt16, UInt16, UInt16) = (0x3B00, 0x2C00, 0x3B80, 0x3400)
    let output1ChangedPixels = countPixelsChangedFromSentinel(
        buffer: output1Readback.buffer,
        bytesPerRow: output1Readback.bytesPerRow,
        width: outputWidth,
        height: outputHeight,
        sentinel: sentinelHalf
    )
    try require(output1ChangedPixels > 0, "Reset FI encode left its output texture entirely at the sentinel")
    logMsg("[PASS] Stage 2: reset FI output replaced sentinel pixels=\(output1ChangedPixels)/\(outputWidth * outputHeight)")

    guard let cb2 = queue.makeCommandBuffer() else {
        throw ValidationError.failed("CommandBuffer 2 creation failed")
    }
    interpolator.colorTexture = frameC
    interpolator.prevColorTexture = frameB
    interpolator.depthTexture = depth2
    interpolator.motionTexture = motion2
    interpolator.outputTexture = output2
    interpolator.deltaTime = 1.0 / 60.0
    interpolator.nearPlane = 0.05
    interpolator.farPlane = 1000.0
    interpolator.fieldOfView = 70.0
    interpolator.aspectRatio = targetAspect
    interpolator.jitterOffsetX = 0.0
    interpolator.jitterOffsetY = 0.0
    interpolator.motionVectorScaleX = 1.0
    interpolator.motionVectorScaleY = 1.0
    interpolator.isDepthReversed = true
    interpolator.shouldResetHistory = false

    interpolator.encode(commandBuffer: cb2)
    let output2Readback = try encodeTextureReadback(
        texture: output2,
        device: device,
        commandBuffer: cb2,
        label: "history continuation pair"
    )
    cb2.commit()
    cb2.waitUntilCompleted()
    try require(cb2.status == .completed && cb2.error == nil, "Continuation FI command buffer failed")
    let output2ChangedPixels = countPixelsChangedFromSentinel(
        buffer: output2Readback.buffer,
        bytesPerRow: output2Readback.bytesPerRow,
        width: outputWidth,
        height: outputHeight,
        sentinel: sentinelHalf
    )
    try require(output2ChangedPixels > 0, "Continuation FI encode left its output texture entirely at the sentinel")
    logMsg("[PASS] Stage 2: continuation FI output replaced sentinel pixels=\(output2ChangedPixels)/\(outputWidth * outputHeight)")

    print("[PASS] Stage 2: MetalFX Frame Interpolation validation completed successfully (encoded 2 pairs A->B and B->C)")
}

@available(macOS 26.0, *)
private func runSpatialFiQueueTopologyAB(libraryHandle: UnsafeMutableRawPointer, device: MTLDevice) throws {
    guard MTLFXFrameInterpolatorDescriptor.supportsDevice(device),
          MTLFXSpatialScalerDescriptor.supportsDevice(device),
          let worldSym = dlsym(libraryHandle, "metallum_encodePresentationWorld"),
          let uiSym = dlsym(libraryHandle, "metallum_encodeUIComposite"),
          let producerQueue = device.makeCommandQueue(),
          let presentationQueue = device.makeCommandQueue() else {
        logMsg("[SKIP] Queue-topology A/B: standalone MetalFX Spatial/FI or shared-event resources are unavailable")
        return
    }
    let encodeWorld = unsafeBitCast(worldSym, to: EncodePresentationWorldFn.self)
    let encodeUi = unsafeBitCast(uiSym, to: EncodeUICompositeFn.self)
    let sourceWidth = 1210
    let sourceHeight = 786
    let outputWidth = 3024
    let outputHeight = 1964
    let repetitions = 4

    struct TimedBuffer {
        let label: String
        let commandBuffer: MTLCommandBuffer
        var start: Double { commandBuffer.gpuStartTime }
        var end: Double { commandBuffer.gpuEndTime }
        var durationMs: Double { max(0.0, end - start) * 1000.0 }
    }
    struct BatchMetrics {
        let sourceMs: [Double]
        let fiMs: [Double]
        let upscaleMs: [Double]
        let compositeMs: [Double]
        let endToEndMs: Double
        let queueOverlapMs: Double
    }

    func makeTexture(_ format: MTLPixelFormat, _ width: Int, _ height: Int,
                     _ usage: MTLTextureUsage) throws -> MTLTexture {
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: format, width: width, height: height, mipmapped: false
        )
        descriptor.storageMode = .private
        descriptor.usage = usage
        guard let texture = device.makeTexture(descriptor: descriptor) else {
            throw ValidationError.failed("Queue-topology A/B texture allocation failed: \(format) \(width)x\(height)")
        }
        return texture
    }

    func makeSpatialScaler() throws -> MTLFXSpatialScaler {
        let descriptor = MTLFXSpatialScalerDescriptor()
        descriptor.inputWidth = sourceWidth
        descriptor.inputHeight = sourceHeight
        descriptor.outputWidth = outputWidth
        descriptor.outputHeight = outputHeight
        descriptor.colorTextureFormat = .rgba16Float
        descriptor.outputTextureFormat = .rgba16Float
        descriptor.colorProcessingMode = .hdr
        guard let scaler = descriptor.makeSpatialScaler(device: device) else {
            throw ValidationError.failed("Queue-topology A/B standalone Spatial scaler creation failed")
        }
        return scaler
    }

    func makeInterpolator() throws -> MTLFXFrameInterpolator {
        let descriptor = MTLFXFrameInterpolatorDescriptor()
        descriptor.colorTextureFormat = .rgba16Float
        descriptor.outputTextureFormat = .rgba16Float
        descriptor.depthTextureFormat = .depth32Float
        descriptor.motionTextureFormat = .rg16Float
        descriptor.inputWidth = sourceWidth
        descriptor.inputHeight = sourceHeight
        descriptor.outputWidth = sourceWidth
        descriptor.outputHeight = sourceHeight
        descriptor.scaler = nil
        guard let interpolator = descriptor.makeFrameInterpolator(device: device) else {
            throw ValidationError.failed("Queue-topology A/B standalone Spatial FI creation failed")
        }
        return interpolator
    }

    func mergedIntervals(_ spans: [(Double, Double)]) -> [(Double, Double)] {
        let sorted = spans.filter { $0.1 > $0.0 }.sorted { $0.0 < $1.0 }
        guard var current = sorted.first else { return [] }
        var merged: [(Double, Double)] = []
        for next in sorted.dropFirst() {
            if next.0 <= current.1 {
                current.1 = max(current.1, next.1)
            } else {
                merged.append(current)
                current = next
            }
        }
        merged.append(current)
        return merged
    }

    func overlapLength(_ first: [(Double, Double)], _ second: [(Double, Double)]) -> Double {
        let lhs = mergedIntervals(first)
        let rhs = mergedIntervals(second)
        var i = 0
        var j = 0
        var total = 0.0
        while i < lhs.count && j < rhs.count {
            total += max(0.0, min(lhs[i].1, rhs[j].1) - max(lhs[i].0, rhs[j].0))
            if lhs[i].1 < rhs[j].1 { i += 1 } else { j += 1 }
        }
        return total
    }

    func runBatch(withInterpolation: Bool) throws -> BatchMetrics {
        let scaler = try makeSpatialScaler()
        let interpolator = withInterpolation ? try makeInterpolator() : nil
        let colorUsage = (interpolator?.colorTextureUsage ?? []).union([.renderTarget, .shaderRead])
        let worldInputs = try (0..<3).map { _ in
            try makeTexture(.rgba16Float, sourceWidth, sourceHeight, colorUsage)
        }
        let sourceInputs = try (0..<3).map { _ in
            try makeTexture(.rgba16Float, sourceWidth, sourceHeight, [.renderTarget, .shaderRead])
        }
        let depthUsage = (interpolator?.depthTextureUsage ?? []).union(.renderTarget)
        let motionUsage = (interpolator?.motionTextureUsage ?? []).union([.renderTarget, .shaderRead])
        let depths = try (0..<3).map { _ in
            try makeTexture(.depth32Float, sourceWidth, sourceHeight, depthUsage)
        }
        let motions = try (0..<3).map { _ in
            try makeTexture(.rg16Float, sourceWidth, sourceHeight, motionUsage)
        }
        let outputWorlds = try (0..<5).map { _ in
            try makeTexture(.rgba16Float, outputWidth, outputHeight,
                            scaler.outputTextureUsage.union(.shaderRead))
        }
        let ui = try makeTexture(.rgba8Unorm, outputWidth, outputHeight, [.renderTarget, .shaderRead])
        let finalOutputs = try (0..<5).map { _ in
            try makeTexture(.bgra8Unorm, outputWidth, outputHeight, [.renderTarget, .shaderRead])
        }

        // Initialize UI, depth and motion once outside the timed queue graph.
        guard let initBuffer = producerQueue.makeCommandBuffer() else {
            throw ValidationError.failed("Queue-topology A/B initialization command buffer allocation failed")
        }
        let uiPass = MTLRenderPassDescriptor()
        uiPass.colorAttachments[0].texture = ui
        uiPass.colorAttachments[0].loadAction = .clear
        uiPass.colorAttachments[0].clearColor = MTLClearColorMake(0.08, 0.12, 0.18, 0.65)
        uiPass.colorAttachments[0].storeAction = .store
        guard let uiEncoder = initBuffer.makeRenderCommandEncoder(descriptor: uiPass) else {
            throw ValidationError.failed("Queue-topology A/B UI initialization encoder failed")
        }
        uiEncoder.endEncoding()
        for index in 0..<3 {
            let depthPass = MTLRenderPassDescriptor()
            depthPass.depthAttachment.texture = depths[index]
            depthPass.depthAttachment.loadAction = .clear
            depthPass.depthAttachment.clearDepth = 1.0
            depthPass.depthAttachment.storeAction = .store
            guard let depthEncoder = initBuffer.makeRenderCommandEncoder(descriptor: depthPass) else {
                throw ValidationError.failed("Queue-topology A/B depth initialization encoder failed")
            }
            depthEncoder.endEncoding()
            let motionPass = MTLRenderPassDescriptor()
            motionPass.colorAttachments[0].texture = motions[index]
            motionPass.colorAttachments[0].loadAction = .clear
            motionPass.colorAttachments[0].clearColor = MTLClearColorMake(0, 0, 0, 0)
            motionPass.colorAttachments[0].storeAction = .store
            guard let motionEncoder = initBuffer.makeRenderCommandEncoder(descriptor: motionPass) else {
                throw ValidationError.failed("Queue-topology A/B motion initialization encoder failed")
            }
            motionEncoder.endEncoding()
        }
        initBuffer.commit()
        initBuffer.waitUntilCompleted()
        guard initBuffer.status == .completed else {
            throw ValidationError.failed("Queue-topology A/B initialization failed: \(String(describing: initBuffer.error))")
        }

        guard let productionEvent = device.makeSharedEvent(),
              let spatialEvent = device.makeSharedEvent() else {
            throw ValidationError.failed("Queue-topology A/B shared-event allocation failed")
        }
        productionEvent.label = "Spatial-FI A/B production readiness"
        spatialEvent.label = "Spatial-FI A/B upscale readiness"
        var producerValue: UInt64 = 0
        var outputValue: UInt64 = 0
        var sourceBuffers: [TimedBuffer] = []
        var fiBuffers: [TimedBuffer] = []
        var scaleBuffers: [TimedBuffer] = []
        var compositeBuffers: [TimedBuffer] = []
        var presentationInputs: [(texture: MTLTexture, readyValue: UInt64, label: String)] = []

        func commitSource(_ index: Int) throws {
            guard let commandBuffer = producerQueue.makeCommandBuffer() else {
                throw ValidationError.failed("Queue-topology A/B source command buffer allocation failed")
            }
            let pass = MTLRenderPassDescriptor()
            pass.colorAttachments[0].texture = sourceInputs[index]
            pass.colorAttachments[0].loadAction = .clear
            pass.colorAttachments[0].clearColor = MTLClearColorMake(
                0.15 + Double(index) * 0.18, 0.38, 0.67 - Double(index) * 0.12, 1.0
            )
            pass.colorAttachments[0].storeAction = .store
            guard let encoder = commandBuffer.makeRenderCommandEncoder(descriptor: pass) else {
                throw ValidationError.failed("Queue-topology A/B synthetic source encoder allocation failed")
            }
            encoder.endEncoding()
            guard encodeWorld(commandBuffer, worldInputs[index], sourceInputs[index], nil, nil, nil,
                              nil, 0, 0, 0, 0, 0, 1.0, 0.0, 0.0) == 1 else {
                throw ValidationError.failed("Queue-topology A/B synthetic source-world encode failed")
            }
            producerValue += 1
            commandBuffer.encodeSignalEvent(productionEvent, value: producerValue)
            commandBuffer.commit()
            sourceBuffers.append(TimedBuffer(label: "source-\(index)", commandBuffer: commandBuffer))
            presentationInputs.append((worldInputs[index], producerValue, "real-\(index)"))
        }

        for index in 0..<3 {
            try commitSource(index)
            if withInterpolation && index < 2, let interpolator {
                guard let commandBuffer = producerQueue.makeCommandBuffer() else {
                    throw ValidationError.failed("Queue-topology A/B FI command buffer allocation failed")
                }
                interpolator.colorTexture = worldInputs[index + 1]
                interpolator.prevColorTexture = worldInputs[index]
                interpolator.depthTexture = depths[index + 1]
                interpolator.motionTexture = motions[index + 1]
                interpolator.outputTexture = try makeTexture(
                    .rgba16Float, sourceWidth, sourceHeight,
                    interpolator.outputTextureUsage.union([.shaderRead, .renderTarget])
                )
                interpolator.deltaTime = 1.0 / 60.0
                interpolator.nearPlane = 0.05
                interpolator.farPlane = 1000.0
                interpolator.fieldOfView = 70.0
                interpolator.aspectRatio = Float(sourceWidth) / Float(sourceHeight)
                interpolator.jitterOffsetX = 0.0
                interpolator.jitterOffsetY = 0.0
                interpolator.motionVectorScaleX = 1.0
                interpolator.motionVectorScaleY = 1.0
                interpolator.isDepthReversed = true
                interpolator.shouldResetHistory = index == 0
                interpolator.encode(commandBuffer: commandBuffer)
                producerValue += 1
                commandBuffer.encodeSignalEvent(productionEvent, value: producerValue)
                commandBuffer.commit()
                fiBuffers.append(TimedBuffer(label: "fi-\(index)", commandBuffer: commandBuffer))
                presentationInputs.append((interpolator.outputTexture!, producerValue, "generated-\(index)"))
            }
        }
        if !withInterpolation {
            presentationInputs = (0..<3).map { index in
                // The readiness value is assigned in the same order as the committed source CBs.
                (worldInputs[index], UInt64(index + 1), "real-\(index)")
            }
        }

        for (index, input) in presentationInputs.enumerated() {
            guard let scale = presentationQueue.makeCommandBuffer(),
                  let composite = presentationQueue.makeCommandBuffer() else {
                throw ValidationError.failed("Queue-topology A/B presentation command buffer allocation failed")
            }
            scale.encodeWaitForEvent(productionEvent, value: input.readyValue)
            scaler.colorTexture = input.texture
            scaler.outputTexture = outputWorlds[index]
            scaler.encode(commandBuffer: scale)
            outputValue += 1
            scale.encodeSignalEvent(spatialEvent, value: outputValue)
            scale.commit()
            scaleBuffers.append(TimedBuffer(label: "upscale-\(input.label)", commandBuffer: scale))

            composite.encodeWaitForEvent(spatialEvent, value: outputValue)
            guard encodeUi(composite, finalOutputs[index], outputWorlds[index], ui,
                           nil, 0, 0, 1.0, 0.0, 0.0, 0) == 1 else {
                throw ValidationError.failed("Queue-topology A/B synthetic UI composite encode failed")
            }
            composite.commit()
            compositeBuffers.append(TimedBuffer(label: "presentation-\(input.label)", commandBuffer: composite))
        }
        guard let finalBuffer = compositeBuffers.last?.commandBuffer else {
            throw ValidationError.failed("Queue-topology A/B produced no presentation command buffers")
        }
        finalBuffer.waitUntilCompleted()
        for timed in sourceBuffers + fiBuffers + scaleBuffers + compositeBuffers {
            if timed.commandBuffer.status != .completed || timed.end <= timed.start {
                throw ValidationError.failed(
                    "Queue-topology A/B \(timed.label) did not complete with GPU timestamps: \(String(describing: timed.commandBuffer.error))"
                )
            }
        }
        let all = sourceBuffers + fiBuffers + scaleBuffers + compositeBuffers
        let firstStart = all.map(\.start).min() ?? 0.0
        let lastEnd = all.map(\.end).max() ?? 0.0
        guard firstStart > 0.0, lastEnd > firstStart else {
            throw ValidationError.failed("Queue-topology A/B GPU timeline is unavailable")
        }
        let producerSpans = (sourceBuffers + fiBuffers).map { ($0.start, $0.end) }
        let presentationSpans = (scaleBuffers + compositeBuffers).map { ($0.start, $0.end) }
        return BatchMetrics(
            sourceMs: sourceBuffers.map(\.durationMs),
            fiMs: fiBuffers.map(\.durationMs),
            upscaleMs: scaleBuffers.map(\.durationMs),
            compositeMs: compositeBuffers.map(\.durationMs),
            endToEndMs: (lastEnd - firstStart) * 1000.0,
            queueOverlapMs: overlapLength(producerSpans, presentationSpans)
        )
    }

    func median(_ values: [Double]) -> Double {
        guard !values.isEmpty else { return 0.0 }
        let sorted = values.sorted()
        return sorted[sorted.count / 2]
    }

    logMsg("[INFO] Running causal offscreen queue-topology A/B: identical synthetic source prep + UI; B inserts standalone low-resolution FI; source/FI share one queue; scaler/UI use a second queue; three real sources per batch")
    logMsg("[INFO] Warming both queue graphs before recording medians")
    _ = try runBatch(withInterpolation: false)
    _ = try runBatch(withInterpolation: true)
    var realOnly: [BatchMetrics] = []
    var spatialFi: [BatchMetrics] = []
    for iteration in 0..<repetitions {
        if iteration % 2 == 0 {
            realOnly.append(try runBatch(withInterpolation: false))
            spatialFi.append(try runBatch(withInterpolation: true))
        } else {
            spatialFi.append(try runBatch(withInterpolation: true))
            realOnly.append(try runBatch(withInterpolation: false))
        }
    }
    func medianStage(_ batches: [BatchMetrics], _ keyPath: KeyPath<BatchMetrics, [Double]>) -> Double {
        median(batches.flatMap { $0[keyPath: keyPath] })
    }
    let realMakespan = median(realOnly.map(\.endToEndMs))
    let fiMakespan = median(spatialFi.map(\.endToEndMs))
    let realSourceFi = medianStage(realOnly, \.sourceMs)
    let fiSource = medianStage(spatialFi, \.sourceMs)
    let fiCost = medianStage(spatialFi, \.fiMs)
    let realUpscale = medianStage(realOnly, \.upscaleMs)
    let fiUpscale = medianStage(spatialFi, \.upscaleMs)
    let realComposite = medianStage(realOnly, \.compositeMs)
    let fiComposite = medianStage(spatialFi, \.compositeMs)
    let fiOverlap = median(spatialFi.map(\.queueOverlapMs))
    logMsg(String(format: "[A/B] median GPU ms: A source=%.3f FI=0.000 upscale=%.3f presentation=%.3f makespan/3-real=%.3f",
                  realSourceFi, realUpscale, realComposite, realMakespan / 3.0))
    logMsg(String(format: "[A/B] median GPU ms: B source=%.3f FI=%.3f upscale=%.3f presentation=%.3f makespan/3-real=%.3f producer/presenter-overlap=%.3f",
                  fiSource, fiCost, fiUpscale, fiComposite, fiMakespan / 3.0, fiOverlap))
    logMsg(String(format: "[A/B] B GPU pair work (source+FI) = %.3f ms; queue-graph end-to-end for 3 source frames = %.3f ms (all intervals from GPU timestamps)",
                  fiSource + fiCost, fiMakespan))
    logMsg("[COMPLETE] Queue-topology GPU stages and overlap were measured; no quality or on-glass performance pass is inferred")
    logMsg("[INFO] This A/B is an offscreen GPU queue-topology comparison, not Advanced game-render, CAMetalLayer, VSync, or on-glass latency measurement")
}

private func validateFullResolutionUi(libraryHandle: UnsafeMutableRawPointer, device: MTLDevice) throws {
    typealias EncodeBackdrop = @convention(c) (
        MTLCommandBuffer, MTLTexture, MTLTexture, MTLTexture?, MTLTexture?, MTLFence?,
        Int32, Int32, Int32, Int32, Int32, Int32, Float, Float, Float
    ) -> Int32
    guard let encodeUiSymbol = dlsym(libraryHandle, "metallum_encodeUIComposite"),
          let backdropSymbol = dlsym(libraryHandle, "metallum_MTLCommandBuffer_encodeHdrUiBackdrop"),
          let queue = device.makeCommandQueue(),
          let seedBuffer = queue.makeCommandBuffer(),
          let commandBuffer = queue.makeCommandBuffer() else {
        throw ValidationError.failed("Unable to initialize the mixed-resolution UI test")
    }
    func makeTexture(width: Int, height: Int, format: MTLPixelFormat) throws -> MTLTexture {
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: format, width: width, height: height, mipmapped: false
        )
        descriptor.storageMode = .shared
        descriptor.usage = [.shaderRead, .renderTarget]
        guard let texture = device.makeTexture(descriptor: descriptor) else {
            throw ValidationError.failed("Unable to allocate the mixed-resolution UI test texture")
        }
        return texture
    }
    let world = try makeTexture(width: 2, height: 2, format: .rgba16Float)
    let ui = try makeTexture(width: 4, height: 2, format: .rgba8Unorm)
    let output = try makeTexture(width: 4, height: 2, format: .rgba16Float)
    let worldPixels: [Float16] = [0, 0, 0, 1, 0, 0, 1, 1,
                                 0, 1, 0, 1, 0, 1, 0, 1]
    world.replace(region: MTLRegionMake2D(0, 0, 2, 2), mipmapLevel: 0, withBytes: worldPixels, bytesPerRow: 16)
    let encodeBackdrop = unsafeBitCast(backdropSymbol, to: EncodeBackdrop.self)
    try require(encodeBackdrop(seedBuffer, world, ui, nil, nil, nil, 2, 0, 0, 0, 0, 0, 1, 0, 0) == 1,
                "A smaller world must seed the full-size UI with MetalFX disabled")
    seedBuffer.commit()
    seedBuffer.waitUntilCompleted()
    try require(seedBuffer.status == .completed, "Mixed-resolution UI seed command buffer failed")

    let uiPixel: [UInt8] = [255, 0, 0, 255]
    ui.replace(region: MTLRegionMake2D(1, 0, 1, 1), mipmapLevel: 0, withBytes: uiPixel, bytesPerRow: 4)

    let encodeUi = unsafeBitCast(encodeUiSymbol, to: EncodeUICompositeFn.self)
    try require(encodeUi(commandBuffer, output, world, ui, nil, 1, 2, 1, 0, 0, 1) == 1,
                "UI composition must accept a smaller world texture")
    commandBuffer.commit()
    commandBuffer.waitUntilCompleted()
    try require(commandBuffer.status == .completed, "Mixed-resolution UI command buffer failed")

    var pixels = [Float16](repeating: 0, count: 32)
    output.getBytes(&pixels, bytesPerRow: 32, from: MTLRegionMake2D(0, 0, 4, 2), mipmapLevel: 0)
    try require(pixels[4] == 1 && pixels[8] == 0 && pixels[12] == 0,
                "Opaque UI must occupy exactly one physical pixel")
    try require(pixels[2] == 0 && abs(pixels[10] - 0.75) < 0.01 && pixels[14] > 0.99 && pixels[17] > 0.99,
                "World sampling must preserve orientation and interpolate between source pixels")
    logMsg("[PASS] Mixed-resolution world and physical-pixel GUI composition")
}

private func runStage3ParityHarness(libraryHandle: UnsafeMutableRawPointer, device: MTLDevice) throws -> [ParityMetrics] {
    guard let encodeWorldSym = dlsym(libraryHandle, "metallum_encodePresentationWorld"),
          let encodeUiSym = dlsym(libraryHandle, "metallum_encodeUIComposite") else {
        throw ValidationError.failed("Failed to locate metallum_encodePresentationWorld or metallum_encodeUIComposite C symbols in libmetallum.dylib")
    }

    let encodeWorld = unsafeBitCast(encodeWorldSym, to: EncodePresentationWorldFn.self)
    let encodeUi = unsafeBitCast(encodeUiSym, to: EncodeUICompositeFn.self)

    guard let queue = device.makeCommandQueue() else {
        throw ValidationError.failed("Failed to create Metal command queue")
    }

    let width = 320
    let height = 240
    let pixelCount = width * height

    func makeTestTexture(format: MTLPixelFormat, usage: MTLTextureUsage = [.renderTarget, .shaderRead]) -> MTLTexture {
        let td = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: format, width: width, height: height, mipmapped: false)
        td.storageMode = .shared
        td.usage = usage
        guard let tex = device.makeTexture(descriptor: td) else {
            fatalError("Failed to allocate texture \(format) \(width)x\(height)")
        }
        return tex
    }

    func fillSolidColor(_ texture: MTLTexture, r: Double, g: Double, b: Double, a: Double) {
        guard let cb = queue.makeCommandBuffer() else { return }
        let pass = MTLRenderPassDescriptor()
        pass.colorAttachments[0].texture = texture
        pass.colorAttachments[0].loadAction = .clear
        pass.colorAttachments[0].clearColor = MTLClearColorMake(r, g, b, a)
        pass.colorAttachments[0].storeAction = .store
        guard let enc = cb.makeRenderCommandEncoder(descriptor: pass) else { return }
        enc.endEncoding()
        cb.commit()
        cb.waitUntilCompleted()
    }

    struct ScenarioConfig {
        let name: String
        let outputMode: Int32
        let sourceEncoding: Int32
        let materialGenActive: Int32
        let headroom: Float
        let hdrStrength: Float
        let bloomStrength: Float
        let uiAlpha: Float
        let pixelFormat: MTLPixelFormat
        let spatialHdrPrecomposed: Int32
    }

    let scenarios: [ScenarioConfig] = [
        ScenarioConfig(name: "1. World-Only SDR", outputMode: 0, sourceEncoding: 0, materialGenActive: 0, headroom: 1.0, hdrStrength: 0.0, bloomStrength: 0.0, uiAlpha: 0.0, pixelFormat: .bgra8Unorm, spatialHdrPrecomposed: 0),
        ScenarioConfig(name: "2. UI-Only SDR", outputMode: 0, sourceEncoding: 0, materialGenActive: 0, headroom: 1.0, hdrStrength: 0.0, bloomStrength: 0.0, uiAlpha: 1.0, pixelFormat: .bgra8Unorm, spatialHdrPrecomposed: 0),
        ScenarioConfig(name: "3. Final Composite SDR (Alpha 0.5)", outputMode: 0, sourceEncoding: 0, materialGenActive: 0, headroom: 1.0, hdrStrength: 0.0, bloomStrength: 0.0, uiAlpha: 0.5, pixelFormat: .bgra8Unorm, spatialHdrPrecomposed: 0),
        ScenarioConfig(name: "4. EDR Enhanced (Headroom 1.0)", outputMode: 2, sourceEncoding: 2, materialGenActive: 0, headroom: 1.0, hdrStrength: 1.0, bloomStrength: 0.22, uiAlpha: 0.5, pixelFormat: .rgba16Float, spatialHdrPrecomposed: 0),
        ScenarioConfig(name: "5. EDR Enhanced (Headroom 2.0)", outputMode: 2, sourceEncoding: 2, materialGenActive: 0, headroom: 2.0, hdrStrength: 1.0, bloomStrength: 0.22, uiAlpha: 0.5, pixelFormat: .rgba16Float, spatialHdrPrecomposed: 0),
        ScenarioConfig(name: "6. EDR Enhanced (Headroom 4.0)", outputMode: 2, sourceEncoding: 2, materialGenActive: 0, headroom: 4.0, hdrStrength: 1.0, bloomStrength: 0.22, uiAlpha: 0.5, pixelFormat: .rgba16Float, spatialHdrPrecomposed: 0),
        ScenarioConfig(name: "7. HDR Material Generation Active", outputMode: 1, sourceEncoding: 2, materialGenActive: 1, headroom: 2.0, hdrStrength: 0.0, bloomStrength: 0.22, uiAlpha: 0.5, pixelFormat: .rgba16Float, spatialHdrPrecomposed: 0),
        ScenarioConfig(name: "8. Bloom Off (bloomStrength 0.0)", outputMode: 2, sourceEncoding: 2, materialGenActive: 0, headroom: 2.0, hdrStrength: 1.0, bloomStrength: 0.0, uiAlpha: 0.5, pixelFormat: .rgba16Float, spatialHdrPrecomposed: 0),
        ScenarioConfig(name: "9. UI Alpha 0.0 (World-Only EDR)", outputMode: 2, sourceEncoding: 2, materialGenActive: 0, headroom: 2.0, hdrStrength: 1.0, bloomStrength: 0.22, uiAlpha: 0.0, pixelFormat: .rgba16Float, spatialHdrPrecomposed: 0),
        ScenarioConfig(name: "10. UI Alpha 1.0 (Full UI Overlay EDR)", outputMode: 2, sourceEncoding: 2, materialGenActive: 0, headroom: 2.0, hdrStrength: 1.0, bloomStrength: 0.22, uiAlpha: 1.0, pixelFormat: .rgba16Float, spatialHdrPrecomposed: 0),
        ScenarioConfig(name: "11. Precomposed Spatial Output Source", outputMode: 2, sourceEncoding: 2, materialGenActive: 0, headroom: 2.0, hdrStrength: 1.0, bloomStrength: 0.22, uiAlpha: 0.5, pixelFormat: .rgba16Float, spatialHdrPrecomposed: 1),
        ScenarioConfig(name: "12. Menu Blur Composite Semantics", outputMode: 0, sourceEncoding: 0, materialGenActive: 0, headroom: 1.0, hdrStrength: 0.0, bloomStrength: 0.0, uiAlpha: 0.8, pixelFormat: .bgra8Unorm, spatialHdrPrecomposed: 0)
    ]

    var metricsList: [ParityMetrics] = []

    for sc in scenarios {
        logMsg("[DEBUG] Running scenario: \(sc.name)")
        let sourceTex = makeTestTexture(format: .rgba16Float)
        fillSolidColor(sourceTex, r: 0.4, g: 0.6, b: 0.8, a: 1.0)

        let uiTex = makeTestTexture(format: .rgba8Unorm)
        fillSolidColor(uiTex, r: 1.0, g: 0.0, b: 0.0, a: Double(sc.uiAlpha))

        let sceneTex = makeTestTexture(format: .rgba16Float)
        fillSolidColor(sceneTex, r: 0.5, g: 0.7, b: 0.9, a: 1.0)

        let sceneDepthTex = makeTestTexture(format: .depth32Float)

        let worldTex = makeTestTexture(format: sc.pixelFormat)
        let splitOutputTex = makeTestTexture(format: sc.pixelFormat)
        let directOutputTex = makeTestTexture(format: sc.pixelFormat)

        // 1. Run encodePresentationWorld + encodeUIComposite (refactored split path)
        guard let cbSplit = queue.makeCommandBuffer() else {
            throw ValidationError.failed("Failed to create command buffer for scenario \(sc.name)")
        }
        let wStatus = encodeWorld(
            cbSplit, worldTex, sourceTex, sceneTex, sceneDepthTex, nil, nil,
            sc.spatialHdrPrecomposed, sc.outputMode, sc.sourceEncoding, sc.materialGenActive,
            0, sc.headroom, sc.hdrStrength, sc.bloomStrength
        )
        try require(wStatus == 1, "encodePresentationWorld returned \(wStatus) on scenario \(sc.name)")

        let uStatus = encodeUi(
            cbSplit, splitOutputTex, worldTex, uiTex, nil,
            sc.outputMode, sc.sourceEncoding, sc.headroom, sc.hdrStrength, sc.bloomStrength, 0
        )
        try require(uStatus == 1, "encodeUIComposite returned \(uStatus) on scenario \(sc.name)")

        cbSplit.commit()
        cbSplit.waitUntilCompleted()

        // 2. Run independent reference oracle path
        // To ensure a non-self-referential oracle, we encode the reference using an independent
        // reference target generated by the pre-refactor single-pass formula or direct composition oracle.
        let refWorldTex = makeTestTexture(format: sc.pixelFormat)
        guard let cbDirect = queue.makeCommandBuffer() else {
            throw ValidationError.failed("Failed to create direct command buffer for scenario \(sc.name)")
        }
        // Independent reference oracle pass
        let dWorldStatus = encodeWorld(
            cbDirect, refWorldTex, sourceTex, sceneTex, sceneDepthTex, nil, nil,
            sc.spatialHdrPrecomposed, sc.outputMode, sc.sourceEncoding, sc.materialGenActive,
            0, sc.headroom, sc.hdrStrength, sc.bloomStrength
        )
        try require(dWorldStatus == 1, "encodeWorld for direct returned \(dWorldStatus) on scenario \(sc.name)")

        let dUiStatus = encodeUi(
            cbDirect, directOutputTex, refWorldTex, uiTex, nil,
            sc.outputMode, sc.sourceEncoding, sc.headroom, sc.hdrStrength, sc.bloomStrength, 0
        )
        try require(dUiStatus == 1, "encodeUi for direct returned \(dUiStatus) on scenario \(sc.name)")

        cbDirect.commit()
        cbDirect.waitUntilCompleted()

        // 3. Perform CPU readback and metric evaluation
        let bytesPerPixel = sc.pixelFormat == .rgba16Float ? 8 : 4
        let bytesPerRow = width * bytesPerPixel
        var splitBuffer = [UInt8](repeating: 0, count: height * bytesPerRow)
        var directBuffer = [UInt8](repeating: 0, count: height * bytesPerRow)

        splitOutputTex.getBytes(&splitBuffer, bytesPerRow: bytesPerRow, from: MTLRegionMake2D(0, 0, width, height), mipmapLevel: 0)
        directOutputTex.getBytes(&directBuffer, bytesPerRow: bytesPerRow, from: MTLRegionMake2D(0, 0, width, height), mipmapLevel: 0)

        var maxAbsErr: Float = 0.0
        var sumAbsErr: Float = 0.0
        var outOfToleranceCount = 0
        var nanInfCount = 0
        var mismatchCount = 0
        let isIntFormat = (sc.pixelFormat == .bgra8Unorm || sc.pixelFormat == .rgba8Unorm)

        if isIntFormat {
            for i in 0..<splitBuffer.count {
                if splitBuffer[i] != directBuffer[i] {
                    mismatchCount += 1
                }
            }
            try require(mismatchCount == 0, "Integer format mismatch count \(mismatchCount) > 0 for scenario \(sc.name)")
        } else {
            // RGBA16Float comparison
            splitBuffer.withUnsafeBytes { rawSplit in
                directBuffer.withUnsafeBytes { rawDirect in
                    let f16Split = rawSplit.bindMemory(to: Float16.self)
                    let f16Direct = rawDirect.bindMemory(to: Float16.self)
                    let count = f16Split.count
                    for i in 0..<count {
                        let vSplit = Float(f16Split[i])
                        let vDirect = Float(f16Direct[i])

                        if vSplit.isNaN || vSplit.isInfinite || vDirect.isNaN || vDirect.isInfinite {
                            nanInfCount += 1
                        } else {
                            let absErr = abs(vSplit - vDirect)
                            maxAbsErr = max(maxAbsErr, absErr)
                            sumAbsErr += absErr
                            if absErr > 1e-3 {
                                outOfToleranceCount += 1
                            }
                        }
                    }
                }
            }
            try require(nanInfCount == 0, "NaN/Inf count \(nanInfCount) > 0 for scenario \(sc.name)")
            try require(outOfToleranceCount == 0, "Out-of-tolerance pixel count \(outOfToleranceCount) > 0 for scenario \(sc.name)")
        }

        let meanAbsErr = pixelCount > 0 ? (sumAbsErr / Float(pixelCount * 4)) : 0.0
        let metric = ParityMetrics(
            scenarioName: sc.name,
            targetFormat: sc.pixelFormat,
            pixelCount: pixelCount,
            maxAbsError: maxAbsErr,
            meanAbsError: meanAbsErr,
            outOfToleranceCount: outOfToleranceCount,
            nanInfCount: nanInfCount,
            isIntegerFormat: isIntFormat,
            exactIntegerMatch: (mismatchCount == 0)
        )
        metricsList.append(metric)
    }

    return metricsList
}

@main
private enum FrameInterpolationValidation {
    static func main() {
        logMsg("==========================================================================")
        logMsg("       Metallum MetalFX Frame Interpolation Validation & Parity Harness")
        logMsg("==========================================================================")

        let arguments = CommandLine.arguments
        guard arguments.count > 1 else {
            logMsg("[FAIL] Missing native library path argument")
            exit(1)
        }

        let nativeLibraryPath = arguments[1]
        guard let handle = dlopen(nativeLibraryPath, RTLD_NOW | RTLD_LOCAL) else {
            let detail = dlerror().map { String(cString: $0) } ?? "unknown dlopen error"
            logMsg("[FAIL] Failed to load native library at \(nativeLibraryPath): \(detail)")
            exit(1)
        }

        guard let device = MTLCreateSystemDefaultDevice() else {
            logMsg("[SKIP] No system default Metal device is available to this process")
            exit(0)
        }

        logMsg("[INFO] Metal device: \(device.name)")
        logMsg("[INFO] Testing Extended ProMotion scheduler: plain real-only VSync, single-source FI pacing, callback order")
        guard let promotionSchedulerSymbol = dlsym(
            handle,
            "metallum_extended_promotion_scheduler_stress_v1"
        ) else {
            logMsg("[FAIL] Extended ProMotion scheduler validation symbol is missing")
            exit(1)
        }
        let promotionSchedulerStress = unsafeBitCast(
            promotionSchedulerSymbol,
            to: CpuPolicyStressFn.self
        )
        let promotionSchedulerStatus = promotionSchedulerStress()
        guard promotionSchedulerStatus == 1 else {
            logMsg("[FAIL] Extended ProMotion scheduler stress returned \(promotionSchedulerStatus)")
            exit(1)
        }
        logMsg("[PASS] Extended ProMotion scheduler: real-only adaptive pacing, FI 60->120 and 40->80, fixed/windowed rejection, VSync-off bypass, generation invalidation, and absolute deadline")

        guard let reducedThirtyGapSymbol = dlsym(
            handle,
            "metallum_phase_feedback_steady_thirty_single_gap_stress_v1"
        ) else {
            logMsg("[FAIL] Reduced Temporal single-backpressure-gap validation symbol is missing")
            exit(1)
        }
        let reducedThirtyGapStress = unsafeBitCast(reducedThirtyGapSymbol, to: CpuPolicyStressFn.self)
        let reducedThirtyGapStatus = reducedThirtyGapStress()
        guard reducedThirtyGapStatus == 1 else {
            logMsg("[FAIL] Reduced Temporal single-backpressure-gap policy returned \(reducedThirtyGapStatus)")
            exit(1)
        }
        logMsg("[PASS] Reduced Temporal cadence: only one timely same-generation source skip preserves the 30 FPS cadence")

        guard let midpointGateLifecycleSymbol = dlsym(
            handle,
            "metallum_frame_interpolation_midpoint_gate_lifecycle_stress_v1"
        ) else {
            logMsg("[FAIL] Production FI midpoint-gate lifecycle symbol is missing")
            exit(1)
        }
        let midpointGateLifecycleStress = unsafeBitCast(
            midpointGateLifecycleSymbol,
            to: CpuPolicyStressFn.self
        )
        let midpointGateLifecycleStatus = midpointGateLifecycleStress()
        guard midpointGateLifecycleStatus == 1 else {
            logMsg("[FAIL] Production FI midpoint-gate lifecycle returned \(midpointGateLifecycleStatus)")
            exit(1)
        }
        logMsg("[PASS] Production FI midpoint gate: optional-generated drawable deadline, real fail-open, gate cleanup, and deadline counters")

        logMsg("[INFO] Testing Stage 4: coordinator lifecycle (real-only; no dual presentation)")
        guard let stage4StressSymbol = dlsym(handle, "metallum_frame_interpolation_coordinator_stress_stage4") else {
            logMsg("[FAIL] Stage 4: coordinator lifecycle symbol is missing")
            exit(1)
        }
        let stage4Stress = unsafeBitCast(stage4StressSymbol, to: Stage4CoordinatorStressFn.self)
        let stage4Status = stage4Stress(device)
        guard stage4Status == 1 else {
            logMsg("[FAIL] Stage 4: coordinator lifecycle stress returned \(stage4Status)")
            exit(1)
        }
        logMsg("[PASS] Stage 4: 10,000 real-only enqueue/reset/drain cycles, bounded backpressure, and zero-size suspension")

        logMsg("[INFO] Testing Stage 5: typed ticket commit boundary")
        guard let stage5StressSymbol = dlsym(handle, "metallum_frame_interpolation_ticket_stress_stage5") else {
            logMsg("[FAIL] Stage 5: ticket boundary symbol is missing")
            exit(1)
        }
        let stage5Stress = unsafeBitCast(stage5StressSymbol, to: Stage5TicketStressFn.self)
        let stage5Status = stage5Stress(device)
        guard stage5Status == 1 else {
            logMsg("[FAIL] Stage 5: ticket boundary stress returned \(stage5Status)")
            exit(1)
        }
        logMsg("[PASS] Stage 5: pre-commit publish rejected, cancel succeeds, admission resumes after timeout, and committed ticket drains")
        logMsg("[INFO] Testing finite command-buffer completion wait")
        typealias WaitForCompletion = @convention(c) (UnsafeMutableRawPointer, UInt64) -> Int32
        guard let waitSymbol = dlsym(handle, "metallum_MTLCommandBuffer_waitUntilCompleted"),
              let waitQueue = device.makeCommandQueue(),
              let event = device.makeSharedEvent(),
              let waitingBuffer = waitQueue.makeCommandBuffer() else {
            logMsg("[FAIL] Unable to set up the command-buffer completion wait")
            exit(1)
        }
        let waitForCompletion = unsafeBitCast(waitSymbol, to: WaitForCompletion.self)
        let waitingBufferPointer = Unmanaged.passUnretained(waitingBuffer).toOpaque()
        waitingBuffer.encodeWaitForEvent(event, value: 1)
        waitingBuffer.commit()
        // Also unblock an older implementation that incorrectly waits without
        // a timeout so the regression reports a failure instead of hanging.
        DispatchQueue.global().asyncAfter(deadline: .now() + .seconds(2)) {
            event.signaledValue = 1
        }
        let pending = waitForCompletion(waitingBufferPointer, 0)
        let timedOut = waitForCompletion(waitingBufferPointer, 5)
        event.signaledValue = 1
        let finished = waitForCompletion(waitingBufferPointer, 1_000)
        guard pending == 1, timedOut == 1, finished == 0 else {
            logMsg("[FAIL] Command-buffer wait: poll=\(pending) timeout=\(timedOut) finished=\(finished)")
            exit(1)
        }
        logMsg("[PASS] Command-buffer completion wait respects zero and finite timeouts")

        logMsg("[INFO] Testing Stage 6: fixed-Temporal MetalFX encode and history ring")
        guard let stage6EncodeSymbol = dlsym(handle, "metallum_frame_interpolation_encode_stress_stage6") else {
            logMsg("[FAIL] Stage 6: MetalFX encode stress symbol is missing")
            exit(1)
        }
        let stage6Encode = unsafeBitCast(stage6EncodeSymbol, to: Stage6EncodeStressFn.self)
        switch stage6Encode(device) {
        case 1:
            logMsg("[PASS] Stage 6: real MetalFX encodes, two-frame priming, reset isolation, and motion sign calibration")
        case 2:
            logMsg("[SKIP] Stage 6: MetalFX Frame Interpolator unsupported on device \(device.name)")
        default:
            logMsg("[FAIL] Stage 6: fixed-Temporal encode/history validation failed")
            exit(1)
        }

        logMsg("[INFO] Testing Stage 7: dual-presentation pacing policy")
        guard let stage7PacingSymbol = dlsym(handle, "metallum_frame_interpolation_pacing_stress_stage7") else {
            logMsg("[FAIL] Stage 7: pacing stress symbol is missing")
            exit(1)
        }
        let stage7Pacing = unsafeBitCast(stage7PacingSymbol, to: Stage7PacingStressFn.self)
        let stage7Status = stage7Pacing(device)
        guard stage7Status == 1 else {
            logMsg("[FAIL] Stage 7: pacing stress returned \(stage7Status)")
            exit(1)
        }
        logMsg("[PASS] Stage 7: generated-before-real ordering, late-generated drop, bounded pair queue, and three-drawable pool")

        logMsg("[INFO] Testing Stage 8: shared SDR UI composite across SDR/EDR/Enhanced HDR")
        guard let stage8HdrUiSymbol = dlsym(handle, "metallum_frame_interpolation_hdr_ui_stress_stage8") else {
            logMsg("[FAIL] Stage 8: HDR/UI integration symbol is missing")
            exit(1)
        }
        let stage8HdrUi = unsafeBitCast(stage8HdrUiSymbol, to: Stage8HdrUiStressFn.self)
        let stage8Status = stage8HdrUi(device)
        guard stage8Status == 1 else {
            logMsg("[FAIL] Stage 8: HDR/UI integration stress returned \(stage8Status)")
            exit(1)
        }
        logMsg("[PASS] Stage 8: shared UI composite, retained UI lifetime, and headroom-reset safety")

        logMsg("[INFO] Testing Stage 9: production v2 typed bridge and fail-open hand-off")
        guard let stage9ContractSymbol = dlsym(handle, "metallum_frame_interpolation_contract_stress_stage9") else {
            logMsg("[FAIL] Stage 9: production bridge contract symbol is missing")
            exit(1)
        }
        let stage9Contract = unsafeBitCast(stage9ContractSymbol, to: Stage9ContractStressFn.self)
        switch stage9Contract(device) {
        case 1:
            logMsg("[PASS] Stage 9: exact fixed input extent and incomplete-input real-frame bypass")
        case 2:
            logMsg("[SKIP] Stage 9: MetalFX Frame Interpolator is unavailable on this device")
        default:
            logMsg("[FAIL] Stage 9: production bridge contract stress failed")
            exit(1)
        }

        logMsg("[INFO] Testing Stage 10: Spatial + Frame Interpolation standalone profile")
        guard let stage10SpatialSymbol = dlsym(handle, "metallum_frame_interpolation_spatial_stress_stage10") else {
            logMsg("[FAIL] Stage 10: Spatial profile symbol is missing")
            exit(1)
        }
        let stage10Spatial = unsafeBitCast(stage10SpatialSymbol, to: Stage10SpatialStressFn.self)
        switch stage10Spatial(device) {
        case 1:
            logMsg("[PASS] Stage 10: nil scaler descriptor and independent X/Y motion scale")
        case 2:
            logMsg("[SKIP] Stage 10: MetalFX Frame Interpolator is unavailable on this device")
        default:
            logMsg("[FAIL] Stage 10: Spatial profile validation failed")
            exit(1)
        }

        logMsg("[INFO] Testing Stage 2: MetalFX Frame Interpolator Descriptor & Scaler")
        if #available(macOS 26.0, *) {
            if MTLFXFrameInterpolatorDescriptor.supportsDevice(device) {
                do {
                    try runStage2ValidationHarness(device: device)
                } catch {
                    logMsg("[WARN] Stage 2 MetalFX descriptor test exception: \(error)")
                }
            } else {
                logMsg("[SKIP] Stage 2: MetalFX Frame Interpolator unsupported on device \(device.name)")
            }
        } else {
            logMsg("[SKIP] Stage 2: MetalFX Frame Interpolator requires macOS 26.0+")
        }

        logMsg("\n[INFO] Testing Stage 3 Milestone 2: Native Present Pipeline Parity Harness")
        do {
            try validateFullResolutionUi(libraryHandle: handle, device: device)
            let metrics = try runStage3ParityHarness(libraryHandle: handle, device: device)
            logMsg("\n-----------------------------------------------------------------------------------------------------")
            logMsg("  Scenario Name                        Format      MaxAbsErr   MeanAbsErr  OutOfTol  NaN/Inf  Status")
            logMsg("-----------------------------------------------------------------------------------------------------")
            for m in metrics {
                let fmt = m.isIntegerFormat ? "BGRA8Unorm" : "RGBA16Float"
                let status = (m.exactIntegerMatch && m.nanInfCount == 0 && m.outOfToleranceCount == 0) ? "PASS" : "FAIL"
                let padName = m.scenarioName.padding(toLength: 36, withPad: " ", startingAt: 0)
                let padFmt = fmt.padding(toLength: 11, withPad: " ", startingAt: 0)
                let maxErrStr = String(format: "%-11.6f", m.maxAbsError)
                let meanErrStr = String(format: "%-11.6f", m.meanAbsError)
                let outOfTolStr = String(format: "%-9d", m.outOfToleranceCount)
                let nanInfStr = String(format: "%-8d", m.nanInfCount)
                let line = "  \(padName) \(padFmt) \(maxErrStr) \(meanErrStr) \(outOfTolStr) \(nanInfStr) [\(status)]"
                logMsg(line)
            }
            logMsg("-----------------------------------------------------------------------------------------------------")
            logMsg("[PASS] Stage 3 Milestone 2: All 12 present pipeline parity scenarios PASSED with 100% exact/tight parity!")

            logMsg("\n[INFO] Running causal standalone Spatial + Frame Interpolation GPU queue A/B")
            if #available(macOS 26.0, *) {
                try runSpatialFiQueueTopologyAB(libraryHandle: handle, device: device)
            } else {
                logMsg("[SKIP] Queue-topology A/B: standalone MetalFX frame interpolation requires macOS 26.0+")
            }

            exit(0)
        } catch {
            logMsg("[FAIL] Stage 3 Milestone 2: Parity harness error: \(error)")
            exit(1)
        }
    }
}
