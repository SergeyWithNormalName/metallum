import Foundation
import Metal

private struct QueueParams { var rawCount: UInt32; var clusterCount: UInt32; var capacity: UInt32; var reserved: UInt32 = 0 }
private struct Pair { var handle: UnsafeMutableRawPointer?; var offset: UInt64 }
private let slots = [7,13,14,15,16,26,27,28,29,30]
private let witnessEnabled = ProcessInfo.processInfo.environment["METALLUM_SPARSE_SOLID_LIVE_WITNESS"] == "1"

private final class Scratch {
    var queue: MTLCommandQueue?
    let device: MTLDevice
    let colorFormat: MTLPixelFormat
    let composite: MTLRenderPipelineState
    let width: Int, height: Int, clusters: Int, capacity: Int
    let receivers: MTLBuffer, raw: MTLBuffer, output: MTLBuffer, counts: MTLBuffer, cursors: MTLBuffer
    let offsets: MTLBuffer, totals: MTLBuffer, permutation: MTLBuffer, indirect: MTLBuffer
    let pipelines: [String: MTLComputePipelineState]
    let witness: [MTLBuffer]
    var submits = 0
    init(_ device: MTLDevice, _ color: MTLTexture, _ clusters: Int, _ evaluate: MTLComputePipelineState) throws {
        let width = color.width, height = color.height
        self.device = device; self.colorFormat = color.pixelFormat
        self.width = width; self.height = height; self.clusters = clusters
        let pixels = width * height
        capacity = pixels + 31 * clusters
        func buffer(_ size: Int) throws -> MTLBuffer {
            guard size > 0, let b = device.makeBuffer(length: size, options: .storageModePrivate) else { throw NSError(domain: "SparseLive", code: 1) }
            return b
        }
        receivers = try buffer(pixels * 48); raw = try buffer(pixels * 4); output = try buffer(pixels * 16)
        counts = try buffer(clusters * 4); cursors = try buffer(clusters * 4); offsets = try buffer((clusters + 1) * 4)
        totals = try buffer(16); permutation = try buffer(capacity * 4); indirect = try buffer(12)
        witness = witnessEnabled ? try (0..<4).map { _ in
            guard let result = device.makeBuffer(length: 16, options: .storageModeShared) else {
                throw NSError(domain: "SparseLive", code: 5)
            }
            return result
        } : []
        let queueLib = try metallumResolveSparseSolidShaders(device: device)
        var result: [String: MTLComputePipelineState] = [:]
        for name in ["miss_pack_and_count", "miss_prefix_clusters", "miss_indirect_args", "miss_clear_grouped", "miss_scatter_clusters"] {
            guard let fn = queueLib.makeFunction(name: name) else { throw NSError(domain: "SparseLive", code: 2) }
            result[name] = try device.makeComputePipelineState(function: fn)
        }
        guard evaluate.device === device else { throw NSError(domain: "SparseLive", code: 3) }
        result["evaluate"] = evaluate
        pipelines = result
        let compositeLib = queueLib
        let desc = MTLRenderPipelineDescriptor()
        desc.vertexFunction = compositeLib.makeFunction(name: "sparse_solid_live_compose_vs")
        desc.fragmentFunction = compositeLib.makeFunction(name: "sparse_solid_live_compose_fs")
        guard desc.vertexFunction != nil, desc.fragmentFunction != nil else { throw NSError(domain: "SparseLive", code: 4) }
        desc.colorAttachments[0].pixelFormat = color.pixelFormat
        desc.colorAttachments[0].writeMask = [.red, .green, .blue]
        desc.colorAttachments[0].isBlendingEnabled = true
        desc.colorAttachments[0].rgbBlendOperation = .add
        desc.colorAttachments[0].sourceRGBBlendFactor = .one
        desc.colorAttachments[0].destinationRGBBlendFactor = .one
        composite = try device.makeRenderPipelineState(descriptor: desc)
    }
}

// Compile the exact compute variant once for a renderer/device generation.
// Returned state has +1 ownership and must be released through the normal Metal handle API.
@_cdecl("metallum_sparse_solid_evaluator")
public func sparseSolidEvaluator(_ device: MTLDevice, _ source: UnsafePointer<CChar>?) -> UnsafeMutableRawPointer? {
    do {
        let function: MTLFunction?
        if let source {
            let library = try device.makeLibrary(source: String(cString: source), options: nil)
            function = library.makeFunction(name: "main0")
        } else {
            let library = metallumResolveNativeTerrainShaders(device: device, entry: "terrain_sparse_evaluate")
            function = library?.makeFunction(name: "terrain_sparse_evaluate")
        }
        guard let function else { return nil }
        let pipeline = try device.makeComputePipelineState(function: function)
        return Unmanaged.passRetained(pipeline as AnyObject).toOpaque()
    } catch {
        NSLog("SparseSolid evaluator: %@", String(describing: error))
        return nil
    }
}

// Prepare before replacing the raster shader. A failed prepare leaves stock rendering intact.
@_cdecl("metallum_sparse_solid_prepare")
public func sparseSolidPrepare(_ device: MTLDevice, _ color: MTLTexture, _ depth: MTLTexture,
                               _ evaluate: MTLComputePipelineState, _ clusterCount: Int32) -> UnsafeMutableRawPointer? {
    autoreleasepool {
        let width = color.width, height = color.height, clusters = Int(clusterCount)
        guard width > 0, height > 0, width <= 16384, height <= 16384, clusters > 0, clusters <= 1_000_000,
              width * height + 31 * clusters <= Int(UInt32.max), color.sampleCount == 1, color.pixelFormat == .rgba16Float,
              depth.sampleCount == 1, depth.pixelFormat == .depth32Float,
              depth.width == width, depth.height == height else { return nil }
        do { return Unmanaged.passRetained(try Scratch(device, color, clusters, evaluate)).toOpaque() }
        catch { NSLog("SparseSolid setup: %@", String(describing: error)); return nil }
    }
}

@_cdecl("metallum_sparse_solid_destroy")
public func sparseSolidDestroy(_ context: UnsafeMutableRawPointer?) {
    guard let context else { return }
    Unmanaged<Scratch>.fromOpaque(context).release()
}

// Use the same command queue across frames: GPU execution order protects scratch reuse.
@_cdecl("metallum_sparse_solid_encode")
public func sparseSolidEncode(_ context: UnsafeMutableRawPointer?, _ command: MTLCommandBuffer, _ fence: MTLFence, _ color: MTLTexture,
                             _ depth: MTLTexture, _ position: MTLTexture, _ normal: MTLTexture,
                             _ albedo: MTLTexture, _ reference: MTLTexture,
                             _ pairBytes: UnsafeRawPointer, _ clusterCount: Int32) -> Int32 {
    autoreleasepool {
        let width = color.width, height = color.height, clusters = Int(clusterCount)
        guard let context else { return 0 }
        let s = Unmanaged<Scratch>.fromOpaque(context).takeUnretainedValue()
        guard s.device === command.device, s.width == width, s.height == height,
              s.clusters == clusters, s.colorFormat == color.pixelFormat,
              s.queue == nil || s.queue === command.commandQueue,
              [depth,position,normal,albedo,reference].allSatisfy({ $0.width == width && $0.height == height && $0.sampleCount == 1 }),
              [position,normal,albedo].allSatisfy({ $0.pixelFormat == .rgba32Float }),
              reference.pixelFormat == .rg32Float, depth.pixelFormat == .depth32Float else { return 0 }
        s.queue = command.commandQueue
        let pairs = pairBytes.assumingMemoryBound(to: Pair.self)
        var bindings: [(MTLBuffer, Int)] = []
        for i in 0..<slots.count {
            guard let p = pairs[i].handle,
                  let b = Unmanaged<AnyObject>.fromOpaque(p).takeUnretainedValue() as? MTLBuffer,
                  pairs[i].offset < UInt64(b.length) else { return 0 }
            bindings.append((b, Int(pairs[i].offset)))
        }
        guard let clear = command.makeBlitCommandEncoder() else { return 0 }
        clear.waitForFence(fence)
        clear.fill(buffer: s.counts, range: 0..<s.counts.length, value: 0)
        clear.fill(buffer: s.cursors, range: 0..<s.cursors.length, value: 0)
        clear.updateFence(fence)
        clear.endEncoding()
        var params = QueueParams(rawCount: UInt32(width * height), clusterCount: UInt32(clusters), capacity: UInt32(s.capacity))
        func pass(_ name: String, _ count: Int, _ group: Int, _ buffers: [(Int, MTLBuffer)], _ textures: [MTLTexture] = [], _ paramSlot: Int? = nil, _ indirect: Bool = false) -> Bool {
            guard let state = s.pipelines[name], let e = command.makeComputeCommandEncoder() else { return false }
            e.label = "SparseLive \(name)"; e.waitForFence(fence); e.setComputePipelineState(state)
            for (i,b) in buffers { e.setBuffer(b, offset: 0, index: i) }
            for (i,t) in textures.enumerated() { e.setTexture(t, index: i) }
            if let slot = paramSlot { e.setBytes(&params, length: MemoryLayout<QueueParams>.stride, index: slot) }
            if name == "evaluate" { for i in 0..<slots.count { e.setBuffer(bindings[i].0, offset: bindings[i].1, index: slots[i]) } }
            let threads = MTLSize(width: group, height: 1, depth: 1)
            if indirect { e.dispatchThreadgroups(indirectBuffer: s.indirect, indirectBufferOffset: 0, threadsPerThreadgroup: threads) }
            else { e.dispatchThreadgroups(MTLSize(width: (count + group - 1) / group, height: 1, depth: 1), threadsPerThreadgroup: threads) }
            e.updateFence(fence); e.endEncoding(); return true
        }
        let pixels = width * height
        guard pass("miss_pack_and_count", pixels, 128, [(0,s.receivers),(1,s.raw),(2,s.counts)], [position,normal,albedo,reference,depth], 3),
              pass("miss_prefix_clusters", 1, 1, [(0,s.counts),(1,s.offsets),(2,s.totals)], [], 3),
              pass("miss_indirect_args", 1, 1, [(0,s.totals),(1,s.indirect)]),
              pass("miss_clear_grouped", 1, 32, [(0,s.permutation),(1,s.totals)], [], 2, true),
              pass("miss_scatter_clusters", pixels, 32, [(0,s.raw),(1,s.offsets),(2,s.cursors),(3,s.permutation)], [], 4),
              pass("evaluate", 1, 32, [(0,s.receivers),(1,s.output),(2,s.totals),(3,s.permutation)], [], nil, true) else { return 0 }
        let renderPass = MTLRenderPassDescriptor()
        renderPass.colorAttachments[0].texture = color
        renderPass.colorAttachments[0].loadAction = .load
        renderPass.colorAttachments[0].storeAction = .store
        guard let composite = command.makeRenderCommandEncoder(descriptor: renderPass) else { return 0 }
        composite.label = "SparseLive composite"
        composite.waitForFence(fence, before: .fragment)
        composite.setRenderPipelineState(s.composite)
        composite.setFragmentBuffer(s.raw, offset: 0, index: 0)
        composite.setFragmentBuffer(s.output, offset: 0, index: 1)
        composite.setFragmentTexture(reference, index: 0)
        composite.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
        composite.updateFence(fence, after: .fragment)
        composite.endEncoding()
        s.submits += 1
        if !s.witness.isEmpty, (s.submits == 1 || s.submits % 180 == 0),
           let witnessEncoder = command.makeBlitCommandEncoder() {
            let ordinal = s.submits
            let resultIndex = (ordinal / 180) % s.witness.count
            let witness = s.witness[resultIndex]
            witnessEncoder.waitForFence(fence)
            witnessEncoder.copy(from: s.totals, sourceOffset: 0, to: witness, destinationOffset: 0, size: 16)
            witnessEncoder.updateFence(fence)
            witnessEncoder.endEncoding()
            command.addCompletedHandler { completed in
                guard completed.status == .completed else { return }
                let result = witness.contents().assumingMemoryBound(to: UInt32.self)
                NSLog("SPARSE_SOLID_LIVE_RECEIVERS ordinal=%d logical=%u padded=%u", ordinal, result[1], result[0])
            }
        }
        return 1
    }
}

@_cdecl("metallum_sparse_solid_formats")
public func sparseMissFormats(_ descriptor: MTLRenderPipelineDescriptor, _ erase: Int32) -> Int32 {
    for index in 2...(erase != 0 ? 2 : 5) {
        guard let attachment = descriptor.colorAttachments[index] else { return 0 }
        attachment.pixelFormat = index == 5 ? .rg32Float : .rgba32Float
        attachment.isBlendingEnabled = false
        attachment.writeMask = .all
    }
    return 1
}

@_cdecl("metallum_sparse_solid_encoder")
public func sparseMissEncoder(_ command: MTLCommandBuffer, _ color: MTLTexture, _ auxiliary: MTLTexture?,
    _ depth: MTLTexture, _ position: MTLTexture, _ normal: MTLTexture, _ albedo: MTLTexture, _ reference: MTLTexture,
    _ width: Double, _ height: Double, _ colorLoad: Int32, _ red: Float, _ green: Float, _ blue: Float, _ alpha: Float,
    _ clearAuxiliary: Int32, _ clearDepth: Int32, _ depthValue: Double, _ first: Int32,
    _ erase: Int32) -> UnsafeMutableRawPointer? {
    autoreleasepool {
        let receiverPlanes = erase != 0 ? [position] : [position, normal, albedo, reference]
        guard command.device.supportsFamily(.apple7), color.sampleCount == 1, color.pixelFormat == .rgba16Float,
              depth.pixelFormat == .depth32Float, depth.sampleCount == 1,
              depth.width == color.width, depth.height == color.height,
              auxiliary.map({ $0.width == color.width && $0.height == color.height && $0.sampleCount == 1 }) ?? true,
              receiverPlanes.enumerated().allSatisfy({ index, texture in
                  texture.pixelFormat == (index == 3 ? .rg32Float : .rgba32Float)
                      && texture.width == color.width && texture.height == color.height && texture.sampleCount == 1
              }),
              width > 0, height > 0, (0...1).contains(colorLoad) else { return nil }
        let pass = MTLRenderPassDescriptor()
        pass.colorAttachments[0].texture = color
        pass.colorAttachments[0].loadAction = colorLoad == 1 ? .clear : .load
        pass.colorAttachments[0].clearColor = MTLClearColorMake(Double(red), Double(green), Double(blue), Double(alpha))
        pass.colorAttachments[0].storeAction = .store
        if let auxiliary {
            pass.colorAttachments[1].texture = auxiliary
            pass.colorAttachments[1].loadAction = clearAuxiliary != 0 ? .clear : .load
            pass.colorAttachments[1].clearColor = MTLClearColorMake(0, 0, 0, 0)
            pass.colorAttachments[1].storeAction = .store
        }
        for (offset, texture) in receiverPlanes.enumerated() {
            let attachment = pass.colorAttachments[offset + 2]!
            attachment.texture = texture
            attachment.loadAction = first != 0 && erase == 0 ? .clear : .load
            attachment.clearColor = MTLClearColorMake(0, 0, 0, 0)
            attachment.storeAction = .store
        }
        pass.depthAttachment.texture = depth
        pass.depthAttachment.loadAction = clearDepth != 0 ? .clear : .load
        pass.depthAttachment.clearDepth = depthValue
        pass.depthAttachment.storeAction = .store
        guard let encoder = command.makeRenderCommandEncoder(descriptor: pass) else { return nil }
        encoder.label = erase != 0 ? "CUTOUT receiver mask" : "Sparse SOLID receiver gather"
        encoder.setViewport(MTLViewport(originX: 0, originY: 0, width: width, height: height, znear: 0, zfar: 1))
        return Unmanaged.passRetained(encoder as AnyObject).toOpaque()
    }
}
