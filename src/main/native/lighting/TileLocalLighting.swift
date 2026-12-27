import Foundation
import Metal

// These objects use the bridge's registered, retained handles. Metal renders
// the receiver planes in one encoder and discards them at its end.
private enum TileLightingError: Error {
    case unavailable
}

private func tileObject<T: AnyObject>(_ handle: UnsafeMutableRawPointer?) -> T? {
    guard let handle else { return nil }
    return BindingResourceRegistry.shared.resolve(UInt64(UInt(bitPattern: handle))) as? T
}

private final class TileLightingPipelines {
    let device: MTLDevice
    let plain: MTLRenderPipelineState
    let reactive: MTLRenderPipelineState
    let depth: MTLDepthStencilState

    init(device: MTLDevice) throws {
        guard device.supportsFamily(.apple7),
              let library = metallumResolveNativeTerrainShaders(
                device: device, entry: "terrain_tile_lighting_vertex", pairedEntry: "terrain_tile_lighting_fragment"),
              let vertex = library.makeFunction(name: "terrain_tile_lighting_vertex"),
              let fragment = library.makeFunction(name: "terrain_tile_lighting_fragment"),
              let depth = ensureDepthStencilState(device: device, compareOp: .always, writeDepth: false)
        else { throw TileLightingError.unavailable }
        self.device = device
        self.depth = depth
        let pipeline = MTLRenderPipelineDescriptor()
        pipeline.label = "Terrain tile lighting"
        pipeline.vertexFunction = vertex
        pipeline.fragmentFunction = fragment
        pipeline.depthAttachmentPixelFormat = .depth32Float
        pipeline.colorAttachments[0].pixelFormat = .rgba16Float
        for index in 2...4 {
            pipeline.colorAttachments[index].pixelFormat = .rgba32Float
            pipeline.colorAttachments[index].writeMask = []
        }
        plain = try device.makeRenderPipelineState(descriptor: pipeline)
        pipeline.colorAttachments[1].pixelFormat = .r8Unorm
        pipeline.colorAttachments[1].writeMask = []
        reactive = try device.makeRenderPipelineState(descriptor: pipeline)
    }
}

private final class TileLightingTargets {
    let pipelines: TileLightingPipelines
    let width: Int
    let height: Int
    let planes: [MTLTexture]
    weak var active: MTLRenderCommandEncoder?
    var reactive = false

    init(pipelines: TileLightingPipelines, width: Int, height: Int) throws {
        self.pipelines = pipelines
        self.width = width
        self.height = height
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: .rgba32Float, width: width, height: height, mipmapped: false
        )
        descriptor.usage = .renderTarget
        descriptor.storageMode = .memoryless
        planes = try (0..<3).map { _ in
            guard let plane = pipelines.device.makeTexture(descriptor: descriptor) else {
                throw TileLightingError.unavailable
            }
            return plane
        }
    }

    func matches(_ texture: MTLTexture, _ format: MTLPixelFormat) -> Bool {
        guard texture.device === pipelines.device, texture.textureType == .type2D,
              texture.pixelFormat == format, texture.sampleCount == 1 else { return false }
        // Dynamic Temporal reuses a display-sized reactive mask across scene sizes.
        if format == .r8Unorm {
            return texture.width >= width && texture.height >= height
        }
        return texture.width == width && texture.height == height
    }
}

@_cdecl("metallum_sparse_solid_tile_pipelines")
public func tileLightingPipelines(_ device: MTLDevice?) -> UnsafeMutableRawPointer? {
    guard let device else { return nil }
    do {
        return BindingResourceRegistry.shared.export(try TileLightingPipelines(device: device))
    } catch {
        NSLog("[metallum] Terrain tile lighting preflight declined: %@", String(describing: error))
        return nil
    }
}

@_cdecl("metallum_sparse_solid_tile_targets")
public func tileLightingTargets(
    _ pipelinesHandle: UnsafeMutableRawPointer?, _ color: MTLTexture?, _ depth: MTLTexture?
) -> UnsafeMutableRawPointer? {
    guard let pipelines: TileLightingPipelines = tileObject(pipelinesHandle),
          let color, let depth, color.device === pipelines.device, depth.device === pipelines.device,
          color.width == depth.width, color.height == depth.height, color.width > 0, color.height > 0,
          color.pixelFormat == .rgba16Float, depth.pixelFormat == .depth32Float,
          color.textureType == .type2D, depth.textureType == .type2D,
          color.sampleCount == 1, depth.sampleCount == 1 else { return nil }
    do {
        let targets = try TileLightingTargets(pipelines: pipelines, width: color.width, height: color.height)
        return BindingResourceRegistry.shared.export(targets)
    } catch {
        NSLog("[metallum] Cannot allocate terrain tile attachments: %@", String(describing: error))
        return nil
    }
}

@_cdecl("metallum_sparse_solid_tile_formats")
public func tileLightingFormats(_ descriptor: MTLRenderPipelineDescriptor?) -> Int32 {
    guard let descriptor else { return 0 }
    for index in 2...4 {
        guard let attachment = descriptor.colorAttachments[index] else { return 0 }
        attachment.pixelFormat = .rgba32Float
        attachment.isBlendingEnabled = false
        attachment.writeMask = .all
    }
    return 1
}

@_cdecl("metallum_sparse_solid_tile_begin")
public func tileLightingBegin(
    _ targetsHandle: UnsafeMutableRawPointer?, _ commandBuffer: MTLCommandBuffer?,
    _ color: MTLTexture?, _ mask: MTLTexture?, _ depth: MTLTexture?,
    _ colorLoad: Int32, _ red: Float, _ green: Float, _ blue: Float, _ alpha: Float,
    _ clearMask: Int32, _ clearDepth: Int32, _ depthValue: Double, _ timingStage: Int32
) -> UnsafeMutableRawPointer? {
    guard let targets: TileLightingTargets = tileObject(targetsHandle),
          let commandBuffer, commandBuffer.device === targets.pipelines.device,
          (0...1).contains(colorLoad), (0...1).contains(clearMask), (0...1).contains(clearDepth),
          targets.active == nil, let color, targets.matches(color, .rgba16Float),
          let depth, targets.matches(depth, .depth32Float) else { return nil }
    let pass = MTLRenderPassDescriptor()
    pass.renderTargetWidth = targets.width
    pass.renderTargetHeight = targets.height
    pass.colorAttachments[0].texture = color
    pass.colorAttachments[0].loadAction = colorLoad == 1 ? .clear : .load
    pass.colorAttachments[0].clearColor = MTLClearColorMake(Double(red), Double(green), Double(blue), Double(alpha))
    pass.colorAttachments[0].storeAction = .store
    if let mask {
        guard targets.matches(mask, .r8Unorm) else { return nil }
        pass.colorAttachments[1].texture = mask
        pass.colorAttachments[1].loadAction = clearMask == 0 ? .load : .clear
        pass.colorAttachments[1].clearColor = MTLClearColorMake(0, 0, 0, 0)
        pass.colorAttachments[1].storeAction = .store
    }
    for (index, plane) in targets.planes.enumerated() {
        guard let target = pass.colorAttachments[2 + index] else { return nil }
        target.texture = plane
        target.loadAction = .clear
        target.clearColor = MTLClearColorMake(0, 0, 0, 0)
        target.storeAction = .dontCare
    }
    pass.depthAttachment.texture = depth
    pass.depthAttachment.loadAction = clearDepth == 0 ? .load : .clear
    pass.depthAttachment.clearDepth = depthValue
    pass.depthAttachment.storeAction = .store
    attachGpuTiming(pass, commandBuffer: commandBuffer, stage: MetallumGpuTimingStage.fromJavaId(timingStage))
    guard let encoder = trackedMakeRenderCommandEncoder(commandBuffer, descriptor: pass) else { return nil }
    encoder.label = "Terrain and tile lighting"
    targets.active = encoder
    targets.reactive = mask != nil
    return retainedPointer(encoder as AnyObject)
}

@_cdecl("metallum_sparse_solid_tile_resolve")
public func tileLightingResolve(
    _ targetsHandle: UnsafeMutableRawPointer?, _ encoder: MTLRenderCommandEncoder?
) -> Int32 {
    guard let targets: TileLightingTargets = tileObject(targetsHandle) else { return -1 }
    guard let encoder, targets.active === encoder else { return -2 }
    let states = targets.pipelines
    encoder.setRenderPipelineState(targets.reactive ? states.reactive : states.plain)
    encoder.setDepthStencilState(states.depth)
    encoder.setCullMode(.none)
    encoder.setTriangleFillMode(.fill)
    encoder.setViewport(MTLViewport(originX: 0, originY: 0, width: Double(targets.width),
                                   height: Double(targets.height), znear: 0, zfar: 1))
    encoder.setScissorRect(MTLScissorRect(x: 0, y: 0, width: targets.width, height: targets.height))
    encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
    targets.active = nil
    return 1
}
