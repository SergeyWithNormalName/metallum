import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

// Only extent-dependent textures and dispatch buffers change on DRS transitions.
// Reuse the immutable pipeline set until the device's built-in shader state is removed.
final class MetallumReflectionHiZPipelines {
    let reset: MTLComputePipelineState
    let classify: MTLComputePipelineState
    let buildArguments: MTLComputePipelineState
    let depthRange: MTLComputePipelineState
    let reduce: MTLComputePipelineState
    let trace: MTLComputePipelineState
    let waterWorld: MTLComputePipelineState
    let waterScreenResolve: MTLComputePipelineState
    let compact: MTLComputePipelineState
    let missReset: MTLComputePipelineState
    let missArguments: MTLComputePipelineState
    let worldFallback: MTLComputePipelineState
    let opaqueResolve: MTLRenderPipelineState
    let opaqueResolveSdr: MTLRenderPipelineState

    static func shared(device: MTLDevice) throws -> MetallumReflectionHiZPipelines {
        let state = builtinShaderState(device: device)
        // Library resolution uses the same state lock.
        let library = try resolveBuiltinShaderLibrary(device: device, shaderSet: .reflectionHiZ)
        return try state.withLock {
            if let cached = state.reflectionHiZPipelines { return cached }
            let pipelines = try MetallumReflectionHiZPipelines(device: device, library: library)
            state.reflectionHiZPipelines = pipelines
            return pipelines
        }
    }

    private init(device: MTLDevice, library: MTLLibrary) throws {
        func pipeline(_ name: String) throws -> MTLComputePipelineState {
            guard let function = library.makeFunction(name: "metallum_reflection_" + name) else {
                throw NSError(domain: "MetallumReflectionHiZ", code: 1,
                              userInfo: [NSLocalizedDescriptionKey: "Missing reflection kernel " + name])
            }
            return try device.makeComputePipelineState(function: function)
        }
        reset = try pipeline("reset")
        classify = try pipeline("classify")
        buildArguments = try pipeline("args")
        depthRange = try pipeline("depth_range")
        reduce = try pipeline("depth_range_reduce")
        trace = try pipeline("trace")
        waterWorld = try pipeline("water_world")
        waterScreenResolve = try pipeline("water_screen_resolve")
        compact = try pipeline("compact")
        missReset = try pipeline("miss_reset")
        missArguments = try pipeline("miss_args")
        worldFallback = try pipeline("world_fallback")
        let resolveDescriptor = MTLRenderPipelineDescriptor()
        resolveDescriptor.label = "Opaque reflection resolve"
        resolveDescriptor.vertexFunction = library.makeFunction(name: "metallum_reflection_tile_vertex")
        resolveDescriptor.fragmentFunction = library.makeFunction(name: "metallum_reflection_opaque_resolve")
        let attachment = resolveDescriptor.colorAttachments[0]!
        attachment.pixelFormat = .rgba16Float
        attachment.isBlendingEnabled = true
        attachment.sourceRGBBlendFactor = .one
        attachment.destinationRGBBlendFactor = .one
        attachment.sourceAlphaBlendFactor = .zero
        attachment.destinationAlphaBlendFactor = .one
        opaqueResolve = try device.makeRenderPipelineState(descriptor: resolveDescriptor)
        resolveDescriptor.label = "Opaque reflection resolve (SDR)"
        attachment.pixelFormat = .rgba8Unorm
        opaqueResolveSdr = try device.makeRenderPipelineState(descriptor: resolveDescriptor)
    }
}

private final class MetallumReflectionHiZWorkspace {
    static let viewBytes = 256
    // ReflectionView.viewUp.w, packed by WaterHiZReflectionRenderer.
    private static let signedWorldRangeOffset = 140
    private static let lodProjectionBytes = 88

    struct Environment {
        let buffer: MTLBuffer
        let offset: Int
        let shadow0: MTLTexture
        let shadow1: MTLTexture
        let shadow2: MTLTexture
        let sampler: MTLSamplerState

        func bind(_ encoder: MTLComputeCommandEncoder) {
            encoder.setBuffer(buffer, offset: offset, index: 9)
            encoder.setTexture(shadow0, index: 9)
            encoder.setTexture(shadow1, index: 10)
            encoder.setTexture(shadow2, index: 11)
            encoder.setSamplerState(sampler, index: 1)
        }
    }

    let sourceWidth: Int
    let sourceHeight: Int
    let pipelines: MetallumReflectionHiZPipelines
    let pyramid: MTLTexture
    let levels: [MTLTexture]
    let output: MTLTexture
    let screenDistance: MTLTexture
    let screenRadiance: MTLTexture
    let emptyModels: MTLBuffer
    let emptyModelTextures: MTLTexture
    let emptyModelSampler: MTLSamplerState
    let tiles: MTLBuffer
    let count: MTLBuffer
    let misses: MTLBuffer
    let missCount: MTLBuffer
    let worldArguments: MTLBuffer
    let drawArguments: MTLBuffer
    let arguments: MTLBuffer
    let dispatchSizes: [SIMD2<UInt32>]
    let grid: MTLSize
    let group = MTLSize(width: 8, height: 8, depth: 1)
    private var detailedFrames = 0
    private var metricsBuffer: MTLBuffer?
    private var metricsPending = false
    private let metricsLock = NSLock()

    init?(device: MTLDevice, sourceWidth: Int, sourceHeight: Int, width: Int, height: Int) throws {
        guard sourceWidth >= 4, sourceHeight >= 4, sourceWidth <= 16_384, sourceHeight <= 16_384,
              width >= 2, height >= 2, width <= sourceWidth, height <= sourceHeight else {
            return nil
        }
        self.sourceWidth = sourceWidth
        self.sourceHeight = sourceHeight
        pipelines = try MetallumReflectionHiZPipelines.shared(device: device)
        let tileWidth = (width + 7) / 8
        let tileHeight = (height + 7) / 8
        grid = MTLSize(width: tileWidth, height: tileHeight, depth: 1)

        // The screen ray hierarchy indexes source depth, independently of receiver quality.
        let pyramidWidth = (sourceWidth + 1) / 2
        let pyramidHeight = (sourceHeight + 1) / 2
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: .rg32Float, width: pyramidWidth, height: pyramidHeight, mipmapped: true)
        descriptor.mipmapLevelCount = min(6, Int.bitWidth - max(pyramidWidth, pyramidHeight).leadingZeroBitCount)
        descriptor.storageMode = .private
        descriptor.usage = [.shaderRead, .shaderWrite, .pixelFormatView]
        let outputDescriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: .rgba16Float, width: width, height: height, mipmapped: false)
        outputDescriptor.storageMode = .private
        outputDescriptor.usage = [.shaderRead, .shaderWrite]
        let distanceDescriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: .r16Float, width: width, height: height, mipmapped: false)
        distanceDescriptor.storageMode = .private
        distanceDescriptor.usage = [.shaderRead, .shaderWrite]
        let emptyArrayDescriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: .rgba8Unorm, width: 1, height: 1, mipmapped: false)
        emptyArrayDescriptor.textureType = .type2DArray
        emptyArrayDescriptor.storageMode = .private
        emptyArrayDescriptor.usage = .shaderRead
        guard let screenDistance = device.makeTexture(descriptor: distanceDescriptor),
              let emptyModels = device.makeBuffer(length: 16, options: .storageModeShared),
              let emptyModelTextures = device.makeTexture(descriptor: emptyArrayDescriptor),
              let emptyModelSampler = device.makeSamplerState(descriptor: MTLSamplerDescriptor()),
              let pyramid = device.makeTexture(descriptor: descriptor),
              let output = device.makeTexture(descriptor: outputDescriptor),
              let screenRadiance = device.makeTexture(descriptor: outputDescriptor),
              let tiles = device.makeBuffer(length: tileWidth * tileHeight * MemoryLayout<SIMD2<UInt32>>.stride,
                                            options: .storageModePrivate),
              let count = device.makeBuffer(length: 4, options: .storageModePrivate),
              let misses = device.makeBuffer(length: width * height * 4, options: .storageModePrivate),
              let missCount = device.makeBuffer(length: 8, options: .storageModePrivate),
              let worldArguments = device.makeBuffer(length: MemoryLayout<MTLDispatchThreadgroupsIndirectArguments>.stride,
                                                     options: .storageModePrivate),
              let drawArguments = device.makeBuffer(length: 16, options: .storageModePrivate),
              let arguments = device.makeBuffer(length: (descriptor.mipmapLevelCount + 1) * 12,
                                                options: .storageModePrivate) else {
            return nil
        }
        var levelViews: [MTLTexture] = []
        var sizes: [SIMD2<UInt32>] = []
        for level in 0..<descriptor.mipmapLevelCount {
            guard let view = pyramid.makeTextureView(pixelFormat: .rg32Float, textureType: .type2D,
                                                     levels: level..<(level + 1), slices: 0..<1) else { return nil }
            levelViews.append(view)
            sizes.append(SIMD2(UInt32((view.width + 7) / 8), UInt32((view.height + 7) / 8)))
        }
        self.pyramid = pyramid
        self.levels = levelViews
        self.output = output
        self.screenDistance = screenDistance
        self.screenRadiance = screenRadiance
        emptyModels.contents().storeBytes(of: SIMD4<Float>.zero, as: SIMD4<Float>.self)
        self.emptyModels = emptyModels
        self.emptyModelTextures = emptyModelTextures
        self.emptyModelSampler = emptyModelSampler
        self.tiles = tiles
        self.count = count
        self.misses = misses
        self.missCount = missCount
        self.worldArguments = worldArguments
        self.drawArguments = drawArguments
        self.arguments = arguments
        self.dispatchSizes = sizes
        pyramid.label = "Water reflection Hi-Z"
        output.label = "Water reflection radiance"
        trackTextureAllocation(pyramid)
        trackTextureAllocation(output)
        screenDistance.label = "Screen reflection hit distance"
        trackTextureAllocation(screenDistance)
        screenRadiance.label = "Water screen reflection radiance"
        trackTextureAllocation(screenRadiance)
        trackBufferAllocation(tiles)
        trackBufferAllocation(count)
        trackBufferAllocation(misses)
        trackBufferAllocation(missCount)
        trackBufferAllocation(worldArguments)
        trackBufferAllocation(drawArguments)
        trackBufferAllocation(arguments)
    }

    // Detailed counters are sampled asynchronously. Production does not allocate
    // a receipt buffer or register a readback handler.
    private func beginMetrics(_ commandBuffer: MTLCommandBuffer) -> MTLBuffer? {
        detailedFrames += 1
        guard detailedFrames % 120 == 0 else { return nil }
        return metricsLock.withLock {
            guard !metricsPending else { return nil }
            if metricsBuffer == nil {
                metricsBuffer = commandBuffer.device.makeBuffer(length: 16, options: .storageModeShared)
                if let metricsBuffer { trackBufferAllocation(metricsBuffer) }
            }
            guard let metricsBuffer else { return nil }
            metricsBuffer.contents().initializeMemory(as: UInt32.self, repeating: 0, count: 4)
            metricsPending = true
            commandBuffer.addCompletedHandler { [weak self] submitted in
                if submitted.status == .completed {
                    let values = metricsBuffer.contents().assumingMemoryBound(to: UInt32.self)
                    let eligible = values[0]
                    let misses = min(eligible, values[1])
                    let certifiedWater = min(eligible - misses, values[3])
                    NSLog("[metallum] REFLECTION_RAYS eligible=%u ssr_complete=%u water_world_complete=%u fallback_dispatched=%u opaque_fallback_hit=%u",
                          eligible, eligible - misses - certifiedWater, certifiedWater, misses, values[2])
                }
                if let self { self.metricsLock.withLock { self.metricsPending = false } }
            }
            return metricsBuffer
        }
    }

    func encode(commandBuffer: MTLCommandBuffer, receiver: MTLTexture,
                color: MTLTexture, depth: MTLTexture, fence: MTLFence, view: UnsafeRawPointer,
                directory: MTLBuffer?, arena: MTLBuffer?,
                blocks: MTLTexture?, chests: MTLTexture?,
                models: MTLBuffer?, modelTextures: MTLTexture?, modelSampler: MTLSamplerState?,
                lodDepth: MTLTexture?, lodProjection: MTLBuffer?, lodOffset: Int64, lodFog: MTLTexture,
                environment: Environment?, resolveOpaque: Bool, waterVisible: Bool,
                glassVisible: Bool, detailed: Bool) -> Bool {
        guard receiver.pixelFormat == .rgba32Float,
              receiver.width == output.width, receiver.height == output.height,
              color.width == sourceWidth, color.height == sourceHeight,
              depth.width == sourceWidth, depth.height == sourceHeight,
              depth.pixelFormat == .depth32Float else { return false }

        let range = view.loadUnaligned(fromByteOffset: Self.signedWorldRangeOffset, as: Float.self)
        guard range.isFinite, abs(range) <= 96 else { return false }
        let geometryOnly = range < 0

        let lodInputs: (depth: MTLTexture, projection: MTLBuffer, offset: Int)?
        if let lodDepth, let lodProjection, lodOffset >= 0, lodOffset % 16 == 0,
           lodOffset <= lodProjection.length - Self.lodProjectionBytes,
           lodDepth.width == sourceWidth, lodDepth.height == sourceHeight,
           lodDepth.pixelFormat == .depth32Float, lodDepth.textureType == .type2D,
           lodDepth.sampleCount == 1,
           objectAddress(lodDepth.device) == objectAddress(commandBuffer.device),
           objectAddress(lodProjection.device) == objectAddress(commandBuffer.device) {
            lodInputs = (lodDepth, lodProjection, Int(lodOffset))
        } else {
            lodInputs = nil
        }

        func bindLod(_ encoder: MTLComputeCommandEncoder, texture: Int, projection: Int, flag: Int) {
            var hasLod: UInt32 = 0
            if let lodInputs {
                encoder.setTexture(lodInputs.depth, index: texture)
                encoder.setBuffer(lodInputs.projection, offset: lodInputs.offset, index: projection)
                hasLod = 1
            } else {
                encoder.setTexture(depth, index: texture)
                var neutralProjection = SIMD32<UInt32>.zero
                encoder.setBytes(&neutralProjection, length: Self.lodProjectionBytes, index: projection)
            }
            encoder.setBytes(&hasLod, length: MemoryLayout<UInt32>.stride, index: flag)
        }

        func makeEncoder(_ stage: MetallumGpuTimingStage) -> MTLComputeCommandEncoder? {
            let descriptor = MTLComputePassDescriptor()
            if detailed { attachGpuTiming(descriptor, commandBuffer: commandBuffer, stage: stage) }
            guard let encoder = trackedMakeComputeCommandEncoder(commandBuffer, descriptor: descriptor) else { return nil }
            encoder.waitForFence(fence)
            return encoder
        }
        func finish(_ encoder: MTLComputeCommandEncoder) {
            encoder.updateFence(fence)
            trackedEndEncoding(encoder)
        }
        let one = MTLSize(width: 1, height: 1, depth: 1)
        guard let classifier = makeEncoder(.waterReflectionClassify) else { return false }
        classifier.setComputePipelineState(pipelines.reset)
        classifier.setBuffer(count, offset: 0, index: 0)
        classifier.dispatchThreadgroups(one, threadsPerThreadgroup: one)
        classifier.memoryBarrier(scope: .buffers)
        classifier.setComputePipelineState(pipelines.classify)
        classifier.setTexture(receiver, index: 0)
        classifier.setTexture(depth, index: 1)
        classifier.setTexture(output, index: 2)
        classifier.setTexture(screenDistance, index: 3)
        classifier.setBytes(view, length: Self.viewBytes, index: 0)
        classifier.setBuffer(count, offset: 0, index: 1)
        classifier.setBuffer(tiles, offset: 0, index: 2)
        classifier.dispatchThreadgroups(grid, threadsPerThreadgroup: group)
        classifier.memoryBarrier(scope: .buffers)
        classifier.setComputePipelineState(pipelines.buildArguments)
        classifier.setBuffer(count, offset: 0, index: 0)
        classifier.setBuffer(arguments, offset: 0, index: 1)
        dispatchSizes.withUnsafeBytes { bytes in
            if let address = bytes.baseAddress {
                classifier.setBytes(address, length: bytes.count, index: 2)
            }
        }
        var levelCount = UInt32(levels.count)
        classifier.setBytes(&levelCount, length: 4, index: 3)
        classifier.setBuffer(drawArguments, offset: 0, index: 4)
        var glassNeedsBaseLevel: UInt32 = glassVisible ? 1 : 0
        classifier.setBytes(&glassNeedsBaseLevel, length: 4, index: 5)
        classifier.dispatchThreadgroups(one, threadsPerThreadgroup: MTLSize(width: levels.count + 1, height: 1, depth: 1))
        let hasWaterWorld = waterVisible && directory != nil && arena != nil && blocks != nil && chests != nil
            && environment != nil
        if detailed { finish(classifier) }
        if waterVisible || geometryOnly, let directory, let arena, let blocks, let chests, let environment {
            let world: MTLComputeCommandEncoder
            if detailed {
                guard let encoder = makeEncoder(.reflectionWorldFallback) else { return false }
                world = encoder
            } else {
                world = classifier
                world.memoryBarrier(scope: [.buffers, .textures])
            }
            world.setComputePipelineState(pipelines.waterWorld)
            world.setTexture(receiver, index: 0)
            world.setTexture(screenDistance, index: 1)
            world.setTexture(output, index: 2)
            world.setTexture(blocks, index: 3)
            world.setTexture(chests, index: 4)
            world.setTexture(modelTextures ?? emptyModelTextures, index: 5)
            world.setTexture(depth, index: 6)
            world.setTexture(color, index: 7)
            world.setSamplerState(modelSampler ?? emptyModelSampler, index: 0)
            world.setBytes(view, length: Self.viewBytes, index: 0)
            world.setBuffer(tiles, offset: 0, index: 1)
            world.setBuffer(directory, offset: 0, index: 2)
            world.setBuffer(arena, offset: 0, index: 3)
            world.setBuffer(models ?? emptyModels, offset: 0, index: 4)
            environment.bind(world)
            world.dispatchThreadgroups(indirectBuffer: arguments, indirectBufferOffset: levels.count * 12,
                                       threadsPerThreadgroup: group)
            if detailed { finish(world) }
        }
        if !detailed { finish(classifier) }

        // Classification cleared all outputs, so a missing world on startup
        // leaves analytic lighting only. Never silently switch to screen hits.
        if geometryOnly {
            return !resolveOpaque || encodeOpaque(commandBuffer: commandBuffer, receiver: receiver,
                    color: color, depth: depth, fence: fence, view: view, detailed: detailed)
        }

        guard let build = makeEncoder(.waterReflectionHiZ) else { return false }
        for (level, target) in levels.enumerated() {
            build.setComputePipelineState(level == 0 ? pipelines.depthRange : pipelines.reduce)
            build.setTexture(level == 0 ? depth : levels[level - 1], index: 0)
            build.setTexture(target, index: 1)
            if level == 0 {
                build.setBytes(view, length: Self.viewBytes, index: 0)
                bindLod(build, texture: 2, projection: 1, flag: 2)
            }
            build.dispatchThreadgroups(indirectBuffer: arguments, indirectBufferOffset: level * 12,
                                       threadsPerThreadgroup: group)
            build.memoryBarrier(scope: .textures)
        }
        finish(build)

        guard let rays = makeEncoder(.waterReflectionTrace) else { return false }
        rays.setComputePipelineState(pipelines.trace)
        rays.setTexture(receiver, index: 0)
        rays.setTexture(depth, index: 1)
        rays.setTexture(pyramid, index: 2)
        rays.setTexture(color, index: 3)
        rays.setTexture(output, index: 4)
        rays.setTexture(screenDistance, index: 5)
        rays.setTexture(screenRadiance, index: 6)
        rays.setTexture(lodFog, index: 8)
        rays.setBytes(view, length: Self.viewBytes, index: 0)
        rays.setBuffer(tiles, offset: 0, index: 1)
        var waterWorldFlag: UInt32 = hasWaterWorld ? 1 : 0
        rays.setBytes(&waterWorldFlag, length: 4, index: 2)
        bindLod(rays, texture: 7, projection: 3, flag: 4)
        rays.dispatchThreadgroups(indirectBuffer: arguments, indirectBufferOffset: levels.count * 12,
                                  threadsPerThreadgroup: group)
        if waterVisible && !hasWaterWorld {
            rays.memoryBarrier(scope: .textures)
            rays.setComputePipelineState(pipelines.waterScreenResolve)
            rays.setTexture(receiver, index: 0)
            rays.setTexture(screenDistance, index: 1)
            rays.setTexture(screenRadiance, index: 2)
            rays.setTexture(output, index: 3)
            rays.setBuffer(tiles, offset: 0, index: 0)
            rays.dispatchThreadgroups(indirectBuffer: arguments, indirectBufferOffset: levels.count * 12,
                                      threadsPerThreadgroup: group)
        }
        finish(rays)

        if let directory, let arena, let blocks, let chests, let environment {
            guard let compaction = makeEncoder(.reflectionCompaction) else { return false }
            let sample = detailed ? beginMetrics(commandBuffer) : nil
            let metrics = sample ?? arguments // All accesses are disabled without a sample.
            var sampleMetrics: UInt32 = sample == nil ? 0 : 1
            compaction.setComputePipelineState(pipelines.missReset)
            compaction.setBuffer(missCount, offset: 0, index: 0)
            compaction.dispatchThreadgroups(one, threadsPerThreadgroup: one)
            compaction.memoryBarrier(scope: .buffers)
            compaction.setComputePipelineState(pipelines.compact)
            compaction.setTexture(receiver, index: 0)
            compaction.setTexture(output, index: 2)
            compaction.setTexture(screenDistance, index: 3)
            compaction.setBytes(view, length: Self.viewBytes, index: 0)
            compaction.setBuffer(tiles, offset: 0, index: 1)
            compaction.setBuffer(missCount, offset: 0, index: 2)
            compaction.setBuffer(misses, offset: 0, index: 3)
            compaction.setBuffer(metrics, offset: 0, index: 4)
            compaction.setBytes(&sampleMetrics, length: 4, index: 5)
            compaction.setBuffer(models ?? emptyModels, offset: 0, index: 6)
            compaction.dispatchThreadgroups(indirectBuffer: arguments, indirectBufferOffset: levels.count * 12,
                                            threadsPerThreadgroup: group)
            compaction.memoryBarrier(scope: .buffers)
            compaction.setComputePipelineState(pipelines.missArguments)
            compaction.setBuffer(missCount, offset: 0, index: 0)
            compaction.setBuffer(worldArguments, offset: 0, index: 1)
            compaction.setBuffer(metrics, offset: 0, index: 2)
            compaction.setBytes(&sampleMetrics, length: 4, index: 3)
            compaction.dispatchThreadgroups(one, threadsPerThreadgroup: one)
            finish(compaction)

            guard let fallback = makeEncoder(.reflectionWorldFallback) else { return false }
            fallback.setComputePipelineState(pipelines.worldFallback)
            fallback.setTexture(receiver, index: 0)
            fallback.setTexture(output, index: 1)
            fallback.setTexture(blocks, index: 2)
            fallback.setTexture(chests, index: 3)
            fallback.setTexture(screenDistance, index: 4)
            fallback.setTexture(screenRadiance, index: 5)
            fallback.setTexture(color, index: 6)
            fallback.setTexture(depth, index: 7)
            fallback.setTexture(modelTextures ?? emptyModelTextures, index: 8)
            fallback.setSamplerState(modelSampler ?? emptyModelSampler, index: 0)
            fallback.setBytes(view, length: Self.viewBytes, index: 0)
            fallback.setBuffer(missCount, offset: 0, index: 1)
            fallback.setBuffer(misses, offset: 0, index: 2)
            fallback.setBuffer(directory, offset: 0, index: 3)
            fallback.setBuffer(arena, offset: 0, index: 4)
            fallback.setBuffer(metrics, offset: 0, index: 5)
            fallback.setBytes(&sampleMetrics, length: 4, index: 6)
            fallback.setBuffer(models ?? emptyModels, offset: 0, index: 8)
            environment.bind(fallback)
            fallback.dispatchThreadgroups(indirectBuffer: worldArguments, indirectBufferOffset: 0,
                                          threadsPerThreadgroup: MTLSize(width: 32, height: 1, depth: 1))
            finish(fallback)
        }

        return !resolveOpaque || encodeOpaque(commandBuffer: commandBuffer, receiver: receiver,
                color: color, depth: depth, fence: fence, view: view, detailed: detailed)
    }

    private func encodeOpaque(commandBuffer: MTLCommandBuffer, receiver: MTLTexture,
                              color: MTLTexture, depth: MTLTexture, fence: MTLFence,
                              view: UnsafeRawPointer, detailed: Bool) -> Bool {
        let reflectionResolve: MTLRenderPipelineState?
        switch color.pixelFormat {
        case .rgba16Float: reflectionResolve = pipelines.opaqueResolve
        case .rgba8Unorm: reflectionResolve = pipelines.opaqueResolveSdr
        default: reflectionResolve = nil
        }
        if let reflectionResolve {
            let pass = MTLRenderPassDescriptor()
            pass.colorAttachments[0].texture = color
            pass.colorAttachments[0].loadAction = .load
            pass.colorAttachments[0].storeAction = .store
            if detailed { attachGpuTiming(pass, commandBuffer: commandBuffer, stage: .reflectionOpaqueResolve) }
            guard let resolve = trackedMakeRenderCommandEncoder(commandBuffer, descriptor: pass) else { return false }
            resolve.waitForFence(fence, before: [.vertex, .fragment])
            resolve.setRenderPipelineState(reflectionResolve)
            var extent = SIMD2(UInt32(receiver.width), UInt32(receiver.height))
            resolve.setVertexBuffer(tiles, offset: 0, index: 0)
            resolve.setVertexBytes(&extent, length: MemoryLayout<SIMD2<UInt32>>.stride, index: 1)
            resolve.setFragmentTexture(receiver, index: 0)
            resolve.setFragmentTexture(depth, index: 1)
            resolve.setFragmentTexture(output, index: 2)
            resolve.setFragmentBytes(view, length: Self.viewBytes, index: 0)
            resolve.drawPrimitives(type: .triangle, indirectBuffer: drawArguments, indirectBufferOffset: 0)
            resolve.updateFence(fence, after: [.vertex, .fragment])
            trackedEndEncoding(resolve)
        }
        return true
    }
}

@_cdecl("metallum_reflection_hiz_create_v2")
public func metallum_reflection_hiz_create_v2(_ device: MTLDevice?, _ sourceWidth: Int32, _ sourceHeight: Int32,
                                             _ receiverWidth: Int32, _ receiverHeight: Int32) -> UnsafeMutableRawPointer? {
    autoreleasepool {
        guard let device else { return nil }
        do {
            let workspace = try MetallumReflectionHiZWorkspace(device: device,
                sourceWidth: Int(sourceWidth), sourceHeight: Int(sourceHeight),
                width: Int(receiverWidth), height: Int(receiverHeight))
            return retainedPointer(workspace)
        } catch {
            NSLog("[metallum] Water reflection Hi-Z pipeline creation failed: %@", String(describing: error))
            return nil
        }
    }
}

@_cdecl("metallum_reflection_hiz_output_v1")
public func metallum_reflection_hiz_output_v1(_ raw: UnsafeMutableRawPointer?) -> UnsafeMutableRawPointer? {
    guard let raw else { return nil }
    return unretainedPointer(Unmanaged<MetallumReflectionHiZWorkspace>.fromOpaque(raw).takeUnretainedValue().output)
}

@_cdecl("metallum_reflection_hiz_pyramid_v1")
public func metallum_reflection_hiz_pyramid_v1(_ raw: UnsafeMutableRawPointer?) -> UnsafeMutableRawPointer? {
    guard let raw else { return nil }
    return unretainedPointer(Unmanaged<MetallumReflectionHiZWorkspace>.fromOpaque(raw).takeUnretainedValue().pyramid)
}

@_cdecl("metallum_reflection_hiz_encode_v7")
public func metallum_reflection_hiz_encode_v7(
    _ raw: UnsafeMutableRawPointer?, _ commandBuffer: MTLCommandBuffer?,
    _ receiver: MTLTexture?, _ color: MTLTexture?, _ depth: MTLTexture?,
    _ fence: MTLFence?, _ view: UnsafeRawPointer?, _ viewBytes: Int32, _ detailed: Int32, _ receiverFlags: Int32,
    _ directory: MTLBuffer?, _ arena: MTLBuffer?, _ blocks: MTLTexture?, _ chests: MTLTexture?,
    _ models: MTLBuffer?, _ modelTextures: MTLTexture?, _ modelSampler: MTLSamplerState?,
    _ environment: MTLBuffer?, _ environmentOffset: Int32,
    _ shadow0: MTLTexture?, _ shadow1: MTLTexture?, _ shadow2: MTLTexture?, _ shadowSampler: MTLSamplerState?,
    _ lodDepth: MTLTexture?, _ lodProjection: MTLBuffer?, _ lodOffset: Int64, _ lodFog: MTLTexture?
) -> Int32 {
    autoreleasepool {
        guard let raw, let commandBuffer, let receiver, let color, let depth, let fence, let view,
              let lodFog, lodFog.textureType == .type2D, lodFog.sampleCount == 1,
              objectAddress(lodFog.device) == objectAddress(commandBuffer.device),
              viewBytes == MetallumReflectionHiZWorkspace.viewBytes else { return 0 }
        var lighting: MetallumReflectionHiZWorkspace.Environment?
        if let environment {
            let offset = Int(environmentOffset)
            // Full EnvironmentShadowBindingAbi, including the style emission scale.
            guard offset >= 0, offset % 16 == 0, offset + 640 <= environment.length,
                  let shadow0, let shadow1, let shadow2, let shadowSampler else { return 0 }
            lighting = .init(buffer: environment, offset: offset, shadow0: shadow0,
                             shadow1: shadow1, shadow2: shadow2, sampler: shadowSampler)
        }
        let workspace = Unmanaged<MetallumReflectionHiZWorkspace>.fromOpaque(raw).takeUnretainedValue()
        return workspace.encode(commandBuffer: commandBuffer, receiver: receiver,
                                color: color, depth: depth, fence: fence, view: view,
                                directory: directory, arena: arena, blocks: blocks, chests: chests,
                                models: models, modelTextures: modelTextures, modelSampler: modelSampler,
                                lodDepth: lodDepth, lodProjection: lodProjection, lodOffset: lodOffset, lodFog: lodFog,
                                environment: lighting, resolveOpaque: receiverFlags & 1 != 0,
                                waterVisible: receiverFlags & 2 != 0, glassVisible: receiverFlags & 4 != 0,
                                detailed: detailed != 0) ? 1 : 0
    }
}
