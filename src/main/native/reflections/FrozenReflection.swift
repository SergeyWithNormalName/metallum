import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

// MARK: - Frozen real-world reflection prototype

private let frozenReflectionSourceEdge = 64
private let frozenReflectionSpanBlocks: Int32 = 128
private let frozenReflectionMipLevels = 6
private let frozenReflectionRadianceBytesPerVoxel = 4 * MemoryLayout<UInt16>.size
private let frozenReflectionRadianceBytesPerRow = 512 // 64 * 8 bytes, already 256-aligned
private let frozenReflectionValidityBytesPerRow = 256

// The Java layout is deliberately explicit: Int32 plus four bytes of padding before UInt64.
// Keep these offsets synchronized with RadianceGpuResources.GpuStats.
public struct MetallumFrozenReflectionStats {
    public var ready: Int32
    public var padding0: Int32 = 0
    public var worldGeneration: UInt64
    public var persistentBytes: UInt64
    public var uploadCount: UInt64
    public var sourceMipBuildCount: UInt64
    public var originX: Int32
    public var originY: Int32
    public var originZ: Int32
    public var traceReady: Int32
    public var auxiliaryBytes: UInt64
    public var auxiliaryBuildCount: UInt64
    public var auxiliaryMipBuildCount: UInt64
    public var preparationGpuNanoseconds: UInt64
    public var traceOriginX: Int32
    public var traceOriginY: Int32
    public var traceOriginZ: Int32
    public var buildInFlight: Int32
}

private final class MetallumFrozenReflectionContext {
    private let device: MTLDevice
    private let commandQueue: MTLCommandQueue
    private let sourceRadiance: MTLTexture
    private let sourceValidity: MTLTexture
    private let sourceRadianceMips: [MTLTexture]
    private let sourceValidityMips: [MTLTexture]
    private let vertexSampler: MTLSamplerState
    // CPU storage only. Each draw copies these bytes into its command encoder.
    private let parameters: MTLBuffer
    private let disabledParameters: MTLBuffer
    private let sourceMipPipeline: MTLComputePipelineState
    private let lock = NSLock()

    private var ready = false
    private var traceReady = false
    private var buildFailed = false
    private var buildInFlight = false
    private var worldGeneration: UInt64
    private var origin: (Int32, Int32, Int32) = (0, 0, 0)
    private var uploadCount: UInt64 = 0
    private var sourceMipBuildCount: UInt64 = 0
    private var preparationGpuNanoseconds: UInt64 = 0

    init?(device: MTLDevice, commandQueue: MTLCommandQueue, worldGeneration: UInt64) {
        self.device = device
        self.commandQueue = commandQueue
        self.worldGeneration = worldGeneration

        func textureDescriptor(_ format: MTLPixelFormat, edge: Int) -> MTLTextureDescriptor {
            let descriptor = MTLTextureDescriptor()
            descriptor.textureType = .type3D
            descriptor.pixelFormat = format
            descriptor.width = edge
            descriptor.height = edge
            descriptor.depth = edge
            descriptor.mipmapLevelCount = frozenReflectionMipLevels
            descriptor.usage = [.shaderRead, .shaderWrite]
            descriptor.storageMode = .private
            return descriptor
        }

        let sourceRadianceDescriptor = textureDescriptor(.rgba16Float, edge: frozenReflectionSourceEdge)
        let sourceValidityDescriptor = textureDescriptor(.r8Unorm, edge: frozenReflectionSourceEdge)
        guard let sourceRadiance = device.makeTexture(descriptor: sourceRadianceDescriptor),
              let sourceValidity = device.makeTexture(descriptor: sourceValidityDescriptor),
              let parameterBuffer = device.makeBuffer(length: 64, options: .storageModeShared),
              let disabledParameterBuffer = device.makeBuffer(
                    length: 64, options: .storageModeShared)
        else {
            return nil
        }
        sourceRadiance.label = "Metallum frozen reflection source radiance"
        sourceValidity.label = "Metallum frozen reflection source validity"
        parameterBuffer.label = "Metallum frozen reflection vertex parameters"
        disabledParameterBuffer.label = "Metallum frozen reflection disabled vertex parameters"
        memset(disabledParameterBuffer.contents(), 0, disabledParameterBuffer.length)

        var radianceMips: [MTLTexture] = []
        var validityMips: [MTLTexture] = []
        for mip in 0..<frozenReflectionMipLevels {
            guard let radianceView = sourceRadiance.makeTextureView(
                    pixelFormat: .rgba16Float, textureType: .type3D, levels: mip..<(mip + 1), slices: 0..<1),
                  let validityView = sourceValidity.makeTextureView(
                    pixelFormat: .r8Unorm, textureType: .type3D, levels: mip..<(mip + 1), slices: 0..<1)
            else {
                return nil
            }
            radianceMips.append(radianceView)
            validityMips.append(validityView)
        }

        let samplerDescriptor = MTLSamplerDescriptor()
        samplerDescriptor.minFilter = .linear
        samplerDescriptor.magFilter = .linear
        samplerDescriptor.mipFilter = .linear
        samplerDescriptor.sAddressMode = .clampToEdge
        samplerDescriptor.tAddressMode = .clampToEdge
        samplerDescriptor.rAddressMode = .clampToEdge
        guard let sampler = device.makeSamplerState(descriptor: samplerDescriptor) else {
            return nil
        }

        do {
            let library = try resolveBuiltinShaderLibrary(device: device, shaderSet: .radianceClipmap)
            guard let sourceMip = library.makeFunction(name: "metallum_radiance_downsample_mip") else {
                return nil
            }
            self.sourceMipPipeline = try device.makeComputePipelineState(function: sourceMip)
        } catch {
            NSLog("[metallum] frozen reflection pipeline creation failed: %@", String(describing: error))
            return nil
        }

        self.sourceRadiance = sourceRadiance
        self.sourceValidity = sourceValidity
        self.sourceRadianceMips = radianceMips
        self.sourceValidityMips = validityMips
        self.vertexSampler = sampler
        self.parameters = parameterBuffer
        self.disabledParameters = disabledParameterBuffer
        // The shader layout is enabled before Sodium has produced the first immutable field.
        // Keep every declared vertex resource bound in that interval and make the shader's
        // ready flag explicitly false, so the dynamic branch cannot sample the unpopulated
        // private source texture. Leaving this slot unbound is a Metal validation error
        // and can invalidate the complete Advanced terrain pass.
        writeVertexParameters(originX: 0, originY: 0, originZ: 0,
                ready: false, strength: 0.0, roughness: 0.0, contributionOnly: false)
    }

    func queueBuild(
        worldGeneration: UInt64,
        originX: Int32,
        originY: Int32,
        originZ: Int32,
        rgba: UnsafeRawPointer,
        validity: UnsafeRawPointer,
        strength: Float,
        roughness: Float,
        contributionOnly: Bool
    ) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard !buildInFlight else {
            NSLog("[metallum] frozen reflection build rejected: prior build is in flight")
            return false
        }
        guard let radianceStaging = device.makeBuffer(
                length: frozenReflectionRadianceBytesPerRow * frozenReflectionSourceEdge * frozenReflectionSourceEdge,
                options: .storageModeShared),
              let validityStaging = device.makeBuffer(
                length: frozenReflectionValidityBytesPerRow * frozenReflectionSourceEdge * frozenReflectionSourceEdge,
                options: .storageModeShared) else {
            NSLog("[metallum] frozen reflection build rejected: staging allocation failed")
            return false
        }
        guard let commandBuffer = commandQueue.makeCommandBuffer(),
              let blit = commandBuffer.makeBlitCommandEncoder() else {
            NSLog("[metallum] frozen reflection build rejected: command buffer or blit encoder unavailable")
            return false
        }

        // Buffer-to-texture copies require an aligned row pitch. Keep the Java snapshots compact,
        // then expand only these transient native staging buffers.
        let radianceDestination = radianceStaging.contents()
        let validityDestination = validityStaging.contents()
        for z in 0..<frozenReflectionSourceEdge {
            for y in 0..<frozenReflectionSourceEdge {
                // Java packs sourceIndex as ((y * edge + z) * edge + x), while Metal's
                // buffer-to-3D-texture layout advances rows in y and images in z. Preserve
                // world-space XYZ here; using the destination row for both sides transposes
                // Y/Z and makes upward reflection rays sample horizontal terrain slices.
                let destinationRow = z * frozenReflectionSourceEdge + y
                let sourceVoxelOffset = (y * frozenReflectionSourceEdge + z) * frozenReflectionSourceEdge
                memcpy(
                        radianceDestination.advanced(by: destinationRow * frozenReflectionRadianceBytesPerRow),
                        rgba.advanced(by: sourceVoxelOffset * frozenReflectionRadianceBytesPerVoxel),
                        frozenReflectionSourceEdge * frozenReflectionRadianceBytesPerVoxel)
                memcpy(
                        validityDestination.advanced(by: destinationRow * frozenReflectionValidityBytesPerRow),
                        validity.advanced(by: sourceVoxelOffset),
                        frozenReflectionSourceEdge)
            }
        }

        commandBuffer.label = "Metallum Frozen Reflection Build"
        blit.label = "Frozen reflection source upload"
        blit.copy(from: radianceStaging, sourceOffset: 0,
                sourceBytesPerRow: frozenReflectionRadianceBytesPerRow,
                sourceBytesPerImage: frozenReflectionRadianceBytesPerRow * frozenReflectionSourceEdge,
                sourceSize: MTLSize(width: frozenReflectionSourceEdge, height: frozenReflectionSourceEdge,
                        depth: frozenReflectionSourceEdge),
                to: sourceRadiance, destinationSlice: 0, destinationLevel: 0,
                destinationOrigin: MTLOrigin(x: 0, y: 0, z: 0))
        blit.copy(from: validityStaging, sourceOffset: 0,
                sourceBytesPerRow: frozenReflectionValidityBytesPerRow,
                sourceBytesPerImage: frozenReflectionValidityBytesPerRow * frozenReflectionSourceEdge,
                sourceSize: MTLSize(width: frozenReflectionSourceEdge, height: frozenReflectionSourceEdge,
                        depth: frozenReflectionSourceEdge),
                to: sourceValidity, destinationSlice: 0, destinationLevel: 0,
                destinationOrigin: MTLOrigin(x: 0, y: 0, z: 0))
        blit.endEncoding()

        for mip in 0..<(frozenReflectionMipLevels - 1) {
            guard let encoder = commandBuffer.makeComputeCommandEncoder() else {
                // The command buffer is local and uncommitted. Keep the last published field.
                NSLog("[metallum] frozen reflection build rejected: source mip encoder %d unavailable", mip)
                return false
            }
            let edge = frozenReflectionSourceEdge >> (mip + 1)
            encoder.setComputePipelineState(sourceMipPipeline)
            encoder.setTexture(sourceRadianceMips[mip], index: 0)
            encoder.setTexture(sourceValidityMips[mip], index: 1)
            encoder.setTexture(sourceRadianceMips[mip + 1], index: 2)
            encoder.setTexture(sourceValidityMips[mip + 1], index: 3)
            encoder.dispatchThreads(MTLSize(width: edge, height: edge, depth: edge),
                    threadsPerThreadgroup: MTLSize(width: min(8, edge), height: min(8, edge), depth: min(8, edge)))
            encoder.endEncoding()
        }

        self.ready = false
        self.traceReady = false
        self.buildFailed = false
        self.buildInFlight = true
        self.worldGeneration = worldGeneration
        self.origin = (originX, originY, originZ)

        commandBuffer.addCompletedHandler { [self, radianceStaging, validityStaging] completed in
            _ = radianceStaging
            _ = validityStaging
            lock.lock()
            defer { lock.unlock() }
            buildInFlight = false
            if completed.status == .completed {
                ready = true
                traceReady = true
                uploadCount &+= 1
                sourceMipBuildCount &+= 1
                let elapsed = max(0.0, completed.gpuEndTime - completed.gpuStartTime)
                preparationGpuNanoseconds = UInt64((elapsed * 1_000_000_000.0).rounded())
                writeVertexParameters(originX: originX, originY: originY, originZ: originZ,
                        ready: true, strength: strength, roughness: roughness, contributionOnly: contributionOnly)
            } else {
                buildFailed = true
                NSLog("[metallum] frozen reflection build failed: %@", String(describing: completed.error))
            }
        }
        commandBuffer.commit()
        return true
    }

    func bindVertexResources(
        _ encoder: MTLRenderCommandEncoder,
        contributionAllowed: Bool
    ) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        // Bind all declared slots even before the build completes. Zero parameters disable
        // sampling, and Metal copies the parameters so a later build cannot modify this draw.
        encoder.setVertexTexture(sourceRadiance, index: 10)
        encoder.setVertexSamplerState(vertexSampler, index: 10)
        let contributionReady = contributionAllowed && traceReady
        let snapshot = contributionReady ? parameters : disabledParameters
        encoder.setVertexBytes(snapshot.contents(), length: snapshot.length, index: 27)
        return contributionReady
    }

    /** 0 = pending/not built, 1 = exact build completed, -1 = asynchronous build failed. */
    func buildStatus() -> Int32 {
        lock.lock()
        defer { lock.unlock() }
        if buildFailed { return -1 }
        return traceReady ? 1 : 0
    }

    func stats() -> MetallumFrozenReflectionStats {
        lock.lock()
        defer { lock.unlock() }
        return MetallumFrozenReflectionStats(
                ready: ready ? 1 : 0,
                worldGeneration: worldGeneration,
            persistentBytes: UInt64(
                    sourceRadiance.allocatedSize + sourceValidity.allocatedSize
                            + parameters.allocatedSize + disabledParameters.allocatedSize),
                uploadCount: uploadCount,
                sourceMipBuildCount: sourceMipBuildCount,
                originX: origin.0, originY: origin.1, originZ: origin.2,
                traceReady: traceReady ? 1 : 0,
                auxiliaryBytes: 0,
                auxiliaryBuildCount: 0,
                auxiliaryMipBuildCount: 0,
                preparationGpuNanoseconds: preparationGpuNanoseconds,
                traceOriginX: origin.0, traceOriginY: origin.1, traceOriginZ: origin.2,
                buildInFlight: buildInFlight ? 1 : 0)
    }

    private func writeVertexParameters(
        originX: Int32, originY: Int32, originZ: Int32, ready: Bool,
        strength: Float, roughness: Float, contributionOnly: Bool
    ) {
        let raw = parameters.contents()
        raw.storeBytes(of: originX, toByteOffset: 0, as: Int32.self)
        raw.storeBytes(of: originY, toByteOffset: 4, as: Int32.self)
        raw.storeBytes(of: originZ, toByteOffset: 8, as: Int32.self)
        raw.storeBytes(of: frozenReflectionSpanBlocks, toByteOffset: 12, as: Int32.self)
        let inverseSpan = 1.0 / Float(frozenReflectionSpanBlocks)
        raw.storeBytes(of: inverseSpan, toByteOffset: 16, as: Float.self)
        raw.storeBytes(of: inverseSpan, toByteOffset: 20, as: Float.self)
        raw.storeBytes(of: inverseSpan, toByteOffset: 24, as: Float.self)
        raw.storeBytes(of: ready ? Float(1.0) : Float(0.0), toByteOffset: 28, as: Float.self)
        raw.storeBytes(of: strength, toByteOffset: 32, as: Float.self)
        raw.storeBytes(of: roughness, toByteOffset: 36, as: Float.self)
        raw.storeBytes(of: contributionOnly ? Float(1.0) : Float(0.0), toByteOffset: 40, as: Float.self)
        raw.storeBytes(of: Float(0.0), toByteOffset: 44, as: Float.self)
        raw.storeBytes(of: UInt64(0), toByteOffset: 48, as: UInt64.self)
        raw.storeBytes(of: UInt64(0), toByteOffset: 56, as: UInt64.self)
    }
}

@_cdecl("metallum_radiance_context_create")
public func metallum_radiance_context_create(
    _ rawDevice: UnsafeMutableRawPointer?, _ rawQueue: UnsafeMutableRawPointer?, _ worldGeneration: UInt64
) -> UnsafeMutableRawPointer? {
    autoreleasepool {
        guard let rawDevice, let rawQueue,
              let device = Unmanaged<AnyObject>.fromOpaque(rawDevice).takeUnretainedValue() as? MTLDevice,
              let queue = Unmanaged<AnyObject>.fromOpaque(rawQueue).takeUnretainedValue() as? MTLCommandQueue,
              let context = MetallumFrozenReflectionContext(device: device, commandQueue: queue, worldGeneration: worldGeneration)
        else { return nil }
        return Unmanaged.passRetained(context).toOpaque()
    }
}

@_cdecl("metallum_radiance_context_upload_source_frozen")
public func metallum_radiance_context_upload_source_frozen(
    _ rawContext: UnsafeMutableRawPointer?, _ worldGeneration: UInt64,
    _ originX: Int32, _ originY: Int32, _ originZ: Int32,
    _ rgba: UnsafeRawPointer?, _ validity: UnsafeRawPointer?,
    _ strength: Float, _ roughness: Float, _ contributionOnly: Int32
) -> Int32 {
    autoreleasepool {
        guard let rawContext, let rgba, let validity else {
            NSLog("[metallum] frozen reflection upload rejected: context=%@ rgba=%@ validity=%@",
                    rawContext == nil ? "nil" : "set", rgba == nil ? "nil" : "set", validity == nil ? "nil" : "set")
            return 0
        }
        let context = Unmanaged<MetallumFrozenReflectionContext>.fromOpaque(rawContext).takeUnretainedValue()
        return context.queueBuild(worldGeneration: worldGeneration, originX: originX, originY: originY, originZ: originZ,
                rgba: rgba, validity: validity, strength: strength, roughness: roughness,
                contributionOnly: contributionOnly != 0) ? 1 : 0
    }
}

@_cdecl("metallum_radiance_context_bind_vertex_resources")
public func metallum_radiance_context_bind_vertex_resources(
    _ rawContext: UnsafeMutableRawPointer?, _ rawEncoder: UnsafeMutableRawPointer?,
    _ contributionAllowed: Int32
) -> Int32 {
    autoreleasepool {
        guard let rawContext, let rawEncoder,
              let encoder = Unmanaged<AnyObject>.fromOpaque(rawEncoder).takeUnretainedValue() as? MTLRenderCommandEncoder
        else { return 0 }
        let context = Unmanaged<MetallumFrozenReflectionContext>.fromOpaque(rawContext).takeUnretainedValue()
        return context.bindVertexResources(
                encoder, contributionAllowed: contributionAllowed != 0) ? 1 : 0
    }
}

@_cdecl("metallum_radiance_context_get_stats")
public func metallum_radiance_context_get_stats(
    _ rawContext: UnsafeMutableRawPointer?, _ destination: UnsafeMutableRawPointer?
) -> Int32 {
    autoreleasepool {
        guard let rawContext, let destination else { return 0 }
        var snapshot = Unmanaged<MetallumFrozenReflectionContext>.fromOpaque(rawContext).takeUnretainedValue().stats()
        destination.copyMemory(from: &snapshot, byteCount: MemoryLayout<MetallumFrozenReflectionStats>.size)
        return 1
    }
}

@_cdecl("metallum_radiance_context_build_status")
public func metallum_radiance_context_build_status(_ rawContext: UnsafeMutableRawPointer?) -> Int32 {
    autoreleasepool {
        guard let rawContext else { return -1 }
        return Unmanaged<MetallumFrozenReflectionContext>.fromOpaque(rawContext)
                .takeUnretainedValue().buildStatus()
    }
}

@_cdecl("metallum_radiance_context_destroy")
public func metallum_radiance_context_destroy(_ rawContext: UnsafeMutableRawPointer?) {
    autoreleasepool {
        guard let rawContext else { return }
        _ = Unmanaged<MetallumFrozenReflectionContext>.fromOpaque(rawContext).takeRetainedValue()
    }
}
