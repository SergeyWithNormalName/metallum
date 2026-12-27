import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

@_cdecl("metallum_MTLVertexDescriptor_create")
public func metallum_MTLVertexDescriptor_create() -> UnsafeMutableRawPointer? {
    retainedPointer(MTLVertexDescriptor())
}

@_cdecl("metallum_MTLVertexDescriptor_setAttribute")
public func metallum_MTLVertexDescriptor_setAttribute(
    _ desc: MTLVertexDescriptor,
    _ index: Int,
    _ format: MTLVertexFormat,
    _ offset: Int,
    _ bufferIndex: Int
) {
    autoreleasepool {
        desc.attributes[index].format = format
        desc.attributes[index].offset = offset
        desc.attributes[index].bufferIndex = bufferIndex
    }
}

@_cdecl("metallum_MTLVertexDescriptor_setLayout")
public func metallum_MTLVertexDescriptor_setLayout(
    _ desc: MTLVertexDescriptor,
    _ bufferIndex: Int,
    _ stride: Int,
    _ stepFunction: MTLVertexStepFunction,
    _ stepRate: Int
) {
    autoreleasepool {
        desc.layouts[bufferIndex].stride = stride
        desc.layouts[bufferIndex].stepFunction = stepFunction
        desc.layouts[bufferIndex].stepRate = stepRate
    }
}

@_cdecl("metallum_MTLRenderPipelineDescriptor_create")
public func metallum_MTLRenderPipelineDescriptor_create() -> UnsafeMutableRawPointer? {
    retainedPointer(MTLRenderPipelineDescriptor())
}

@_cdecl("metallum_create_shader_function")
public func metallum_create_shader_function(
    _ device: MTLDevice,
    _ sourcePtr: UnsafePointer<CChar>?,
    _ entryPtr: UnsafePointer<CChar>?
) -> UnsafeMutableRawPointer? {
    return autoreleasepool { () -> UnsafeMutableRawPointer? in
        guard let entryPtr else {
            return nil
        }
        let entryName = String(cString: entryPtr)
        if let sourcePtr, sourcePtr.pointee != 0 {
            do {
                let library = try device.makeLibrary(source: String(cString: sourcePtr), options: nil)
                guard let function = library.makeFunction(name: entryName) else {
                    NSLog("[metallum] Failed to resolve MSL entry point '%s'", entryPtr)
                    return nil
                }
                return retainedPointer(function)
            } catch {
                NSLog("[metallum] Failed to compile MSL: %@", String(describing: error))
                return nil
            }
        }
        for set in MetallumBuiltinShaderSet.allCases {
            if let lib = try? resolveBuiltinShaderLibrary(device: device, shaderSet: set),
               let function = lib.makeFunction(name: entryName) {
                return retainedPointer(function)
            }
        }
        NSLog("[metallum] Built-in MSL entry point '%s' not found", entryPtr)
        return nil
    }
}

@_cdecl("metallum_create_terrain_shader_function_v1")
public func metallum_create_terrain_shader_function_v1(
    _ device: MTLDevice,
    _ entryPtr: UnsafePointer<CChar>?,
    _ features: UInt32,
    _ pass: UInt32,
    _ reflectionMode: UInt32
) -> UnsafeMutableRawPointer? {
    autoreleasepool {
        guard let entryPtr, pass <= 2 else { return nil }
        let entry = String(cString: entryPtr)
        guard entry.hasPrefix("terrain_"),
              let library = metallumResolveNativeTerrainShaders(device: device, entry: entry),
              let function = library.makeFunction(name: entry) else { return nil }
        if function.functionConstantsDictionary.isEmpty { return retainedPointer(function) }
        let constants = MTLFunctionConstantValues()
        for constant in function.functionConstantsDictionary.values {
            guard constant.type == .uint else {
                NSLog("[metallum] Terrain function %@ uses a non-uint constant at index %d", entry, constant.index)
                return nil
            }
            var value: UInt32
            switch constant.index {
            case 0: value = features
            case 1: value = pass
            case 2: value = reflectionMode
            default:
                NSLog("[metallum] Terrain function %@ uses an unknown constant at index %d", entry, constant.index)
                return nil
            }
            constants.setConstantValue(&value, type: .uint, index: constant.index)
        }
        do {
            return retainedPointer(try library.makeFunction(name: entry, constantValues: constants))
        } catch {
            NSLog("[metallum] Failed to specialize terrain function %@: %@", entry, String(describing: error))
            return nil
        }
    }
}

private final class MetallumLibraryBatchResults: @unchecked Sendable {
    private let lock = NSLock()
    private var functions: [MTLFunction?]

    init(count: Int) {
        functions = Array(repeating: nil, count: count)
    }

    func store(_ function: MTLFunction?, at index: Int) {
        lock.lock()
        functions[index] = function
        lock.unlock()
    }

    func result(at index: Int) -> MTLFunction? {
        lock.lock()
        defer { lock.unlock() }
        return functions[index]
    }
}

// Compiles at most four immutable MSL inputs. Java publishes function handles
// on the render thread after the compiler workers join.
@_cdecl("metallum_create_shader_functions_batch_v1")
public func metallum_create_shader_functions_batch_v1(
    _ device: MTLDevice,
    _ sourcePointers: UnsafePointer<UnsafePointer<CChar>?>?,
    _ entryPointers: UnsafePointer<UnsafePointer<CChar>?>?,
    _ count: Int32,
    _ output: UnsafeMutablePointer<UnsafeMutableRawPointer?>?
) -> Int32 {
    guard count >= 2, count <= 4, let sourcePointers, let entryPointers, let output else { return 0 }
    let size = Int(count)
    var sources: [String] = []
    var entries: [String] = []
    for index in 0..<size {
        guard let source = sourcePointers[index], source.pointee != 0,
              let entry = entryPointers[index], entry.pointee != 0 else { return 0 }
        sources.append(String(cString: source))
        entries.append(String(cString: entry))
    }
    let inputs = Array(zip(sources, entries))
    let results = MetallumLibraryBatchResults(count: size)
    DispatchQueue.concurrentPerform(iterations: size) { index in
        autoreleasepool {
            let (source, name) = inputs[index]
            do {
                let library = try device.makeLibrary(source: source, options: nil)
                results.store(library.makeFunction(name: name), at: index)
            } catch {
                NSLog("[metallum] Failed to compile batched MSL: %@", String(describing: error))
            }
        }
    }
    for index in 0..<size {
        output[index] = retainedPointer(results.result(at: index))
    }
    return 1
}

@_cdecl("metallum_local_god_ray_depth_reduction_pipeline_create")
public func metallum_local_god_ray_depth_reduction_pipeline_create(
    _ device: MTLDevice
) -> UnsafeMutableRawPointer? {
    autoreleasepool { () -> UnsafeMutableRawPointer? in
        guard let library = try? resolveBuiltinShaderLibrary(device: device, shaderSet: .hdrEffects),
              let function = library.makeFunction(name: "metallum_god_ray_local_depth_reduce_v1"),
              let pipeline = try? device.makeComputePipelineState(function: function) else {
            NSLog("[metallum] Failed to create local God-Ray exact depth reduction compute pipeline")
            return nil
        }
        return retainedPointer(pipeline)
    }
}

@_cdecl("metallum_local_god_ray_depth_reduction_encode")
public func metallum_local_god_ray_depth_reduction_encode(
    _ commandBuffer: MTLCommandBuffer,
    _ pipeline: MTLComputePipelineState,
    _ sourceDepth: MTLTexture,
    _ reducedDepth: MTLTexture,
    _ sourceWidth: UInt64,
    _ sourceHeight: UInt64,
    _ targetWidth: UInt64,
    _ targetHeight: UInt64,
    _ tileX: UInt64,
    _ tileY: UInt64,
    _ tileWidth: UInt64,
    _ tileHeight: UInt64
) -> Int32 {
    guard sourceDepth.pixelFormat == .depth32Float,
          reducedDepth.pixelFormat == .rgba32Uint,
          sourceWidth > 0, sourceHeight > 0, targetWidth > 0, targetHeight > 0,
          sourceDepth.width == Int(sourceWidth), sourceDepth.height == Int(sourceHeight),
          reducedDepth.width == Int(targetWidth), reducedDepth.height == Int(targetHeight),
          tileX <= targetWidth, tileY <= targetHeight,
          tileWidth > 0, tileHeight > 0,
          tileWidth <= targetWidth - tileX, tileHeight <= targetHeight - tileY,
          reducedDepth.usage.contains(.shaderWrite),
          pipeline.threadExecutionWidth <= 256,
          pipeline.maxTotalThreadsPerThreadgroup >= 256 else {
        return 0
    }
    let descriptor = MTLComputePassDescriptor()
    attachGpuTiming(descriptor, commandBuffer: commandBuffer, stage: .godRayLocal)
    guard let encoder = trackedMakeComputeCommandEncoder(commandBuffer, descriptor: descriptor) else {
        return 0
    }
    encoder.setComputePipelineState(pipeline)
    encoder.setTexture(sourceDepth, index: 0)
    encoder.setTexture(reducedDepth, index: 1)
    var dimensions = SIMD4<UInt32>(
        UInt32(sourceWidth), UInt32(sourceHeight), UInt32(targetWidth), UInt32(targetHeight)
    )
    var tileRegion = SIMD4<UInt32>(
        UInt32(tileX), UInt32(tileY), UInt32(tileWidth), UInt32(tileHeight)
    )
    encoder.setBytes(&dimensions, length: MemoryLayout<SIMD4<UInt32>>.size, index: 0)
    encoder.setBytes(&tileRegion, length: MemoryLayout<SIMD4<UInt32>>.size, index: 1)
    encoder.dispatchThreadgroups(
        MTLSize(width: Int(tileWidth), height: Int(tileHeight), depth: 1),
        threadsPerThreadgroup: MTLSize(width: 256, height: 1, depth: 1)
    )
    trackedEndEncoding(encoder)
    return 1
}

@_cdecl("metallum_MTLRenderPipelineDescriptor_setCompiledFunctions")
public func metallum_MTLRenderPipelineDescriptor_setCompiledFunctions(
    _ desc: MTLRenderPipelineDescriptor,
    _ vertexFunction: MTLFunction,
    _ fragmentFunction: MTLFunction
) {
    desc.vertexFunction = vertexFunction
    desc.fragmentFunction = fragmentFunction
}

@_cdecl("metallum_MTLRenderPipelineDescriptor_setVertexDescriptor")
public func metallum_MTLRenderPipelineDescriptor_setVertexDescriptor(
    _ desc: MTLRenderPipelineDescriptor,
    _ vertexDesc: MTLVertexDescriptor
) {
    desc.vertexDescriptor = vertexDesc
}

@_cdecl("metallum_MTLRenderPipelineDescriptor_setAttachmentFormats")
public func metallum_MTLRenderPipelineDescriptor_setAttachmentFormats(
    _ desc: MTLRenderPipelineDescriptor,
    _ colorFormat: MTLPixelFormat,
    _ semanticFormat: MTLPixelFormat,
    _ depthFormat: MTLPixelFormat,
    _ stencilFormat: MTLPixelFormat
) {
    autoreleasepool {
        guard
            let colorAttachment = desc.colorAttachments[0],
            let semanticAttachment = desc.colorAttachments[1]
        else {
            return
        }
        colorAttachment.pixelFormat = colorFormat
        semanticAttachment.pixelFormat = semanticFormat
        desc.depthAttachmentPixelFormat = depthFormat
        desc.stencilAttachmentPixelFormat = stencilFormat
    }
}

@_cdecl("metallum_MTLRenderPipelineDescriptor_setBlendState")
public func metallum_MTLRenderPipelineDescriptor_setBlendState(
    _ desc: MTLRenderPipelineDescriptor,
    _ attachmentIndex: Int32,
    _ enabled: Int32,
    _ srcRgb: MTLBlendFactor,
    _ dstRgb: MTLBlendFactor,
    _ opRgb: MTLBlendOperation,
    _ srcAlpha: MTLBlendFactor,
    _ dstAlpha: MTLBlendFactor,
    _ opAlpha: MTLBlendOperation,
    _ writeMask: MTLColorWriteMask
) {
    autoreleasepool {
        guard attachmentIndex >= 0, attachmentIndex < 8 else {
            return
        }
        guard let attachment = desc.colorAttachments[Int(attachmentIndex)] else {
            return
        }
        attachment.writeMask = writeMask
        if enabled != 0 {
            attachment.isBlendingEnabled = true
            attachment.sourceRGBBlendFactor = srcRgb
            attachment.destinationRGBBlendFactor = dstRgb
            attachment.rgbBlendOperation = opRgb
            attachment.sourceAlphaBlendFactor = srcAlpha
            attachment.destinationAlphaBlendFactor = dstAlpha
            attachment.alphaBlendOperation = opAlpha
        } else {
            attachment.isBlendingEnabled = false
        }
    }
}

// Scoped to the render-thread preflight. Driver callbacks are joined before the scope ends.
private final class MetallumPreflightArchive {
    let device: MTLDevice
    // A driver may accept new functions in an archive read from disk, then fail
    // serialization with "expecting 'fragment' stage". Keep readers immutable.
    let readers: [MTLBinaryArchive]
    let url: URL
    var additions: MTLBinaryArchive?
    var hits = 0
    var misses = 0
    var failures = 0
    var dirty = false

    init(device: MTLDevice, readers: [MTLBinaryArchive], url: URL) {
        self.device = device
        self.readers = readers
        self.url = url
    }
}
private var metallumPreflightArchive: MetallumPreflightArchive?

@_cdecl("metallum_preflight_binary_archive_begin_v1")
public func metallum_preflight_binary_archive_begin_v1(
    _ device: MTLDevice, _ path: UnsafePointer<CChar>?, _ fingerprint: UnsafePointer<CChar>?
) {
    metallumPreflightArchive = nil
    guard let path, let fingerprint else { return }
    let identity = String(cString: fingerprint)
    guard identity.count == 64, identity.allSatisfy({ $0.isHexDigit }) else { return }
    let os = ProcessInfo.processInfo.operatingSystemVersion
    let directory = URL(fileURLWithPath: String(cString: path), isDirectory: true)
    let osBuild = ProcessInfo.processInfo.operatingSystemVersionString
        .filter { $0.isASCII && ($0.isLetter || $0.isNumber) }
    #if arch(arm64)
    let architecture = "arm64"
    #else
    let architecture = "x86_64"
    #endif
    let model = device.name.filter { $0.isASCII && ($0.isLetter || $0.isNumber) }.prefix(64)
    let stem = "pso-v2-\(architecture)-\(osBuild)-\(identity)-\(model)-\(device.registryID)-\(os.majorVersion).\(os.minorVersion).\(os.patchVersion)"
    do {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        // Keep the cold-start archive and at most two sets of later misses.
        // When both supplements are full replace only the older supplement.
        var readers: [MTLBinaryArchive] = []
        var available: URL?
        var oldest: (url: URL, date: Date)?
        for suffix in ["", "-part1", "-part2"] {
            let url = directory.appendingPathComponent(stem + suffix + ".metallib")
            if FileManager.default.fileExists(atPath: url.path) {
                let desc = MTLBinaryArchiveDescriptor()
                desc.url = url
                do {
                    readers.append(try device.makeBinaryArchive(descriptor: desc))
                    if !suffix.isEmpty {
                        let date = (try? url.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
                        if oldest == nil || date < (oldest?.date ?? .distantFuture) {
                            oldest = (url, date)
                        }
                    }
                    continue
                } catch {
                    NSLog("[metallum] Preflight archive unreadable, rebuilding: %@", String(describing: error))
                }
            }
            if available == nil { available = url }
        }
        guard let target = available ?? oldest?.url else { return }
        metallumPreflightArchive = MetallumPreflightArchive(device: device, readers: readers, url: target)
        NSLog("[metallum] Preflight binary archive opened existing=%d", readers.isEmpty ? 0 : 1)
    } catch {
        NSLog("[metallum] Preflight archive unavailable: %@", String(describing: error))
    }
}

@_cdecl("metallum_preflight_binary_archive_end_v1")
public func metallum_preflight_binary_archive_end_v1(_ device: MTLDevice) {
    guard let state = metallumPreflightArchive, state.device.registryID == device.registryID else { return }
    metallumPreflightArchive = nil
    do {
        if state.dirty, let additions = state.additions {
            let temp = state.url.deletingLastPathComponent().appendingPathComponent(UUID().uuidString + ".tmp")
            defer { try? FileManager.default.removeItem(at: temp) }
            try additions.serialize(to: temp)
            if rename(temp.path, state.url.path) != 0 {
                throw NSError(domain: NSPOSIXErrorDomain, code: Int(errno))
            }
        }
    } catch {
        state.failures += 1
        NSLog("[metallum] Preflight archive serialization failed: %@", String(describing: error))
    }
    NSLog("[metallum] Preflight binary archive hits=%d misses=%d failures=%d", state.hits, state.misses, state.failures)
}

private func metallumArchiveProbe(_ device: MTLDevice, _ descriptor: MTLRenderPipelineDescriptor) -> MTLRenderPipelineState? {
    guard let state = metallumPreflightArchive, state.device.registryID == device.registryID else { return nil }
    if !state.readers.isEmpty {
        descriptor.binaryArchives = state.readers
        if let (pipeline, _) = try? device.makeRenderPipelineState(
            descriptor: descriptor, options: .failOnBinaryArchiveMiss
        ) {
            state.hits += 1
            return pipeline
        }
        descriptor.binaryArchives = []
    }
    state.misses += 1
    do {
        // An all-hit preflight does not create or write any archive.
        if state.additions == nil {
            state.additions = try device.makeBinaryArchive(descriptor: MTLBinaryArchiveDescriptor())
        }
        guard let additions = state.additions else { return nil }
        try additions.addRenderPipelineFunctions(descriptor: descriptor)
        descriptor.binaryArchives = [additions]
        state.dirty = true
    } catch {
        state.failures += 1
        NSLog("[metallum] Preflight archive add failed: %@", String(describing: error))
    }
    return nil
}

@_cdecl("metallum_MTLDevice_makeRenderPipelineState")
public func metallum_MTLDevice_makeRenderPipelineState(
    _ device: MTLDevice,
    _ descriptor: MTLRenderPipelineDescriptor
) -> UnsafeMutableRawPointer? {
    return autoreleasepool {
        if let cached = metallumArchiveProbe(device, descriptor) { return retainedPointer(cached) }
        do {
            return retainedPointer(try device.makeRenderPipelineState(descriptor: descriptor))
        } catch {
            if !(descriptor.binaryArchives?.isEmpty ?? true) {
                descriptor.binaryArchives = []
                if let fallback = try? device.makeRenderPipelineState(descriptor: descriptor) { return retainedPointer(fallback) }
            }
            NSLog("[metallum] Failed to create render pipeline state: %@", String(describing: error))
            return nil
        }
    }
}

private final class MetallumPsoBatchResults: @unchecked Sendable {
    let lock = NSLock()
    var pipelines: [MTLRenderPipelineState?]
    init(_ count: Int) { pipelines = Array(repeating: nil, count: count) }
    func set(_ index: Int, _ pipeline: MTLRenderPipelineState?, _ error: Error?) {
        if let error { NSLog("[metallum] Failed to create batch render pipeline state: %@", String(describing: error)) }
        lock.lock()
        pipelines[index] = pipeline
        lock.unlock()
    }
}

// Invoked from the render thread only; callbacks own no renderer state. Each supplied
// descriptor remains alive until all handlers have completed and this call returns.
@_cdecl("metallum_MTLDevice_makeRenderPipelineStatesBatch_v1")
public func metallum_MTLDevice_makeRenderPipelineStatesBatch_v1(
    _ device: MTLDevice, _ descriptors: UnsafePointer<UnsafeMutableRawPointer?>?,
    _ count: Int32, _ output: UnsafeMutablePointer<UnsafeMutableRawPointer?>?
) -> Int32 {
    guard count > 0, count <= 4, let descriptors, let output else { return 0 }
    let n = Int(count)
    var inputs: [MTLRenderPipelineDescriptor] = []
    for i in 0..<n {
        guard let pointer = descriptors[i] else { return 0 }
        inputs.append(Unmanaged<MTLRenderPipelineDescriptor>.fromOpaque(pointer).takeUnretainedValue())
    }
    let results = MetallumPsoBatchResults(n)
    let group = DispatchGroup()
    for i in 0..<n {
        if let cached = metallumArchiveProbe(device, inputs[i]) {
            results.set(i, cached, nil)
            continue
        }
        group.enter()
        device.makeRenderPipelineState(descriptor: inputs[i]) { pipeline, error in
            if pipeline == nil && !(inputs[i].binaryArchives?.isEmpty ?? true) {
                inputs[i].binaryArchives = []
                device.makeRenderPipelineState(descriptor: inputs[i]) { retry, retryError in
                    results.set(i, retry, retryError)
                    group.leave()
                }
            } else {
                results.set(i, pipeline, error)
                group.leave()
            }
        }
    }
    group.wait()
    for i in 0..<n {
        output[i] = retainedPointer(results.pipelines[i])
    }
    return 1
}
