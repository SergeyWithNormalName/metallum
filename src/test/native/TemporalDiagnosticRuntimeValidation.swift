import Darwin
import Foundation
import Metal
import simd

private enum ValidationFailure: Error, CustomStringConvertible {
    case message(String)
    var description: String { switch self { case let .message(message): message } }
}

private typealias InitializePipelines = @convention(c) (UnsafeRawPointer?) -> Int32
private typealias PreheatDynamicTemporal = @convention(c) (
    UnsafeRawPointer?, Int32, Int32, Int32
) -> Int32
private typealias SetFrameState = @convention(c) (UnsafeRawPointer?, UInt64) -> Int32
private typealias EncodeDiagnostics = @convention(c) (
    UnsafeRawPointer?, UnsafeRawPointer?, UnsafeRawPointer?, UnsafeRawPointer?, UnsafeRawPointer?, Int32,
    UnsafeRawPointer?
) -> Int32
private typealias EncodeLodDiagnostics = @convention(c) (
    UnsafeRawPointer?, UnsafeRawPointer?, UnsafeRawPointer?, UnsafeRawPointer?, UnsafeRawPointer?, Int32,
    UnsafeRawPointer?, UnsafeRawPointer?, UnsafeRawPointer?, Int64
) -> Int32
private typealias CaptureFiDepth = @convention(c) (
    UnsafeRawPointer?, UnsafeRawPointer?, UnsafeRawPointer?, UnsafeRawPointer?
) -> Int32
private typealias PublishFirstPersonDepth = @convention(c) (UnsafeRawPointer?, UnsafeRawPointer?) -> Void
private typealias ReadTemporalScalerInputs = @convention(c) (
    UnsafeRawPointer?, UnsafeRawPointer?, UnsafeRawPointer?, UnsafeRawPointer?
) -> Int32
private typealias EncodeBackdrop = @convention(c) (
    UnsafeRawPointer?, UnsafeRawPointer?, UnsafeRawPointer?, UnsafeRawPointer?, UnsafeRawPointer?, UnsafeRawPointer?,
    Int32, Int32, Int32, Int32, Int32, Int32, Float, Float, Float
) -> Int32
private typealias EncodeCoherentMenuBlur = @convention(c) (
    UnsafeRawPointer?, UnsafeRawPointer?, UnsafeRawPointer?, UnsafeRawPointer?, Float, Float
) -> Int32
private typealias CreateSampler = @convention(c) (
    UnsafeRawPointer?, UInt, UInt, UInt, UInt, UInt, UInt, Int32, Double, Double
) -> UnsafeMutableRawPointer?

private func require(_ condition: @autoclosure () -> Bool, _ message: String) throws {
    guard condition() else { throw ValidationFailure.message(message) }
}

private func objectPointer(_ object: AnyObject) -> UnsafeRawPointer {
    UnsafeRawPointer(Unmanaged.passUnretained(object).toOpaque())
}

private func writeUInt32(_ value: UInt32, at offset: Int, into bytes: inout [UInt8]) {
    var value = value.littleEndian
    withUnsafeBytes(of: &value) { bytes.replaceSubrange(offset..<(offset + $0.count), with: $0) }
}

private func writeUInt64(_ value: UInt64, at offset: Int, into bytes: inout [UInt8]) {
    var value = value.littleEndian
    withUnsafeBytes(of: &value) { bytes.replaceSubrange(offset..<(offset + $0.count), with: $0) }
}

private func writeFloat(_ value: Float, at offset: Int, into bytes: inout [UInt8]) {
    writeUInt32(value.bitPattern, at: offset, into: &bytes)
}

private func writeDouble(_ value: Double, at offset: Int, into bytes: inout [UInt8]) {
    writeUInt64(value.bitPattern, at: offset, into: &bytes)
}

private func writeMatrix(_ value: simd_float4x4, at offset: Int, into bytes: inout [UInt8]) {
    for column in 0..<4 {
        for row in 0..<4 {
            writeFloat(value[column][row], at: offset + (column * 4 + row) * 4, into: &bytes)
        }
    }
}

private func reversedZProjection(nearPlane: Float, aspect: Float = 1) -> simd_float4x4 {
    let focalLength: Float = 1.0
    // Right-handed Metal depth [0, 1]: NDC z = near / -viewZ.
    return simd_float4x4(columns: (
        SIMD4<Float>(focalLength / aspect, 0, 0, 0),
        SIMD4<Float>(0, focalLength, 0, 0),
        SIMD4<Float>(0, 0, 0, -1),
        SIMD4<Float>(0, 0, nearPlane, 0)
    ))
}

private func framePacket(
    frameId: UInt64,
    width: Int,
    height: Int,
    resetMask: UInt64,
    currentCameraX: Double,
    previousCameraX: Double,
    currentCameraY: Double = 0,
    jitter: SIMD2<Float> = .zero,
    previousProjection: simd_float4x4? = nil,
    previousProjectionScaleX: Float = 1,
    rendererGeneration: UInt64 = 1,
    temporalProduction: Bool = false,
    temporalWarmStandby: Bool = false,
    dynamicTemporalInputs: Bool = false,
    displayWidthOverride: Int? = nil,
    displayHeightOverride: Int? = nil,
    temporalHdrPrecompose: Bool = false,
    projection: simd_float4x4? = nil,
    previousView: simd_float4x4 = matrix_identity_float4x4
) -> [UInt8] {
    var bytes = [UInt8](repeating: 0, count: 848)
    let displayWidth = displayWidthOverride ?? (temporalProduction ? width * 3 / 2 : width)
    let displayHeight = displayHeightOverride ?? (temporalProduction ? height * 3 / 2 : height)
    writeUInt32(4, at: 0, into: &bytes)
    writeUInt32(848, at: 4, into: &bytes)
    writeUInt32(1, at: 8, into: &bytes)
    writeUInt32(2, at: 12, into: &bytes)
    writeUInt64(frameId, at: 16, into: &bytes)
    writeUInt64(3, at: 24, into: &bytes)
    writeUInt64(rendererGeneration, at: 32, into: &bytes)
    writeUInt64(resetMask == 0 ? 1 : 2, at: 40, into: &bytes)
    writeUInt64(1, at: 48, into: &bytes)
    writeUInt64(1, at: 56, into: &bytes)
    writeUInt64(1, at: 64, into: &bytes)
    writeUInt64(1, at: 72, into: &bytes)
    writeUInt64(1, at: 80, into: &bytes)
    writeUInt64(resetMask, at: 88, into: &bytes)
    writeUInt64(
        temporalProduction ? (1 << 1) | (dynamicTemporalInputs ? 1 << 5 : 0) : temporalWarmStandby ? 1 << 3 : 0,
        at: 96,
        into: &bytes
    )
    writeUInt32(temporalHdrPrecompose ? 1 : 0, at: 104, into: &bytes)
    writeUInt32(temporalHdrPrecompose ? 1 : 0, at: 112, into: &bytes)
    writeUInt32(UInt32(width), at: 124, into: &bytes)
    writeUInt32(UInt32(height), at: 128, into: &bytes)
    writeUInt32(UInt32(displayWidth), at: 132, into: &bytes)
    writeUInt32(UInt32(displayHeight), at: 136, into: &bytes)
    writeFloat(1 / 60, at: 148, into: &bytes)
    writeFloat(jitter.x, at: 160, into: &bytes)
    writeFloat(jitter.y, at: 164, into: &bytes)
    writeFloat(0.05, at: 152, into: &bytes)
    writeFloat(1024, at: 156, into: &bytes)
    writeFloat(1, at: 168, into: &bytes)
    writeFloat(1, at: 172, into: &bytes)
    writeFloat(1, at: 176, into: &bytes)
    writeFloat(1, at: 180, into: &bytes)
    writeUInt64(temporalHdrPrecompose ? UInt64(width * height * 8) : 0, at: 200, into: &bytes)
    writeUInt64(temporalHdrPrecompose ? UInt64(width * height * 8) : 0, at: 208, into: &bytes)
    writeUInt64(temporalProduction ? UInt64(width * height * 5 * 3) : 0, at: 224, into: &bytes)
    writeUInt64(temporalProduction ? 0 : UInt64(width * height * 5 * 3), at: 240, into: &bytes)
    writeDouble(currentCameraX, at: 280, into: &bytes)
    writeDouble(currentCameraY, at: 288, into: &bytes)
    writeDouble(previousCameraX, at: 304, into: &bytes)
    if let projection {
        // FrameState ABI matrix order is column-major: current view/projection,
        // current unjittered view/projection, then previous equivalents.
        let identity = matrix_identity_float4x4
        writeMatrix(identity, at: 328, into: &bytes)
        writeMatrix(projection, at: 392, into: &bytes)
        writeMatrix(identity, at: 456, into: &bytes)
        writeMatrix(projection, at: 520, into: &bytes)
        writeMatrix(previousView, at: 584, into: &bytes)
        writeMatrix(previousProjection ?? projection, at: 648, into: &bytes)
        writeMatrix(previousView, at: 712, into: &bytes)
        writeMatrix(projection, at: 776, into: &bytes)
    } else {
        for matrix in 0..<8 {
            for diagonal in 0..<4 {
                let value: Float = matrix == 5 && diagonal == 0 ? previousProjectionScaleX : 1
                writeFloat(value, at: 328 + matrix * 64 + diagonal * 20, into: &bytes)
            }
        }
    }
    return bytes
}

private nonisolated(unsafe) var nextFrameId: UInt64 = 0

private func runCase(
    device: MTLDevice,
    queue: MTLCommandQueue,
    setFrameState: SetFrameState,
    encode: EncodeDiagnostics,
    width: Int,
    height: Int,
    resetMask: UInt64 = 0,
    currentCameraX: Double = 0,
    previousCameraX: Double = 0,
    currentCameraY: Double = 0,
    jitter: SIMD2<Float> = .zero,
    previousProjection: simd_float4x4? = nil,
    previousProjectionScaleX: Float = 1,
    rendererGeneration: UInt64 = 1,
    temporalProduction: Bool = false,
    temporalWarmStandby: Bool = false,
    dynamicTemporalInputs: Bool = false,
    displayWidthOverride: Int? = nil,
    displayHeightOverride: Int? = nil,
    temporalHdrPrecompose: Bool = false,
    depthValue: Double = 0.5,
    backdrop: EncodeBackdrop? = nil,
    coherentBlur: EncodeCoherentMenuBlur? = nil,
    projection: simd_float4x4? = nil,
    reactiveSeed: UInt8? = nil,
    previousView: simd_float4x4 = matrix_identity_float4x4,
    sampleAtCenter: Bool = false,
    depthStepRow: Int? = nil,
    lod: (encode: EncodeLodDiagnostics, depth: Double, reverse: Bool, offset: Int64)? = nil,
    lodInverse: simd_float4x4? = nil,
    firstPerson: (publish: PublishFirstPersonDepth, read: ReadTemporalScalerInputs, separateDepth: Bool)? = nil
) throws -> (motion: SIMD2<Float>, reactive: UInt8, stepReactive: [UInt8]) {
    nextFrameId += 1
    let packet = framePacket(
        frameId: nextFrameId,
        width: width,
        height: height,
        resetMask: resetMask,
        currentCameraX: currentCameraX,
        previousCameraX: previousCameraX,
        currentCameraY: currentCameraY,
        jitter: jitter,
        previousProjection: previousProjection,
        previousProjectionScaleX: previousProjectionScaleX,
        rendererGeneration: rendererGeneration,
        temporalProduction: temporalProduction,
        temporalWarmStandby: temporalWarmStandby,
        dynamicTemporalInputs: dynamicTemporalInputs,
        displayWidthOverride: displayWidthOverride,
        displayHeightOverride: displayHeightOverride,
        temporalHdrPrecompose: temporalHdrPrecompose,
        projection: projection,
        previousView: previousView
    )
    try require(packet.withUnsafeBytes { setFrameState($0.baseAddress, UInt64($0.count)) } == 1,
                "Native FrameState admission failed")

    func texture(
        _ format: MTLPixelFormat,
        _ usage: MTLTextureUsage,
        width textureWidth: Int? = nil,
        height textureHeight: Int? = nil
    ) throws -> MTLTexture {
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: format,
            width: textureWidth ?? width,
            height: textureHeight ?? height,
            mipmapped: false
        )
        descriptor.storageMode = .private
        descriptor.usage = usage
        guard let texture = device.makeTexture(descriptor: descriptor) else {
            throw ValidationFailure.message("Could not allocate diagnostic texture")
        }
        return texture
    }
    let displayWidth = displayWidthOverride ?? (temporalProduction ? width * 3 / 2 : width)
    let displayHeight = displayHeightOverride ?? (temporalProduction ? height * 3 / 2 : height)
    let temporalInputWidth = dynamicTemporalInputs ? displayWidth : width
    let temporalInputHeight = dynamicTemporalInputs ? displayHeight : height
    let depth = try texture(.depth32Float, [.renderTarget, .shaderRead])
    let motion = try texture(
        .rg16Float,
        [.renderTarget, .shaderRead],
        width: temporalInputWidth,
        height: temporalInputHeight
    )
    let reactive = try texture(
        .r8Unorm,
        [.renderTarget, .shaderRead],
        width: temporalInputWidth,
        height: temporalInputHeight
    )
    let source = try texture(temporalHdrPrecompose ? .rgba16Float : .rgba8Unorm, [.renderTarget, .shaderRead])
    let destinationDescriptor = MTLTextureDescriptor.texture2DDescriptor(
        pixelFormat: .rgba8Unorm, width: displayWidth, height: displayHeight, mipmapped: false
    )
    destinationDescriptor.storageMode = .private
    destinationDescriptor.usage = [.renderTarget, .shaderRead]
    guard let destination = device.makeTexture(descriptor: destinationDescriptor) else {
        throw ValidationFailure.message("Could not allocate Temporal production destination")
    }
    guard let fence = device.makeFence(), let commandBuffer = queue.makeCommandBuffer() else {
        throw ValidationFailure.message("Could not allocate command-buffer synchronization")
    }
    let clear = MTLRenderPassDescriptor()
    clear.colorAttachments[0].texture = source
    clear.colorAttachments[0].loadAction = .clear
    clear.colorAttachments[0].storeAction = .store
    clear.colorAttachments[0].clearColor = MTLClearColorMake(0.25, 0.5, 0.75, 1.0)
    clear.depthAttachment.texture = depth
    clear.depthAttachment.loadAction = .clear
    clear.depthAttachment.storeAction = .store
    clear.depthAttachment.clearDepth = depthValue
    guard let clearEncoder = commandBuffer.makeRenderCommandEncoder(descriptor: clear) else {
        throw ValidationFailure.message("Could not clear diagnostic depth")
    }
    clearEncoder.updateFence(fence, after: .fragment)
    clearEncoder.endEncoding()
    if let row = depthStepRow {
        // Match a horizontal world-space discontinuity rasterized with this
        // frame's jitter. Buffer-to-depth blit keeps both planes exact.
        let rowBytes = ((width * 4 + 255) / 256) * 256
        guard let upload = device.makeBuffer(length: rowBytes * height, options: .storageModeShared),
              let depthBlit = commandBuffer.makeBlitCommandEncoder() else {
            throw ValidationFailure.message("Could not prepare depth step")
        }
        for y in 0..<height {
            let value: Float = Float(y) + 0.5 < Float(row) + 0.5 + jitter.y ? 0.01 : 0.005
            let rowPointer = upload.contents().advanced(by: y * rowBytes).bindMemory(to: Float.self, capacity: width)
            for x in 0..<width { rowPointer[x] = value }
        }
        depthBlit.copy(from: upload, sourceOffset: 0, sourceBytesPerRow: rowBytes,
                       sourceBytesPerImage: rowBytes * height, sourceSize: MTLSize(width: width, height: height, depth: 1),
                       to: depth, destinationSlice: 0, destinationLevel: 0, destinationOrigin: .init())
        depthBlit.updateFence(fence)
        depthBlit.endEncoding()
    }
    if let reactiveSeed {
        let reactiveClear = MTLRenderPassDescriptor()
        reactiveClear.colorAttachments[0].texture = reactive
        reactiveClear.colorAttachments[0].loadAction = .clear
        reactiveClear.colorAttachments[0].storeAction = .store
        reactiveClear.colorAttachments[0].clearColor = MTLClearColorMake(
            Double(reactiveSeed) / 255.0, 0, 0, 0
        )
        guard let reactiveClearEncoder = commandBuffer.makeRenderCommandEncoder(
                descriptor: reactiveClear
              ) else {
            throw ValidationFailure.message("Could not seed L8 reactive input")
        }
        reactiveClearEncoder.endEncoding()
    }
    if let lod {
        let distant = try texture(.depth32Float, [.shaderRead, .renderTarget])
        let pass = MTLRenderPassDescriptor()
        pass.depthAttachment.texture = distant
        pass.depthAttachment.loadAction = .clear
        pass.depthAttachment.storeAction = .store
        pass.depthAttachment.clearDepth = lod.depth
        guard let encoder = commandBuffer.makeRenderCommandEncoder(descriptor: pass) else {
            throw ValidationFailure.message("Could not clear LOD fixture")
        }
        encoder.waitForFence(fence, before: .fragment)
        encoder.updateFence(fence, after: .fragment)
        encoder.endEncoding()
        // DH near 8, Minecraft near 0.05. Also exercise nonzero offsets,
        // a forward [-1,1] projection and truncated input rejection.
        var inverse = reversedZProjection(nearPlane: 8).inverse
        if !lod.reverse {
            inverse.columns.2.w = -1.0 / 16
            inverse.columns.3.w = 1.0 / 16
        }
        var bytes = [UInt8](repeating: 0, count: 256 + 88)
        writeMatrix(lodInverse ?? inverse, at: 256, into: &bytes)
        writeUInt32(lod.reverse ? 1 : 0, at: 256 + 76, into: &bytes)
        writeUInt32(lod.reverse ? 1 : 0, at: 256 + 80, into: &bytes)
        guard let projectionBuffer = device.makeBuffer(bytes: bytes, length: bytes.count, options: .storageModeShared) else {
            throw ValidationFailure.message("Could not create LOD uniform buffer")
        }
        try require(lod.encode(
            objectPointer(commandBuffer), objectPointer(depth), objectPointer(motion), objectPointer(reactive),
            nil, reactiveSeed == nil ? 0 : 1, objectPointer(fence), objectPointer(distant),
            objectPointer(projectionBuffer), lod.offset
        ) == 1, "Temporal LOD encode failed")
    } else {
        try require(encode(
            objectPointer(commandBuffer), objectPointer(depth), objectPointer(motion),
            objectPointer(reactive), nil, reactiveSeed == nil ? 0 : 1, objectPointer(fence)
        ) == 1, "Native diagnostic render pass failed")
    }
    var scalerReadback: MTLBuffer?
    if let firstPerson {
        let postHand = firstPerson.separateDepth ? try texture(.depth32Float, [.renderTarget, .shaderRead]) : depth
        let stride = ((width * 4 + 255) / 256) * 256
        guard let upload = device.makeBuffer(length: stride * height, options: .storageModeShared),
              let readback = device.makeBuffer(length: 768, options: .storageModeShared),
              let blit = commandBuffer.makeBlitCommandEncoder() else {
            throw ValidationFailure.message("Could not prepare first-person depth")
        }
        memset(upload.contents(), 0, upload.length)
        upload.contents().storeBytes(of: Float(0.75), toByteOffset: height / 2 * stride + width / 2 * 4, as: Float.self)
        blit.waitForFence(fence)
        blit.copy(from: upload, sourceOffset: 0, sourceBytesPerRow: stride,
                  sourceBytesPerImage: stride * height, sourceSize: MTLSize(width: width, height: height, depth: 1),
                  to: postHand, destinationSlice: 0, destinationLevel: 0, destinationOrigin: .init())
        blit.updateFence(fence)
        blit.endEncoding()
        firstPerson.publish(objectPointer(commandBuffer), objectPointer(postHand))
        scalerReadback = readback
    }
    if temporalProduction {
        guard let backdrop else {
            throw ValidationFailure.message("Temporal production backdrop symbol is unavailable")
        }
        let backdropStatus = backdrop(
            objectPointer(commandBuffer), objectPointer(source), objectPointer(destination),
            objectPointer(depth), nil, objectPointer(fence),
            temporalHdrPrecompose ? 2 : 0, temporalHdrPrecompose ? 1 : 0, 0,
            temporalHdrPrecompose ? 1 : 0, 0, 0,
            1.0, 1.0, 0.22
        )
        try require(backdropStatus > 0,
                    "Native MetalFX Temporal backdrop encoding failed with status \(backdropStatus) (HDR precompose: \(temporalHdrPrecompose))")
        if let firstPerson, let scalerReadback {
            try require(firstPerson.read(
                objectPointer(commandBuffer), objectPointer(source), objectPointer(scalerReadback), objectPointer(fence)
            ) == 1, "Could not read production scaler inputs")
        }
        if temporalHdrPrecompose {
            try require(backdropStatus == 2,
                        "HDR-precomposed Temporal backdrop did not report its fast path")
            guard let coherentBlur else {
                throw ValidationFailure.message("Temporal coherent menu blur symbol is unavailable")
            }
            let blurStatus = coherentBlur(
                objectPointer(commandBuffer), objectPointer(source), objectPointer(destination),
                objectPointer(fence), 12.0, 1.0
            )
            try require(blurStatus == 1,
                        "HDR-precomposed Temporal output was unavailable to coherent menu blur: \(blurStatus)")
        }
    }

    let motionRowBytes = ((width * 4 + 255) / 256) * 256
    let reactiveRowBytes = ((width + 255) / 256) * 256
    guard let motionReadback = device.makeBuffer(length: motionRowBytes * height, options: .storageModeShared),
          let reactiveReadback = device.makeBuffer(length: reactiveRowBytes * height, options: .storageModeShared),
          let blit = commandBuffer.makeBlitCommandEncoder() else {
        throw ValidationFailure.message("Could not allocate diagnostic readback")
    }
    let size = MTLSize(width: width, height: height, depth: 1)
    blit.copy(from: motion, sourceSlice: 0, sourceLevel: 0, sourceOrigin: .init(), sourceSize: size,
              to: motionReadback, destinationOffset: 0, destinationBytesPerRow: motionRowBytes,
              destinationBytesPerImage: motionRowBytes * height)
    blit.copy(from: reactive, sourceSlice: 0, sourceLevel: 0, sourceOrigin: .init(), sourceSize: size,
              to: reactiveReadback, destinationOffset: 0, destinationBytesPerRow: reactiveRowBytes,
              destinationBytesPerImage: reactiveRowBytes * height)
    blit.endEncoding()
    let completion = DispatchSemaphore(value: 0)
    commandBuffer.addCompletedHandler { _ in completion.signal() }
    commandBuffer.commit()
    guard completion.wait(timeout: .now() + .seconds(30)) == .success else {
        throw ValidationFailure.message("Diagnostic command buffer did not complete within 30 seconds (status: \(commandBuffer.status.rawValue))")
    }
    try require(commandBuffer.status == .completed,
                "Diagnostic command buffer failed: \(String(describing: commandBuffer.error))")
    if let scalerReadback {
        let data = scalerReadback.contents()
        let expectedWorldDepth = Float(depthValue)
        try require(data.load(as: Float.self) == expectedWorldDepth
                    && data.load(fromByteOffset: 4, as: Float.self) == expectedWorldDepth,
                    "Scaler did not bind pre-hand world depth")
        let x = width / 2, y = height / 2
        let originalMotion = motionReadback.contents()
        let originalReactive = reactiveReadback.contents()
        let worldMotion0 = originalMotion.load(fromByteOffset: y * motionRowBytes + x * 4, as: UInt32.self)
        let worldMotion1 = originalMotion.load(fromByteOffset: y * motionRowBytes + (x + 1) * 4, as: UInt32.self)
        let worldReactive0 = originalReactive.load(fromByteOffset: y * reactiveRowBytes + x, as: UInt8.self)
        let worldReactive1 = originalReactive.load(fromByteOffset: y * reactiveRowBytes + x + 1, as: UInt8.self)
        try require(worldMotion0 != 0 && worldMotion1 != 0 && worldReactive0 == 64 && worldReactive1 == 64,
                    "First-person fixture did not generate nonzero world motion and a low reactive weight")
        try require(data.load(fromByteOffset: 256, as: UInt32.self) == 0
                    && data.load(fromByteOffset: 512, as: UInt8.self) == 255,
                    "Hand pixel inherited world motion or accepted temporal history")
        try require(data.load(fromByteOffset: 260, as: UInt32.self) == worldMotion1
                    && data.load(fromByteOffset: 513, as: UInt8.self) == worldReactive1,
                    "Hand masking modified an uncovered world pixel")
    }
    let sampleX = sampleAtCenter ? width / 2 : 0
    let sampleY = sampleAtCenter ? height / 2 : 0
    let pixelBytes = motionReadback.contents().advanced(by: sampleY * motionRowBytes + sampleX * 4)
    let half = pixelBytes.bindMemory(to: UInt16.self, capacity: 2)
    return (
        SIMD2(Float(Float16(bitPattern: half[0])), Float(Float16(bitPattern: half[1]))),
        reactiveReadback.contents().load(fromByteOffset: sampleY * reactiveRowBytes + sampleX, as: UInt8.self),
        depthStepRow.map { row in
            [row - 1, row + 1].map { y in
                reactiveReadback.contents().load(fromByteOffset: y * reactiveRowBytes + width / 2, as: UInt8.self)
            }
        } ?? []
    )
}

private func verifyFiPreHandDepth(
    device: MTLDevice,
    queue: MTLCommandQueue,
    setFrameState: SetFrameState,
    encode: EncodeDiagnostics,
    capture: CaptureFiDepth,
    linkedTemporal: Bool
) throws {
    let width = linkedTemporal ? 48 : 32
    let height = 24
    nextFrameId += 1
    var packet = framePacket(
        frameId: nextFrameId,
        width: width, height: height, resetMask: 0,
        currentCameraX: 0, previousCameraX: 0, rendererGeneration: 410,
        temporalProduction: linkedTemporal,
        displayWidthOverride: linkedTemporal ? width : width * 2,
        displayHeightOverride: linkedTemporal ? height : height * 2
    )
    // Fixed Temporal with equal display/render extents exercises the packed
    // diagnostic route. Spatial uses its render-sized source directly.
    writeUInt64(linkedTemporal ? 0b110 : 0b101, at: 96, into: &packet)
    writeUInt64(1, at: 224, into: &packet)
    writeUInt64(1, at: 232, into: &packet)
    try require(packet.withUnsafeBytes { setFrameState($0.baseAddress, UInt64($0.count)) } == 1,
                "FI fixture frame was not admitted")

    func texture(_ format: MTLPixelFormat, width: Int) -> MTLTexture? {
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: format, width: width, height: height, mipmapped: false
        )
        descriptor.storageMode = .private
        descriptor.hazardTrackingMode = .untracked
        descriptor.usage = [.shaderRead, .renderTarget]
        return device.makeTexture(descriptor: descriptor)
    }
    guard let commandBuffer = queue.makeCommandBuffer(), let unrelatedProducer = queue.makeCommandBuffer(),
          let fence = device.makeFence(), let depth = texture(.depth32Float, width: width),
          let motion = texture(.rg16Float, width: width),
          let mismatchedMotion = texture(.rg16Float, width: width + 1),
          let reactive = texture(.r8Unorm, width: width),
          let readback = device.makeBuffer(length: 256, options: .storageModeShared) else {
        throw ValidationFailure.message("Could not allocate FI depth fixture")
    }
    func clearWorldDepth(_ value: Double, afterMotion: Bool) throws {
        let pass = MTLRenderPassDescriptor()
        pass.depthAttachment.texture = depth
        pass.depthAttachment.loadAction = .clear
        pass.depthAttachment.storeAction = .store
        pass.depthAttachment.clearDepth = value
        guard let encoder = commandBuffer.makeRenderCommandEncoder(descriptor: pass) else {
            throw ValidationFailure.message("Could not clear FI fixture world depth")
        }
        if afterMotion {
            encoder.waitForFence(fence, before: .fragment)
        }
        encoder.updateFence(fence, after: .fragment)
        encoder.endEncoding()
    }
    try clearWorldDepth(0.25, afterMotion: false)
    let producer = objectPointer(commandBuffer)
    let motionPointer = objectPointer(motion)
    let fencePointer = objectPointer(fence)
    try require(encode(producer, objectPointer(depth), motionPointer, objectPointer(reactive),
                       nil, 0, fencePointer) == 1, "FI pre-hand motion producer failed")
    try require(capture(objectPointer(unrelatedProducer), motionPointer, nil, fencePointer) == 0,
                "FI accepted textures from an unrelated command buffer")
    try clearWorldDepth(0, afterMotion: true)
    try require(capture(producer, motionPointer, objectPointer(readback), fencePointer) == 1,
                "FI lost its prepared depth after the main attachment was cleared")

    if linkedTemporal {
        try require(encode(producer, objectPointer(depth), objectPointer(mismatchedMotion),
                           objectPointer(reactive), nil, 0, fencePointer) <= 0,
                    "Mismatched motion input unexpectedly succeeded")
        try require(capture(producer, motionPointer, nil, fencePointer) == 0,
                    "FI reused a previous publication after the diagnostic pass skipped")
    } else {
        writeUInt64(2, at: 16, into: &packet)
        writeUInt64(4, at: 24, into: &packet)
        writeUInt32(1, at: 140, into: &packet)
        try require(packet.withUnsafeBytes { setFrameState($0.baseAddress, UInt64($0.count)) } == 1,
                    "Could not advance the FI fixture frame")
        try require(capture(producer, motionPointer, nil, fencePointer) == 0,
                    "FI reused a same-extent depth snapshot across frames")
    }
    let completion = DispatchSemaphore(value: 0)
    commandBuffer.addCompletedHandler { _ in completion.signal() }
    commandBuffer.commit()
    try require(completion.wait(timeout: .now() + .seconds(30)) == .success
                && commandBuffer.status == .completed, "FI fixture GPU work failed")
    try require(readback.contents().load(as: Float.self) == 0.25,
                "FI captured the cleared attachment instead of pre-hand world depth")
}

@main
private enum TemporalDiagnosticRuntimeValidationMain {
    static func main() {
        do {
            try require(CommandLine.arguments.count == 2,
                        "Usage: TemporalDiagnosticRuntimeValidation <libmetallum.dylib>")
            guard let handle = dlopen(CommandLine.arguments[1], RTLD_NOW | RTLD_LOCAL),
                  let initializeSymbol = dlsym(handle, "metallum_init_pipelines"),
                  let preheatSymbol = dlsym(handle, "metallum_preheat_temporal_dynamic_workspace"),
                  let setSymbol = dlsym(handle, "metallum_set_frame_state_v4"),
                  dlsym(handle, "metallum_encode_temporal_diagnostics_v1") != nil,
                  let encodeSymbol = dlsym(handle, "metallum_encode_temporal_diagnostics_v2"),
                  let lodEncodeSymbol = dlsym(handle, "metallum_encode_temporal_diagnostics_v3"),
                  let captureFiDepthSymbol = dlsym(handle, "metallum_frame_interpolation_input_depth_validation_v1"),
                  let firstPersonDepthSymbol = dlsym(handle, "metallum_publish_temporal_first_person_depth"),
                  let scalerInputsSymbol = dlsym(handle, "metallum_temporal_scaler_input_validation_v1"),
                  let backdropSymbol = dlsym(handle, "metallum_MTLCommandBuffer_encodeHdrUiBackdrop"),
                  let coherentBlurSymbol = dlsym(handle, "metallum_MTLCommandBuffer_encodeCoherentMenuBlur"),
                  let createSamplerSymbol = dlsym(handle, "metallum_create_sampler") else {
                throw ValidationFailure.message("Native temporal diagnostic symbols are unavailable")
            }
            defer { dlclose(handle) }
            guard let device = MTLCreateSystemDefaultDevice(), let queue = device.makeCommandQueue() else {
                throw ValidationFailure.message("No Metal device/queue is available")
            }
            let initialize = unsafeBitCast(initializeSymbol, to: InitializePipelines.self)
            try require(initialize(objectPointer(device as AnyObject)) > 0,
                        "Native built-in pipeline initialization failed")
            let preheat = unsafeBitCast(preheatSymbol, to: PreheatDynamicTemporal.self)
            let setFrameState = unsafeBitCast(setSymbol, to: SetFrameState.self)
            let encode = unsafeBitCast(encodeSymbol, to: EncodeDiagnostics.self)
            let backdrop = unsafeBitCast(backdropSymbol, to: EncodeBackdrop.self)
            let coherentBlur = unsafeBitCast(coherentBlurSymbol, to: EncodeCoherentMenuBlur.self)
            let createSampler = unsafeBitCast(createSamplerSymbol, to: CreateSampler.self)
            let temporalSamplerHandle = createSampler(
                objectPointer(device as AnyObject),
                MTLSamplerAddressMode.clampToEdge.rawValue,
                MTLSamplerAddressMode.clampToEdge.rawValue,
                MTLSamplerMinMagFilter.linear.rawValue,
                MTLSamplerMinMagFilter.linear.rawValue,
                MTLSamplerMipFilter.linear.rawValue,
                MTLCompareFunction.never.rawValue,
                1,
                Double.greatestFiniteMagnitude,
                -2.0
            )
            if #available(macOS 26.0, *) {
                guard let temporalSamplerHandle else {
                    throw ValidationFailure.message("Native Temporal mip-bias sampler creation failed")
                }
                _ = Unmanaged<MTLSamplerState>.fromOpaque(temporalSamplerHandle).takeRetainedValue()
            } else {
                try require(temporalSamplerHandle == nil,
                            "Older macOS must keep the unbiased Temporal sampler fallback")
            }
            let transitionDescriptor = MTLTextureDescriptor.texture2DDescriptor(
                pixelFormat: .depth32Float, width: 1, height: 1, mipmapped: false
            )
            transitionDescriptor.usage = [.renderTarget, .shaderRead]
            let motionDescriptor = MTLTextureDescriptor.texture2DDescriptor(
                pixelFormat: .rg16Float, width: 1, height: 1, mipmapped: false
            )
            motionDescriptor.usage = [.renderTarget, .shaderRead]
            let reactiveDescriptor = MTLTextureDescriptor.texture2DDescriptor(
                pixelFormat: .r8Unorm, width: 1, height: 1, mipmapped: false
            )
            reactiveDescriptor.usage = [.renderTarget, .shaderRead]
            guard let transitionDepth = device.makeTexture(descriptor: transitionDescriptor),
                  let transitionMotion = device.makeTexture(descriptor: motionDescriptor),
                  let transitionReactive = device.makeTexture(descriptor: reactiveDescriptor),
                  let transitionFence = device.makeFence(),
                  let transitionCommandBuffer = queue.makeCommandBuffer() else {
                throw ValidationFailure.message("Could not allocate transition diagnostic resources")
            }
            try require(encode(
                objectPointer(transitionCommandBuffer), objectPointer(transitionDepth),
                objectPointer(transitionMotion), objectPointer(transitionReactive),
                nil, 0, objectPointer(transitionFence)
            ) == 0, "Missing first FrameState must skip diagnostics without disabling them")
            let stationary = try runCase(
                device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                width: 64, height: 64
            )
            try require(abs(stationary.motion.x) <= 0.01 && abs(stationary.motion.y) <= 0.01
                            && stationary.reactive == 0,
                        "Static diagnostic output mismatch")
            let materialReactive = try runCase(
                device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                width: 64, height: 64, reactiveSeed: 191
            )
            try require(materialReactive.reactive == 191,
                        "Temporal diagnostics did not preserve the L8 material reactive maximum")
            try require(preheat(
                objectPointer(device as AnyObject),
                Int32(MTLPixelFormat.rgba8Unorm.rawValue),
                96,
                96
            ) == 1, "Dynamic Temporal warm standby creation failed")
            let standby = try runCase(
                device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                width: 64, height: 64, rendererGeneration: 2,
                temporalWarmStandby: true
            )
            try require(abs(standby.motion.x) <= 0.01 && abs(standby.motion.y) <= 0.01
                            && standby.reactive == 0,
                        "Dynamic Temporal warm-standby FrameState contract mismatch")
            let production = try runCase(
                device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                width: 64, height: 64, temporalProduction: true,
                dynamicTemporalInputs: true, backdrop: backdrop
            )
            try require(abs(production.motion.x) <= 0.01 && abs(production.motion.y) <= 0.01
                            && production.reactive == 0,
                        "Production Temporal input contract mismatch")
            // Change the active extent without changing the generation or
            // resetting history. The stationary surface should keep its history.
            let dynamicResize = try runCase(
                device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                width: 48, height: 48,
                temporalProduction: true, dynamicTemporalInputs: true,
                displayWidthOverride: 96, displayHeightOverride: 96, backdrop: backdrop
            )
            try require(simd_length(dynamicResize.motion) <= 0.01 && dynamicResize.reactive == 0,
                        "Dynamic Temporal resize discarded a stationary surface")
            let hdrPrecomposedProduction = try runCase(
                device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                width: 64, height: 64, temporalProduction: true,
                dynamicTemporalInputs: true, temporalHdrPrecompose: true,
                backdrop: backdrop, coherentBlur: coherentBlur
            )
            try require(abs(hdrPrecomposedProduction.motion.x) <= 0.01
                            && abs(hdrPrecomposedProduction.motion.y) <= 0.01
                            && hdrPrecomposedProduction.reactive == 0,
                        "HDR-precomposed Temporal input contract mismatch")
            let moved = try runCase(
                device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                width: 64, height: 64, currentCameraX: 1
            )
            try require(moved.motion.x.isFinite && moved.motion.x > 0 && moved.reactive == 0,
                        "Camera translation direction is invalid")
            // Forming the delta after each absolute position is narrowed to
            // Float loses sub-block camera motion from 2^24 onwards.  The
            // production path must narrow exactly one already-computed Double
            // delta, so all legal far-world origins produce the same motion.
            let expectedSubBlockMotion = moved.motion.x * 0.1
            for origin in [1_000_000.0, 16_777_216.0, 29_999_984.0] {
                let farMoved = try runCase(
                    device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                    width: 64, height: 64,
                    currentCameraX: origin + 0.1, previousCameraX: origin
                )
                try require(
                    farMoved.motion.x.isFinite
                        && abs(farMoved.motion.x - expectedSubBlockMotion) <= 0.05
                        && farMoved.reactive == 0,
                    "Far-world camera delta lost precision at origin \(origin): \(farMoved.motion.x)"
                )
            }
            let disocclusionPrimer = try runCase(
                device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                width: 64, height: 64, resetMask: 1 << 4, depthValue: 0.5
            )
            try require(disocclusionPrimer.reactive == 255,
                        "Depth-history primer must honor a global reset")
            let disoccluded = try runCase(
                device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                width: 64, height: 64, currentCameraX: 0.25, depthValue: 0.25, sampleAtCenter: true
            )
            try require(disoccluded.reactive == 0 && abs(disoccluded.motion.x - 8) <= 0.01
                            && abs(disoccluded.motion.y) <= 0.01,
                        "World depth mismatch discarded valid camera motion: \(disoccluded)")
            let depthStable = try runCase(
                device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                width: 64, height: 64, depthValue: 0.25
            )
            try require(depthStable.reactive == 0,
                        "Stable depth was rejected after the history refresh")
            let farProjection = reversedZProjection(nearPlane: 0.05)
            let farDistance: Float = 512
            let farDepth = 0.05 / farDistance
            let farPrimer = try runCase(
                device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                width: 64, height: 64, resetMask: 1 << 4,
                depthValue: Double(farDepth), projection: farProjection
            )
            try require(farPrimer.reactive == 255,
                        "Far-depth primer must honor a global reset")
            let farStable = try runCase(
                device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                width: 64, height: 64, depthValue: Double(farDepth), projection: farProjection
            )
            try require(farStable.reactive == 0,
                        "Stable far surface was rejected by view-space depth validation")
            let mismatchedFarDepth = 0.05 / 480.0
            let farMismatch = try runCase(
                device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                width: 64, height: 64, currentCameraX: 3,
                depthValue: Double(mismatchedFarDepth), projection: farProjection,
                reactiveSeed: 140, sampleAtCenter: true
            )
            try require(farMismatch.reactive == 140 && abs(farMismatch.motion.x - 0.2) <= 0.002
                            && abs(farMismatch.motion.y) <= 0.002,
                        "Far depth mismatch replaced material reactivity or camera motion: \(farMismatch)")
            let revealedSky = try runCase(
                device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                width: 64, height: 64, depthValue: 0, projection: farProjection
            )
            try require(revealedSky.reactive == 255,
                        "Sky incorrectly reused history from behind an opaque surface")
            let translatedSky = try runCase(
                device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                width: 64, height: 64, currentCameraX: 4, depthValue: 0, projection: farProjection
            )
            try require(translatedSky.reactive == 0 && simd_length(translatedSky.motion) <= 0.01,
                        "Camera translation affected the sky at infinity")
            let skyYaw: Float = 0.025
            let previousSkyView = simd_float4x4(simd_quatf(angle: skyYaw, axis: SIMD3(0, 1, 0)))
            let rotatedSky = try runCase(
                device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                width: 64, height: 64, depthValue: 0, projection: farProjection,
                previousView: previousSkyView, sampleAtCenter: true
            )
            let expectedSkyMotionX = -32 * tan(skyYaw)
            try require(rotatedSky.reactive == 0
                            && abs(rotatedSky.motion.x - expectedSkyMotionX) <= 0.03
                            && abs(rotatedSky.motion.y) <= 0.03,
                        "Camera rotation produced incorrect sky motion: \(rotatedSky.motion)")
            // Exercise the actual fragment pass with the FrameState projection
            // before the geometry shader's Y flip and all 32 Halton phases.
            func halton(_ index: Int, _ base: Int) -> Float {
                var i = index, factor: Float = 1, result: Float = 0
                while i > 0 { factor /= Float(base); result += factor * Float(i % base); i /= base }
                return result - 0.5
            }
            let testWidth = 1512, testHeight = 949
            let baseProjection = reversedZProjection(nearPlane: 0.05, aspect: Float(testWidth) / Float(testHeight))
            func jitterProjection(_ jitter: SIMD2<Float>) -> simd_float4x4 {
                var result = baseProjection
                result.columns.2.x += 2 * jitter.x / Float(testWidth)
                result.columns.2.y -= 2 * jitter.y / Float(testHeight)
                return result
            }
            var lastJitter = SIMD2<Float>(halton(32, 2), halton(32, 3))
            for phase in 0..<33 {
                let jitter = SIMD2<Float>(halton(phase % 32 + 1, 2), halton(phase % 32 + 1, 3))
                let output = try runCase(
                    device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                    width: testWidth, height: testHeight, resetMask: phase == 0 ? 1 << 4 : 0,
                    jitter: jitter, previousProjection: jitterProjection(lastJitter),
                    rendererGeneration: 700, displayWidthOverride: 3024, displayHeightOverride: 1898,
                    depthValue: 0.01, projection: jitterProjection(jitter), sampleAtCenter: true,
                    depthStepRow: 300
                )
                if phase > 0 {
                    try require(simd_length(output.motion) < 0.03 && output.reactive == 0,
                                "Stationary Halton phase \(phase): \(output)")
                    try require(output.stepReactive == [0, 0],
                                "Depth-step neighbours rejected at phase \(phase): \(output.stepReactive)")
                }
                lastJitter = jitter
            }
            _ = try runCase(
                device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                width: testWidth, height: testHeight, resetMask: 1 << 4,
                rendererGeneration: 701, depthValue: 0.01, projection: baseProjection
            )
            let vertical = try runCase(
                device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                width: testWidth, height: testHeight, currentCameraY: 0.01,
                rendererGeneration: 701, depthValue: 0.01, projection: baseProjection,
                sampleAtCenter: true
            )
            try require(vertical.motion.y > 0.8 && vertical.motion.y < 1.1,
                        "Vertical motion has wrong Metal screen sign: \(vertical.motion)")
            let pitch: Float = 0.01
            let pitchedView = simd_float4x4(simd_quatf(angle: pitch, axis: SIMD3(1, 0, 0)))
            let pitched = try runCase(
                device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                width: testWidth, height: testHeight, rendererGeneration: 700,
                depthValue: 0.01, projection: baseProjection, previousView: pitchedView,
                sampleAtCenter: true
            )
            try require(pitched.motion.y > 4.5 && pitched.motion.y < 5.0,
                        "Pitch motion has wrong Metal screen sign: \(pitched.motion)")
            let resized = try runCase(
                device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                width: 96, height: 48, previousProjectionScaleX: 0.75
            )
            try require(resized.motion.x.isFinite && resized.motion.y.isFinite,
                        "Resize/FOV diagnostic output is non-finite")
            let reset = try runCase(
                device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                width: 64, height: 64, resetMask: 1 << 4, currentCameraX: 1
            )
            try require(abs(reset.motion.x) <= 0.01 && abs(reset.motion.y) <= 0.01
                            && reset.reactive == 255,
                        "Teleport/dimension reset output mismatch")
            let publishFirstPerson = unsafeBitCast(firstPersonDepthSymbol, to: PublishFirstPersonDepth.self)
            let readScalerInputs = unsafeBitCast(scalerInputsSymbol, to: ReadTemporalScalerInputs.self)
            for dynamic in [false, true] {
                for separateDepth in [false, true] {
                    _ = try runCase(
                        device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                        width: 160, height: 100, resetMask: 1 << 4, rendererGeneration: 801,
                        temporalProduction: true, dynamicTemporalInputs: dynamic,
                        displayWidthOverride: 320, displayHeightOverride: 200, depthValue: 0.5,
                        backdrop: backdrop
                    )
                    // Disocclusion with an L8 seed must reach the scaler beside the hand.
                    _ = try runCase(
                        device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                        width: 160, height: 100, currentCameraY: 0.05, rendererGeneration: 801,
                        temporalProduction: true, dynamicTemporalInputs: dynamic,
                        displayWidthOverride: 320, displayHeightOverride: 200, depthValue: 0.25,
                        backdrop: backdrop, reactiveSeed: 64,
                        firstPerson: (publishFirstPerson, readScalerInputs, separateDepth)
                    )
                }
            }
            print("PASS scaler world depth mismatch, L8 and hand masking (fixed and dynamic; shared and separate HUD depth)")
            let encodeLod = unsafeBitCast(lodEncodeSymbol, to: EncodeLodDiagnostics.self)
            for dynamic in [false, true] {
                var camera = reversedZProjection(nearPlane: 0.05)
                camera.columns.2.z = 0.05 / (1024 - 0.05)
                camera.columns.3.z = 1024 * camera.columns.2.z
                func checkLod(_ mc: Double, _ distant: Double, _ dy: Double, _ expected: Float,
                              reverse: Bool = true, offset: Int64 = 256, inverse: simd_float4x4? = nil) throws {
                    let result = try runCase(
                        device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                        width: 160, height: 100, currentCameraY: dy, rendererGeneration: 901,
                        temporalProduction: true, dynamicTemporalInputs: dynamic,
                        displayWidthOverride: 320, displayHeightOverride: 200, depthValue: mc,
                        backdrop: backdrop, projection: camera, sampleAtCenter: true,
                        lod: (encodeLod, distant, reverse, offset), lodInverse: inverse
                    )
                    try require(abs(result.motion.y - expected) < 0.01 && abs(result.motion.x) < 0.01,
                                "Unexpected LOD reprojection: \(result.motion), expected \(expected)")
                }
                try checkLod(0, 0.04, 0, 0)
                try checkLod(0, 0.04, 2, 0.5)
                // DH 3.4.1 uploads a homogeneous inverse with a common scale.
                // Exercise a rotated, off-axis finite frustum at the scale observed
                // in flight. The same surface must move like ordinary terrain.
                let dhNear = 7.5, dhFar = 4096.0
                let scaled = simd_float4x4(columns: (
                    SIMD4<Float>(0, 0, 1.1, 0), SIMD4<Float>(0, 0.8, 0, 0),
                    SIMD4<Float>(0, 0, 0, Float(1 / dhNear - 1 / dhFar)),
                    SIMD4<Float>(1, -0.02, 0.01, Float(1 / dhFar))
                )) * Float(71.773)
                for z in [100.0, 350.0, 2048.0] {
                    let sample = (1 / z - 1 / dhFar) / (1 / dhNear - 1 / dhFar)
                    try checkLod(0, sample, 2, Float(100 / z), inverse: scaled)
                    try checkLod(0, sample, -2, Float(-100 / z), inverse: scaled)
                }
                var degenerate = scaled
                degenerate.columns.0 = .zero
                try checkLod(0, 0.04, 2, 0, inverse: degenerate)
                let dhSample = (1.0 / 256 - 1 / dhFar) / (1 / dhNear - 1 / dhFar)
                // Inspect the actual MetalFX bindings after the UI depth clear.
                // DH motion must reach MetalFX while world depth remains clear.
                let diagonal = try runCase(
                    device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                    width: 160, height: 100, currentCameraX: 1, currentCameraY: 2, rendererGeneration: 901,
                    temporalProduction: true, dynamicTemporalInputs: dynamic,
                    displayWidthOverride: 320, displayHeightOverride: 200, depthValue: 0,
                    backdrop: backdrop, projection: reversedZProjection(nearPlane: 0.05), reactiveSeed: 64,
                    lod: (encodeLod, dhSample, true, 256), lodInverse: scaled,
                    firstPerson: (publishFirstPerson, readScalerInputs, false)
                )
                try require(simd_distance(diagonal.motion, SIMD2<Float>(80, 100) / 256) < 0.01,
                            "Incorrect lateral or vertical LOD motion at 256 blocks: \(diagonal.motion)")
                try checkLod(0, 8.0 / 2048.0, 4, 200.0 / 2048.0)
                try checkLod(0, 0.96, -2, -0.5, reverse: false)
                let nearDepth = Double(camera.columns.3.z / 100 - camera.columns.2.z)
                try checkLod(nearDepth, 0.04, 2, 1)
                try checkLod(0, 0, 2, 0)
                try checkLod(0, 0.04, 2, 0, offset: 272)
            }
            print("PASS temporal LOD motion, sky, foreground and invalid slice (fixed and dynamic)")
            let captureFiDepth = unsafeBitCast(captureFiDepthSymbol, to: CaptureFiDepth.self)
            for linkedTemporal in [false, true] {
                try verifyFiPreHandDepth(
                    device: device, queue: queue, setFrameState: setFrameState, encode: encode,
                    capture: captureFiDepth, linkedTemporal: linkedTemporal
                )
            }
            print("FI pre-hand depth validation passed (Spatial, fixed Temporal at 100%, producer/frame/skip rejection)")
            print("Temporal runtime validation passed (transition, static, L8 reactive merge, Dynamic warm standby, fixed-input Dynamic scaler + DRS resize, HDR precompose + menu blur, far-world camera delta, depth disocclusion, far view-space depth, resize/FOV, reset)")
        } catch {
            fputs("Temporal diagnostic runtime validation FAILED: \(error)\n", stderr)
            exit(EXIT_FAILURE)
        }
    }
}
