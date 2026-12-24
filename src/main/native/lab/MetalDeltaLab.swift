import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

// MARK: Opt-in restricted signed-metal lab ABI; no ordinary renderer caller.
@_cdecl("metallum_metal_delta_lab_make_render_encoder")
public func metallum_metal_delta_lab_make_render_encoder(
    _ commandBuffer: MTLCommandBuffer,
    _ colorTexture: MTLTexture?,
    _ semanticTexture: MTLTexture?,
    _ depthTexture: MTLTexture?,
    _ ownerHandle: UnsafeMutableRawPointer?,
    _ viewportWidth: Double,
    _ viewportHeight: Double,
    _ colorLoadAction: Int32,
    _ clearColorRed: Float,
    _ clearColorGreen: Float,
    _ clearColorBlue: Float,
    _ clearColorAlpha: Float,
    _ clearSemanticEnabled: Int32,
    _ clearDepthEnabled: Int32,
    _ clearDepth: Double,
    _ gpuTimingStageId: Int32,
    _ clearSidecars: Int32
) -> UnsafeMutableRawPointer? {
    return autoreleasepool {
        guard MetallumMetalDeltaLabOwner.enabled,
              let owner = metalDeltaLabOwner(ownerHandle), let colorTexture,
              let depthTexture, colorTexture.pixelFormat == .rgba16Float,
              colorTexture.width == owner.delta.width, colorTexture.height == owner.delta.height,
              depthTexture.width == colorTexture.width, depthTexture.height == colorTexture.height,
              colorTexture.sampleCount == 1, depthTexture.sampleCount == 1,
              viewportWidth.isFinite, viewportHeight.isFinite,
              viewportWidth == Double(colorTexture.width), viewportHeight == Double(colorTexture.height),
              colorTexture.usage.contains(.renderTarget), depthTexture.usage.contains(.renderTarget),
              objectAddress(colorTexture.device) == objectAddress(commandBuffer.device),
              objectAddress(depthTexture.device) == objectAddress(commandBuffer.device),
              objectAddress(commandBuffer.commandQueue) == owner.queueAddress,
              let frame = metalDeltaLabFrame(owner, commandBuffer, colorTexture, depthTexture),
              clearSidecars == (frame.passes == 0 ? 1 : 0), !frame.refused,
              !frame.encoded, frame.parameters == nil else { return nil }
        if let semanticTexture {
            guard semanticTexture.width == colorTexture.width, semanticTexture.height == colorTexture.height,
                  semanticTexture.sampleCount == 1, semanticTexture.usage.contains(.renderTarget),
                  objectAddress(semanticTexture.device) == objectAddress(commandBuffer.device) else {
                frame.refused = true; return nil
            }
        }
        // A later color/depth reset destroys the destination provenance of existing sidecars.
        // An ordinary clearDraw also requires caller cancellation before issuing the clear.
        guard frame.passes == 0 || (colorLoadAction == 0 && clearDepthEnabled == 0) else {
            frame.refused = true; return nil
        }
        let depthFormat = depthTexture.pixelFormat
        let stencilFormat = stencilPixelFormat(for: depthFormat)

        let renderPass = MTLRenderPassDescriptor()
        do {
            renderPass.colorAttachments[0].texture = colorTexture
            if colorLoadAction == 1 {
                renderPass.colorAttachments[0].loadAction = .clear
                renderPass.colorAttachments[0].clearColor = makeClearColor(red: clearColorRed, green: clearColorGreen, blue: clearColorBlue, alpha: clearColorAlpha)
            } else if colorLoadAction == 0 {
                renderPass.colorAttachments[0].loadAction = .load
            } else if colorLoadAction == 2 {
                renderPass.colorAttachments[0].loadAction = .dontCare
            } else {
                return nil
            }
            renderPass.colorAttachments[0].storeAction = .store
        }

        if let semanticTexture {
            renderPass.colorAttachments[1].texture = semanticTexture
            renderPass.colorAttachments[1].loadAction = clearSemanticEnabled != 0 ? .clear : .load
            renderPass.colorAttachments[1].clearColor = MTLClearColorMake(0.0, 0.0, 0.0, 0.0)
            renderPass.colorAttachments[1].storeAction = .store
        }

        do {
            renderPass.depthAttachment.texture = depthTexture
            renderPass.depthAttachment.loadAction = clearDepthEnabled != 0 ? .clear : .load
            renderPass.depthAttachment.clearDepth = clearDepth
            renderPass.depthAttachment.storeAction = .store
            if stencilFormat != .invalid {
                renderPass.stencilAttachment.texture = depthTexture
                renderPass.stencilAttachment.loadAction = .dontCare
                renderPass.stencilAttachment.storeAction = .dontCare
            }
        }

        for (index, texture) in [(2, owner.delta), (3, owner.guide)] {
            renderPass.colorAttachments[index].texture = texture
            renderPass.colorAttachments[index].loadAction = clearSidecars == 1 ? .clear : .load
            renderPass.colorAttachments[index].clearColor = MTLClearColorMake(0, 0, 0, 0)
            renderPass.colorAttachments[index].storeAction = .store
        }

        attachGpuTiming(
            renderPass,
            commandBuffer: commandBuffer,
            stage: MetallumGpuTimingStage.fromJavaId(gpuTimingStageId)
        )

        guard let encoder = trackedMakeRenderCommandEncoder(commandBuffer, descriptor: renderPass) else {
            return nil
        }
        encoder.setViewport(MTLViewport(originX: 0.0, originY: 0.0, width: viewportWidth, height: viewportHeight, znear: 0.0, zfar: 1.0))
        frame.passes += 1 // Only successful stored MRT passes count as producer coverage.
        return retainedPointer(encoder)
    }
}




// Included verbatim in MetallumNative.swift. SOURCE ONLY; requires future native/Metal checks.
private final class MetallumMetalDeltaLabOwner {
    // Runtime enablement is issued by the Geometry-mode Java path only. Java still checks
    // native symbols, Metal tier/device, exact resources, scene formats and current coverage.
    static let enabled = true
    static let lock = NSLock()
    static var reservedBytes = 0
    static var reservedOwners = 0
    static var probeCompletions = 0
    static var probeEncodedCompletions = 0
    static let probeEnabled = ProcessInfo.processInfo.environment["METALLUM_METAL_DELTA_PROBE"] == "1"
    static let maximumBytes = 32 * 1024 * 1024
    let delta: MTLTexture
    let guide: MTLTexture
    let filtered: MTLTexture
    let filter: MTLComputePipelineState
    let replace: MTLComputePipelineState
    let queueAddress: UInt
    let bytes: Int
    var handleAddress: UInt = 0
    init(delta: MTLTexture, guide: MTLTexture, filtered: MTLTexture,
         filter: MTLComputePipelineState, replace: MTLComputePipelineState,
         queue: MTLCommandQueue, bytes: Int) {
        self.delta = delta; self.guide = guide; self.filtered = filtered
        self.filter = filter; self.replace = replace
        self.queueAddress = objectAddress(queue); self.bytes = bytes
    }
    deinit {
        Self.lock.lock()
        Self.reservedBytes -= bytes
        Self.reservedOwners -= 1
        metalDeltaLabOwners.removeValue(forKey: handleAddress)
        Self.lock.unlock()
    }
}
private final class MetallumMetalDeltaLabWeakOwner {
    weak var owner: MetallumMetalDeltaLabOwner?
    init(_ owner: MetallumMetalDeltaLabOwner) { self.owner = owner }
}
private final class MetallumMetalDeltaLabFrame {
    let owner: MetallumMetalDeltaLabOwner
    let scene: MTLTexture
    let depth: MTLTexture
    var passes = 0
    var refused = false
    var encoded = false
    var parameters: MTLBuffer?
    var offset = 0
    var sourceEpoch: UInt64 = 0
    var coverageEpoch: UInt64 = 0 // Root-attested renderer generation; never a Geometry source epoch.
    init(_ owner: MetallumMetalDeltaLabOwner, _ scene: MTLTexture, _ depth: MTLTexture) {
        self.owner = owner; self.scene = scene; self.depth = depth
    }
}
// Shared-buffer range ownership is acquired BEFORE CPU packet writes, not only at HDR seal.
private final class MetallumMetalDeltaLabParameterLease {
    let owner: MetallumMetalDeltaLabOwner
    let parameters: MTLBuffer
    let offset: Int
    let sourceEpoch: UInt64
    init(_ owner: MetallumMetalDeltaLabOwner, _ parameters: MTLBuffer, _ offset: Int, _ epoch: UInt64) {
        self.owner = owner; self.parameters = parameters; self.offset = offset; self.sourceEpoch = epoch
    }
}
private var metalDeltaLabParameterLeases: [UInt: MetallumMetalDeltaLabParameterLease] = [:]

@_cdecl("metallum_metal_delta_lab_reserve_parameters_v4")
public func metallum_metal_delta_lab_reserve_parameters_v4(
    _ ownerHandle: UnsafeMutableRawPointer?, _ commandBuffer: MTLCommandBuffer,
    _ parameterHandle: UnsafeMutableRawPointer?, _ offset: UInt64, _ sourceEpoch: UInt64
) -> UnsafeMutableRawPointer? {
    guard MetallumMetalDeltaLabOwner.enabled, sourceEpoch > 0, commandBuffer.status == .notEnqueued,
          let owner = metalDeltaLabOwner(ownerHandle),
          objectAddress(commandBuffer.commandQueue) == owner.queueAddress,
          let parameters = MetallumBufferHandleRegistry.shared.resolveForEncoding(parameterHandle),
          parameters.storageMode == .shared, offset % 16 == 0,
          offset <= UInt64(parameters.length), UInt64(parameters.length) - offset >= 160,
          objectAddress(parameters.device) == objectAddress(commandBuffer.device) else { return nil }
    let key = objectAddress(commandBuffer)
    MetallumMetalDeltaLabOwner.lock.lock()
    guard let frame = metalDeltaLabFrames[key], frame.owner === owner,
          frame.coverageEpoch > 0, frame.passes > 0, !frame.refused,
          !frame.encoded, frame.parameters == nil, frame.sourceEpoch == 0,
          metalDeltaLabParameterLeases.count < 3, metalDeltaLabParameterLeases[key] == nil,
          !metalDeltaLabParameterLeases.values.contains(where: {
              objectAddress($0.parameters) == objectAddress(parameters)
                  && $0.offset < Int(offset) + 160 && Int(offset) < $0.offset + 160
          }), !metalDeltaLabFrames.values.contains(where: {
              $0.parameters.map { objectAddress($0) == objectAddress(parameters) } == true
                  && $0.offset < Int(offset) + 160 && Int(offset) < $0.offset + 160
          }) else { MetallumMetalDeltaLabOwner.lock.unlock(); return nil }
    let lease = MetallumMetalDeltaLabParameterLease(owner, parameters, Int(offset), sourceEpoch)
    metalDeltaLabParameterLeases[key] = lease
    frame.sourceEpoch = sourceEpoch // First Geometry authority joins an already covered sky prefix.
    MetallumMetalDeltaLabOwner.lock.unlock()
    commandBuffer.addCompletedHandler { [lease] _ in
        MetallumMetalDeltaLabOwner.lock.lock()
        if metalDeltaLabParameterLeases[key] === lease { metalDeltaLabParameterLeases.removeValue(forKey: key) }
        MetallumMetalDeltaLabOwner.lock.unlock()
    }
    // Only this successful call publishes writable CPU contents. The caller writes exactly160B
    // once, then treats them as immutable. Cancelled frames still submit their CB for retirement.
    let contents = parameters.contents().advanced(by: Int(offset))
    // Only after exclusive acquisition: an omitted/failed writer must not qualify stale matrix
    // contents from an older submit whose geometry generation happened to remain unchanged.
    contents.initializeMemory(as: UInt8.self, repeating: 0, count: 160)
    return contents
}

// At most three owners and three in-flight frame records globally. No frame MTLBuffer allocation.
private var metalDeltaLabOwners: [UInt: MetallumMetalDeltaLabWeakOwner] = [:]
private var metalDeltaLabFrames: [UInt: MetallumMetalDeltaLabFrame] = [:]
private func metalDeltaLabOwner(_ handle: UnsafeMutableRawPointer?) -> MetallumMetalDeltaLabOwner? {
    guard let handle else { return nil }
    MetallumMetalDeltaLabOwner.lock.lock()
    defer { MetallumMetalDeltaLabOwner.lock.unlock() }
    return metalDeltaLabOwners[UInt(bitPattern: handle)]?.owner
}
private func metalDeltaLabFrame(_ owner: MetallumMetalDeltaLabOwner, _ commandBuffer: MTLCommandBuffer,
                               _ scene: MTLTexture, _ depth: MTLTexture,
                               coverageEpoch: UInt64 = 0, requireNew: Bool = false) -> MetallumMetalDeltaLabFrame? {
    let key = objectAddress(commandBuffer)
    MetallumMetalDeltaLabOwner.lock.lock()
    if let frame = metalDeltaLabFrames[key] {
        MetallumMetalDeltaLabOwner.lock.unlock()
        return !requireNew && frame.owner === owner && objectAddress(frame.scene) == objectAddress(scene)
            && objectAddress(frame.depth) == objectAddress(depth) ? frame : nil
    }
    let lease = metalDeltaLabParameterLeases[key]
    guard metalDeltaLabFrames.count < 3, requireNew, coverageEpoch > 0, lease == nil
    else { MetallumMetalDeltaLabOwner.lock.unlock(); return nil }
    let frame = MetallumMetalDeltaLabFrame(owner, scene, depth)
    frame.sourceEpoch = 0 // Only the later v4 lease join may attach a Geometry source.
    frame.coverageEpoch = coverageEpoch
    metalDeltaLabFrames[key] = frame
    MetallumMetalDeltaLabOwner.lock.unlock()
    // A single completion capture pins owner + all sidecars through submitted GPU work.
    commandBuffer.addCompletedHandler { [frame] completed in
        MetallumMetalDeltaLabOwner.lock.lock()
        if metalDeltaLabFrames[key] === frame { metalDeltaLabFrames.removeValue(forKey: key) }
        MetallumMetalDeltaLabOwner.probeCompletions += 1
        let count = MetallumMetalDeltaLabOwner.probeCompletions
        if frame.encoded { MetallumMetalDeltaLabOwner.probeEncodedCompletions += 1 }
        let encodedCount = MetallumMetalDeltaLabOwner.probeEncodedCompletions
        let reserved = MetallumMetalDeltaLabOwner.reservedBytes
        let owners = MetallumMetalDeltaLabOwner.reservedOwners
        MetallumMetalDeltaLabOwner.lock.unlock()
        if MetallumMetalDeltaLabOwner.probeEnabled && (count == 1 || count % 60 == 0 || (frame.encoded && encodedCount == 1) || completed.error != nil) {
            // Actual completed-command-buffer facts, not image/source-authority acceptance.
            print("SIGNED_METAL_GAME_NATIVE completed=\(count) encoded_completions=\(encodedCount) coverage_epoch=\(frame.coverageEpoch) source_epoch=\(frame.sourceEpoch) passes=\(frame.passes) prepared=\(frame.parameters != nil) encoded=\(frame.encoded) refused=\(frame.refused) status=\(completed.status.rawValue) completed_ok=\(completed.status == .completed && completed.error == nil) error=\(completed.error?.localizedDescription ?? "none") reserved_bytes=\(reserved) owners=\(owners) qualified=false")
        }
    }
    return frame
}

// Coverage begins BEFORE sky/clear/terrain. It allocates no packet and writes no mapped source.
// Only ZERO_ONLY draws are allowed by Java until actual Geometry descriptors can acquire the
// existing v4 BEFORE-write lease. A coverage-only frame can never pass prepare_before_hdr_v4.
@_cdecl("metallum_metal_delta_lab_begin_coverage_v5")
public func metallum_metal_delta_lab_begin_coverage_v5(
    _ ownerHandle: UnsafeMutableRawPointer?, _ commandBuffer: MTLCommandBuffer,
    _ scene: MTLTexture, _ depth: MTLTexture, _ generationEpoch: UInt64
) -> Int32 {
    guard MetallumMetalDeltaLabOwner.enabled, generationEpoch > 0,
          commandBuffer.status == .notEnqueued, let owner = metalDeltaLabOwner(ownerHandle),
          objectAddress(commandBuffer.commandQueue) == owner.queueAddress,
          scene.pixelFormat == .rgba16Float, scene.sampleCount == 1, depth.sampleCount == 1,
          depth.pixelFormat == .depth32Float || depth.pixelFormat == .depth32Float_stencil8,
          scene.width == owner.delta.width, scene.height == owner.delta.height,
          depth.width == scene.width, depth.height == scene.height,
          scene.usage.contains([.renderTarget, .shaderRead, .shaderWrite]),
          depth.usage.contains([.renderTarget, .shaderRead]),
          objectAddress(scene.device) == objectAddress(commandBuffer.device),
          objectAddress(depth.device) == objectAddress(commandBuffer.device),
          let frame = metalDeltaLabFrame(owner, commandBuffer, scene, depth,
                  coverageEpoch: generationEpoch, requireNew: true),
          frame.sourceEpoch == 0, frame.parameters == nil else { return 0 }
    return 1
}

@_cdecl("metallum_metal_delta_lab_supports_primary_scene")
public func metallum_metal_delta_lab_supports_primary_scene(_ rawDevice: UnsafeMutableRawPointer?) -> Int32 {
    guard MetallumMetalDeltaLabOwner.enabled, let rawDevice,
          let device = Unmanaged<AnyObject>.fromOpaque(rawDevice).takeUnretainedValue() as? MTLDevice,
          device.readWriteTextureSupport == .tier2 else { return 0 }
    return 1
}

@_cdecl("metallum_metal_delta_lab_create_owner")
public func metallum_metal_delta_lab_create_owner(
    _ queue: MTLCommandQueue, _ filterFunction: MTLFunction, _ replaceFunction: MTLFunction,
    _ width: Int32, _ height: Int32, _ certifiedContract: Int32
) -> UnsafeMutableRawPointer? {
    // Certification is a caller obligation, not a substitute for universal draw coverage proof.
    func refuse(_ reason: String) -> UnsafeMutableRawPointer? {
        if MetallumMetalDeltaLabOwner.probeEnabled {
            print("SIGNED_METAL_GAME_PROBE OWNER_REFUSED reason=\(reason) qualified=false")
        }
        return nil
    }
    guard MetallumMetalDeltaLabOwner.enabled, certifiedContract == 127,
          width > 0, height > 0, width <= 8192, height <= 8192,
          filterFunction.functionType == .kernel, replaceFunction.functionType == .kernel,
          filterFunction.name == "filterMetalDelta", replaceFunction.name == "replaceMetalDeltaBeforeHdr",
          objectAddress(filterFunction.device) == objectAddress(queue.device),
          objectAddress(replaceFunction.device) == objectAddress(queue.device),
          queue.device.readWriteTextureSupport == .tier2 else {
        return refuse("contract_or_function_or_device enabled=\(MetallumMetalDeltaLabOwner.enabled) certificate=\(certifiedContract) extent=\(width)x\(height) filter=\(filterFunction.name):\(filterFunction.functionType.rawValue) replace=\(replaceFunction.name):\(replaceFunction.functionType.rawValue) same_filter_device=\(objectAddress(filterFunction.device) == objectAddress(queue.device)) same_replace_device=\(objectAddress(replaceFunction.device) == objectAddress(queue.device)) device_addresses=\([objectAddress(queue.device), objectAddress(filterFunction.device), objectAddress(replaceFunction.device)]) device_registry_ids=\([queue.device.registryID, filterFunction.device.registryID, replaceFunction.device.registryID]) rw_tier=\(queue.device.readWriteTextureSupport.rawValue)")
    }
    let w = Int(width), h = Int(height)
    func descriptor(_ format: MTLPixelFormat, _ x: Int, _ y: Int, _ usage: MTLTextureUsage) -> MTLTextureDescriptor {
        let result = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: format, width: x, height: y, mipmapped: false)
        result.storageMode = .private; result.usage = usage; result.hazardTrackingMode = .tracked
        return result
    }
    let descriptors = [descriptor(.rgba16Float,w,h,[.renderTarget,.shaderRead]),
                       descriptor(.r16Uint,w,h,[.renderTarget,.shaderRead]),
                       descriptor(.rgba16Float,(w+3)/4,(h+3)/4,[.shaderRead,.shaderWrite])]
    // Standalone private render-target allocation can exceed heapTextureSizeAndAlign even
    // with one alignment page: M1Pro64x64 RGBA16F reported49152 vs heap+4KiB36992.
    // Reserve a conservative64KiB metadata allowance per texture BEFORE allocation.
    // Actual allocatedSize must STILL fit this reservation; all owners STILL share32MiB.
    let reservations = descriptors.map { d -> Int in
        let layout = queue.device.heapTextureSizeAndAlign(descriptor: d)
        return layout.size + max(layout.align, 64 * 1024)
    }
    let bytes = reservations.reduce(0,+)
    MetallumMetalDeltaLabOwner.lock.lock()
    guard MetallumMetalDeltaLabOwner.reservedOwners < 3, bytes <= MetallumMetalDeltaLabOwner.maximumBytes,
          bytes <= MetallumMetalDeltaLabOwner.maximumBytes - MetallumMetalDeltaLabOwner.reservedBytes else {
        let owners = MetallumMetalDeltaLabOwner.reservedOwners
        let reserved = MetallumMetalDeltaLabOwner.reservedBytes
        MetallumMetalDeltaLabOwner.lock.unlock()
        return refuse("budget requested=\(bytes) reserved=\(reserved) owners=\(owners)")
    }
    MetallumMetalDeltaLabOwner.reservedBytes += bytes
    MetallumMetalDeltaLabOwner.reservedOwners += 1
    MetallumMetalDeltaLabOwner.lock.unlock()
    var transferred = false
    defer {
        if !transferred {
            MetallumMetalDeltaLabOwner.lock.lock()
            MetallumMetalDeltaLabOwner.reservedBytes -= bytes
            MetallumMetalDeltaLabOwner.reservedOwners -= 1
            MetallumMetalDeltaLabOwner.lock.unlock()
        }
    }
    guard let delta = queue.device.makeTexture(descriptor: descriptors[0]),
          let guide = queue.device.makeTexture(descriptor: descriptors[1]),
          let filtered = queue.device.makeTexture(descriptor: descriptors[2])
        else { return refuse("texture_allocation reservations=\(reservations)") }
    guard delta.allocatedSize <= reservations[0], guide.allocatedSize <= reservations[1],
          filtered.allocatedSize <= reservations[2] else {
        return refuse("allocation_attestation actual=\([delta.allocatedSize, guide.allocatedSize, filtered.allocatedSize]) reserved=\(reservations)")
    }
    let filter: MTLComputePipelineState, replace: MTLComputePipelineState
    do {
        filter = try queue.device.makeComputePipelineState(function: filterFunction)
        replace = try queue.device.makeComputePipelineState(function: replaceFunction)
    } catch { return refuse("compute_PSO error=\(error)") }
    delta.label = "Metallum lab signed metal delta"; guide.label = "Metallum lab neutral metal guide"
    filtered.label = "Metallum lab quarter metal delta"
    let owner = MetallumMetalDeltaLabOwner(delta: delta,guide: guide,filtered: filtered,
        filter: filter,replace: replace,queue: queue,bytes: bytes)
    transferred = true // Owner deinit now owns the reservation even if pointer export fails.
    guard let handle = retainedPointer(owner) else { return nil }
    owner.handleAddress = UInt(bitPattern: handle)
    MetallumMetalDeltaLabOwner.lock.lock()
    metalDeltaLabOwners[owner.handleAddress] = MetallumMetalDeltaLabWeakOwner(owner)
    MetallumMetalDeltaLabOwner.lock.unlock()
    transferred = true
    return handle
}

// Cold explicit installer uses the same packaged metallib as the current native artifact.
// Missing current entries refuse; this path never compiles source during a world draw.
@_cdecl("metallum_metal_delta_lab_create_builtin_owner_v5")
public func metallum_metal_delta_lab_create_builtin_owner_v5(
    _ queue: MTLCommandQueue, _ width: Int32, _ height: Int32, _ certifiedContract: Int32
) -> UnsafeMutableRawPointer? {
    guard MetallumMetalDeltaLabOwner.enabled, certifiedContract == 127,
          let library = loadPrecompiledBuiltinShaderLibrary(device: queue.device),
          let filter = library.makeFunction(name: "filterMetalDelta"),
          let replace = library.makeFunction(name: "replaceMetalDeltaBeforeHdr") else { return nil }
    return metallum_metal_delta_lab_create_owner(queue, filter, replace, width, height, certifiedContract)
}

@_cdecl("metallum_metal_delta_lab_set_attachment_formats")
public func metallum_metal_delta_lab_set_attachment_formats(_ descriptor: MTLRenderPipelineDescriptor) -> Int32 {
    guard MetallumMetalDeltaLabOwner.enabled, descriptor.fragmentFunction != nil,
          let delta = descriptor.colorAttachments[2], let guide = descriptor.colorAttachments[3],
          delta.pixelFormat == .invalid, guide.pixelFormat == .invalid else { return 0 }
    delta.pixelFormat = .rgba16Float; delta.isBlendingEnabled = false; delta.writeMask = .all
    guide.pixelFormat = .r16Uint; guide.isBlendingEnabled = false; guide.writeMask = .red
    return 1
}

@_cdecl("metallum_metal_delta_lab_prepare_before_hdr_v4")
public func metallum_metal_delta_lab_prepare_before_hdr_v4(
    _ ownerHandle: UnsafeMutableRawPointer?, _ commandBuffer: MTLCommandBuffer,
    _ scene: MTLTexture, _ depth: MTLTexture, _ parameterHandle: UnsafeMutableRawPointer?,
    _ offset: UInt64, _ certifiedContract: Int32, _ sourceEncoding: Int32, _ outputMode: Int32,
    _ expectedSourceEpoch: UInt64
) -> Int32 {
    guard MetallumMetalDeltaLabOwner.enabled, certifiedContract == 127, sourceEncoding == 2,
          expectedSourceEpoch > 0,
          outputMode == 1 || outputMode == 2,
          let owner = metalDeltaLabOwner(ownerHandle),
          objectAddress(commandBuffer.commandQueue) == owner.queueAddress,
          scene.usage.contains(.shaderRead), scene.usage.contains(.shaderWrite),
          depth.usage.contains(.shaderRead), scene.pixelFormat == .rgba16Float,
          depth.pixelFormat == .depth32Float || depth.pixelFormat == .depth32Float_stencil8,
          let parameters = MetallumBufferHandleRegistry.shared.resolveForEncoding(parameterHandle),
          parameters.storageMode == .shared, offset % 16 == 0,
          offset <= UInt64(parameters.length), UInt64(parameters.length) - offset >= 160,
          objectAddress(parameters.device) == objectAddress(commandBuffer.device),
          objectAddress(scene.device) == objectAddress(commandBuffer.device),
          objectAddress(depth.device) == objectAddress(commandBuffer.device) else { return 0 }
    MetallumMetalDeltaLabOwner.lock.lock()
    defer { MetallumMetalDeltaLabOwner.lock.unlock() }
    guard let lease = metalDeltaLabParameterLeases[objectAddress(commandBuffer)], lease.owner === owner,
          objectAddress(lease.parameters) == objectAddress(parameters), lease.offset == Int(offset),
          lease.sourceEpoch == expectedSourceEpoch,
          let frame = metalDeltaLabFrames[objectAddress(commandBuffer)], frame.owner === owner,
          frame.sourceEpoch == expectedSourceEpoch,
          objectAddress(frame.scene) == objectAddress(scene), objectAddress(frame.depth) == objectAddress(depth),
          frame.passes > 0, !frame.refused, !frame.encoded, frame.parameters == nil,
          !metalDeltaLabFrames.values.contains(where: {
            $0 !== frame && $0.parameters.map { objectAddress($0) == objectAddress(parameters) } == true
                && $0.offset < Int(offset) + 160 && Int(offset) < $0.offset + 160
          }) else { return 0 }
    let bytes = parameters.contents().advanced(by: Int(offset))
    guard bytes.loadUnaligned(as: UInt32.self) == UInt32(scene.width),
          bytes.advanced(by:4).loadUnaligned(as: UInt32.self) == UInt32(scene.height),
          bytes.advanced(by:8).loadUnaligned(as: UInt32.self) == UInt32(owner.filtered.width),
          bytes.advanced(by:12).loadUnaligned(as: UInt32.self) == UInt32(owner.filtered.height),
          bytes.advanced(by:128).loadUnaligned(as: UInt64.self) == expectedSourceEpoch,
          bytes.advanced(by:128).loadUnaligned(as: UInt64.self) == bytes.advanced(by:136).loadUnaligned(as: UInt64.self),
          bytes.advanced(by:144).loadUnaligned(as: UInt32.self) == 1 else { return 0 }
    for wordOffset in stride(from: 16, to: 128, by: 4) {
        // The inverse/rotation and their padding must be finite before any GPU read.
        guard bytes.advanced(by: wordOffset).loadUnaligned(as: Float.self).isFinite else { return 0 }
    }
    frame.sourceEpoch = bytes.advanced(by:128).loadUnaligned(as: UInt64.self)
    frame.parameters = parameters; frame.offset = Int(offset)
    return 1
}

@_cdecl("metallum_metal_delta_lab_cancel_frame")
public func metallum_metal_delta_lab_cancel_frame(_ commandBuffer: MTLCommandBuffer) {
    guard MetallumMetalDeltaLabOwner.enabled else { return }
    MetallumMetalDeltaLabOwner.lock.lock()
    metalDeltaLabFrames[objectAddress(commandBuffer)]?.refused = true
    MetallumMetalDeltaLabOwner.lock.unlock()
}

// Explicit known world→hand seam only. Java closes/stores raster encoders and final v4 prepare
// before this call; the original hand-depth clear follows it in the SAME command buffer.
// This adds no texture/ring/history/CB or completion handler. Existing frames/leases retain pins.
// Exact producer-fence identity is guaranteed by the private Java encoder callsite, whose
// endEncoder updates and passes the same private fence. Native checks nonnull/same-device only;
// this raw ABI is not an independent producer-fence identity attestation.
@_cdecl("metallum_metal_delta_lab_resolve_before_hand_v1")
public func metallum_metal_delta_lab_resolve_before_hand_v1(
    _ ownerHandle: UnsafeMutableRawPointer?, _ commandBuffer: MTLCommandBuffer,
    _ scene: MTLTexture, _ depth: MTLTexture, _ fence: MTLFence?, _ expectedSourceEpoch: UInt64
) -> Int32 {
    guard MetallumMetalDeltaLabOwner.enabled, expectedSourceEpoch > 0,
          commandBuffer.status == .notEnqueued, let owner = metalDeltaLabOwner(ownerHandle),
          objectAddress(commandBuffer.commandQueue) == owner.queueAddress,
          let fence, objectAddress(fence.device) == objectAddress(commandBuffer.device) else { return 0 }
    MetallumMetalDeltaLabOwner.lock.lock()
    let frame = metalDeltaLabFrames[objectAddress(commandBuffer)]
    let lease = metalDeltaLabParameterLeases[objectAddress(commandBuffer)]
    let ready = frame.map { frame in
        frame.owner === owner && frame.coverageEpoch > 0 && frame.passes > 0
            && frame.sourceEpoch == expectedSourceEpoch && !frame.refused && !frame.encoded
            && objectAddress(frame.scene) == objectAddress(scene)
            && objectAddress(frame.depth) == objectAddress(depth)
            && frame.parameters != nil && lease.map { lease in
                lease.owner === owner && lease.sourceEpoch == expectedSourceEpoch
                    && frame.parameters.map { objectAddress($0) == objectAddress(lease.parameters) } == true
                    && frame.offset == lease.offset
            } == true
    } == true
    MetallumMetalDeltaLabOwner.lock.unlock()
    guard ready, let frame else { return 0 }
    // The SAME helper used by actual HDR, with unchanged kernels/admission stamp/barriers/fence.
    // It marks encoded only after both ordered dispatches have been queued; missing encoder
    // refuses before touching scene. GPU completion acceptance remains a separate measured fact.
    encodeMetalDeltaLabBeforeHdr(commandBuffer, scene, fence)
    return frame.encoded && !frame.refused ? 1 : 0
}

func encodeMetalDeltaLabBeforeHdr(_ commandBuffer: MTLCommandBuffer,
                                        _ scene: MTLTexture, _ fence: MTLFence?) {
    guard MetallumMetalDeltaLabOwner.enabled else { return }
    MetallumMetalDeltaLabOwner.lock.lock()
    let frame = metalDeltaLabFrames[objectAddress(commandBuffer)]
    MetallumMetalDeltaLabOwner.lock.unlock()
    guard let frame, objectAddress(frame.scene) == objectAddress(scene), !frame.encoded,
          !frame.refused, let parameters = frame.parameters else { return }
    // The persistent parameter range is immutable until this command buffer completes.
    // Recheck the CPU admission stamp at encoding; this does not permit reuse after dispatch.
    let bytes = parameters.contents().advanced(by: frame.offset)
    guard bytes.advanced(by:128).loadUnaligned(as: UInt64.self) == frame.sourceEpoch,
          bytes.advanced(by:136).loadUnaligned(as: UInt64.self) == frame.sourceEpoch,
          bytes.advanced(by:144).loadUnaligned(as: UInt32.self) == 1 else {
        frame.refused = true; return
    }
    // Producer raster pass stores sidecars; tracked resources + explicit fence order their reads.
    guard let encoder = trackedMakeComputeCommandEncoder(commandBuffer, descriptor: MTLComputePassDescriptor()) else {
        frame.refused = true; return
    }
    encoder.label = "Metallum restricted metal delta before HDR"
    if let fence { encoder.waitForFence(fence) }
    encoder.setComputePipelineState(frame.owner.filter)
    encoder.setTexture(frame.owner.delta,index:0); encoder.setTexture(frame.owner.guide,index:1)
    encoder.setTexture(frame.depth,index:2); encoder.setTexture(frame.owner.filtered,index:3)
    encoder.setBuffer(parameters,offset:frame.offset,index:0)
    let filterWidth = min(8,frame.owner.filter.threadExecutionWidth)
    let replaceWidth = min(8,frame.owner.replace.threadExecutionWidth)
    encoder.dispatchThreads(MTLSize(width:frame.owner.filtered.width,height:frame.owner.filtered.height,depth:1),
        threadsPerThreadgroup:MTLSize(width:filterWidth,height:1,depth:1))
    encoder.memoryBarrier(scope:.textures)
    encoder.setComputePipelineState(frame.owner.replace)
    encoder.setTexture(scene,index:0); encoder.setTexture(frame.owner.delta,index:1)
    encoder.setTexture(frame.owner.guide,index:2); encoder.setTexture(frame.owner.filtered,index:3)
    encoder.setTexture(frame.depth,index:4) // Consumer's guarded continuous quarter reconstruction.
    encoder.dispatchThreads(MTLSize(width:scene.width,height:scene.height,depth:1),
        threadsPerThreadgroup:MTLSize(width:replaceWidth,height:1,depth:1))
    encoder.memoryBarrier(scope:.textures)
    if let fence { encoder.updateFence(fence) }
    trackedEndEncoding(encoder)
    frame.encoded = true // Every later HDR reader sees this same correction, never double replacement.
}
