import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

private func buildIdentityLutTexture(device: MTLDevice) -> MTLTexture? {
    let descriptor = MTLTextureDescriptor()
    descriptor.textureType = .type3D
    descriptor.pixelFormat = .rgba16Float
    descriptor.width = 2
    descriptor.height = 2
    descriptor.depth = 2
    descriptor.mipmapLevelCount = 1
    descriptor.usage = [.shaderRead]
    descriptor.storageMode = .shared
    guard let texture = device.makeTexture(descriptor: descriptor) else {
        return nil
    }
    texture.label = "Metallum Identity 3D LUT"
    var pixels: [Float16] = []
    pixels.reserveCapacity(8 * 4)
    for b in 0..<2 {
        for g in 0..<2 {
            for r in 0..<2 {
                pixels.append(Float16(Float(r)))
                pixels.append(Float16(Float(g)))
                pixels.append(Float16(Float(b)))
                pixels.append(Float16(1.0))
            }
        }
    }
    let bytesPerRow = 2 * 4 * MemoryLayout<Float16>.stride
    let bytesPerImage = 2 * bytesPerRow
    pixels.withUnsafeBytes { bytes in
        texture.replace(
            region: MTLRegionMake3D(0, 0, 0, 2, 2, 2),
            mipmapLevel: 0,
            slice: 0,
            withBytes: bytes.baseAddress!,
            bytesPerRow: bytesPerRow,
            bytesPerImage: bytesPerImage
        )
    }
    return texture
}

func ensurePostProcessDeviceStateLocked(device: MTLDevice) -> MetallumPostProcessDeviceState? {
    let key = objectAddress(device)
    if let cached = NativeState.postProcessStates[key] {
        return cached
    }
    guard let autoExposureBuffer = device.makeBuffer(length: 16, options: .storageModePrivate) else {
        return nil
    }
    autoExposureBuffer.label = "Metallum Color Grading Auto Exposure State"
    if let initBlitBuffer = device.makeBuffer(length: 16, options: .storageModeShared),
       let queue = device.makeCommandQueue(),
       let cmd = queue.makeCommandBuffer(),
       let blit = cmd.makeBlitCommandEncoder() {
        memset(initBlitBuffer.contents(), 0, 16)
        blit.copy(from: initBlitBuffer, sourceOffset: 0, to: autoExposureBuffer, destinationOffset: 0, size: 16)
        blit.endEncoding()
        cmd.commit()
        cmd.waitUntilCompleted()
    }
    let autoExposurePipeline: MTLComputePipelineState?
    if let library = try? resolveBuiltinShaderLibrary(device: device, shaderSet: .hdrEffects),
       let fn = library.makeFunction(name: "metallum_color_grading_auto_exposure_step") {
        autoExposurePipeline = try? device.makeComputePipelineState(function: fn)
    } else {
        autoExposurePipeline = nil
    }
    guard let identityLut = buildIdentityLutTexture(device: device) else {
        return nil
    }
    let samplerDesc = MTLSamplerDescriptor()
    samplerDesc.minFilter = .linear
    samplerDesc.magFilter = .linear
    samplerDesc.mipFilter = .notMipmapped
    samplerDesc.sAddressMode = .clampToEdge
    samplerDesc.tAddressMode = .clampToEdge
    samplerDesc.rAddressMode = .clampToEdge
    guard let lutSampler = device.makeSamplerState(descriptor: samplerDesc) else {
        return nil
    }
    let state = MetallumPostProcessDeviceState(
        autoExposureBuffer: autoExposureBuffer,
        autoExposurePipeline: autoExposurePipeline,
        identityLutTexture: identityLut,
        lutSampler: lutSampler
    )
    NativeState.postProcessStates[key] = state
    return state
}

func ensurePostProcessDeviceState(device: MTLDevice) -> MetallumPostProcessDeviceState? {
    NativeState.postProcessLock.lock()
    defer { NativeState.postProcessLock.unlock() }
    return ensurePostProcessDeviceStateLocked(device: device)
}

func encodeColorGradingAutoExposureStep(
    encoder: MTLComputeCommandEncoder,
    device: MTLDevice,
    hdrStateBuffer: MTLBuffer,
    deltaTime: Float,
    forceReset: Bool
) {
    NativeState.postProcessLock.lock()
    let state = ensurePostProcessDeviceStateLocked(device: device)
    let uniformsSnapshot = state?.uniforms ?? .defaults
    NativeState.postProcessLock.unlock()
    guard let state, let pipeline = state.autoExposurePipeline else {
        return
    }
    encoder.setComputePipelineState(pipeline)
    encoder.setBuffer(hdrStateBuffer, offset: 0, index: 0)
    encoder.setBuffer(state.autoExposureBuffer, offset: 0, index: 1)
    var aeUniforms = MetallumAutoExposureUniforms(
        enabled: uniformsSnapshot.autoExposureEnabled,
        minEv: uniformsSnapshot.autoExposureMinEv,
        maxEv: uniformsSnapshot.autoExposureMaxEv,
        speed: uniformsSnapshot.autoExposureSpeed,
        deltaTime: deltaTime,
        forceReset: forceReset ? 1 : 0,
        _padding0: 0,
        _padding1: 0
    )
    withUnsafeBytes(of: &aeUniforms) { bytes in
        encoder.setBytes(bytes.baseAddress!, length: bytes.count, index: 2)
    }
    encoder.dispatchThreads(
        MTLSize(width: 1, height: 1, depth: 1),
        threadsPerThreadgroup: MTLSize(width: 1, height: 1, depth: 1)
    )
}

func bindColorGradingResources(encoder: MTLRenderCommandEncoder, device: MTLDevice) {
    NativeState.postProcessLock.lock()
    let state = ensurePostProcessDeviceStateLocked(device: device)
    var uniforms = state?.uniforms ?? .defaults
    let autoExposureBuffer = state?.autoExposureBuffer
    let lutTexture = state?.activeLutTexture
    let lutSampler = state?.lutSampler
    NativeState.postProcessLock.unlock()
    withUnsafeBytes(of: &uniforms) { bytes in
        encoder.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 2)
    }
    if let autoExposureBuffer {
        encoder.setFragmentBuffer(autoExposureBuffer, offset: 0, index: 3)
    }
    if let lutTexture {
        encoder.setFragmentTexture(lutTexture, index: 8)
    }
    if let lutSampler {
        encoder.setFragmentSamplerState(lutSampler, index: 2)
    }
}

private func applyActiveLutEntryLocked(
    _ state: MetallumPostProcessDeviceState,
    key: UInt64,
    entry: MetallumCachedLutEntry?
) {
    if let entry {
        state.activeLutKey = key
        state.activeLutTexture = entry.texture
        state.uniforms.lutSize = Float(entry.size)
        state.uniforms.lutDomainMin = SIMD4<Float>(entry.domainMin.x, entry.domainMin.y, entry.domainMin.z, 1.0)
        state.uniforms.lutDomainMax = SIMD4<Float>(entry.domainMax.x, entry.domainMax.y, entry.domainMax.z, 0.0)
        if let existingIdx = state.lutOrder.firstIndex(of: key) {
            state.lutOrder.remove(at: existingIdx)
        }
        state.lutOrder.append(key)
    } else {
        state.activeLutKey = 0
        state.activeLutTexture = state.identityLutTexture
        state.uniforms.lutSize = 2.0
        state.uniforms.lutDomainMin = SIMD4<Float>(0.0, 0.0, 0.0, 0.0)
        state.uniforms.lutDomainMax = SIMD4<Float>(1.0, 1.0, 1.0, 0.0)
    }
}

@_cdecl("metallum_set_post_process_config_v1")
public func metallum_set_post_process_config_v1(
    _ device: MTLDevice?,
    _ tonemapOperator: UInt32,
    _ exposureEv: Float,
    _ autoExposureEnabled: UInt32,
    _ autoExposureMinEv: Float,
    _ autoExposureMaxEv: Float,
    _ autoExposureSpeed: Float,
    _ contrast: Float,
    _ saturation: Float,
    _ vibrance: Float,
    _ whiteBalanceTemp: Float,
    _ whiteBalanceTint: Float,
    _ vignetteStrength: Float,
    _ lutStrength: Float
) -> Int32 {
    guard let device else {
        return -1
    }
    NativeState.postProcessLock.lock()
    defer { NativeState.postProcessLock.unlock() }
    guard let state = ensurePostProcessDeviceStateLocked(device: device) else {
        return -1
    }
    let minEv = min(max(autoExposureMinEv.isFinite ? autoExposureMinEv : -2.0, -4.0), 2.0)
    let maxEv = max(min(max(autoExposureMaxEv.isFinite ? autoExposureMaxEv : 2.0, -2.0), 4.0), minEv)
    state.uniforms.tonemapOperator = min(tonemapOperator, 4)
    state.uniforms.exposureEv = min(max(exposureEv.isFinite ? exposureEv : 0.0, -3.0), 3.0)
    state.uniforms.autoExposureEnabled = autoExposureEnabled != 0 ? 1 : 0
    state.uniforms.autoExposureMinEv = minEv
    state.uniforms.autoExposureMaxEv = maxEv
    state.uniforms.autoExposureSpeed = min(max(autoExposureSpeed.isFinite ? autoExposureSpeed : 2.5, 0.1), 10.0)
    state.uniforms.contrast = min(max(contrast.isFinite ? contrast : 1.0, 0.5), 1.8)
    state.uniforms.saturation = min(max(saturation.isFinite ? saturation : 1.0, 0.0), 2.0)
    state.uniforms.vibrance = min(max(vibrance.isFinite ? vibrance : 0.0, -1.0), 1.0)
    state.uniforms.whiteBalanceTemp = min(max(whiteBalanceTemp.isFinite ? whiteBalanceTemp : 0.0, -1.0), 1.0)
    state.uniforms.whiteBalanceTint = min(max(whiteBalanceTint.isFinite ? whiteBalanceTint : 0.0, -1.0), 1.0)
    state.uniforms.vignetteStrength = min(max(vignetteStrength.isFinite ? vignetteStrength : 0.0, 0.0), 1.0)
    state.uniforms.lutStrength = min(max(lutStrength.isFinite ? lutStrength : 1.0, 0.0), 1.0)
    return 1
}

@_cdecl("metallum_select_cached_lut_3d_v1")
public func metallum_select_cached_lut_3d_v1(
    _ device: MTLDevice?,
    _ cacheKey: UInt64
) -> Int32 {
    guard let device else {
        return -1
    }
    NativeState.postProcessLock.lock()
    defer { NativeState.postProcessLock.unlock() }
    guard let state = ensurePostProcessDeviceStateLocked(device: device) else {
        return -1
    }
    if cacheKey == 0 {
        applyActiveLutEntryLocked(state, key: 0, entry: nil)
        return 1
    }
    if let cached = state.lutCache[cacheKey] {
        applyActiveLutEntryLocked(state, key: cacheKey, entry: cached)
        return 1
    }
    return 0
}

@_cdecl("metallum_is_lut_3d_cached_v1")
public func metallum_is_lut_3d_cached_v1(
    _ device: MTLDevice?,
    _ cacheKey: UInt64
) -> Int32 {
    guard let device else {
        return -1
    }
    if cacheKey == 0 {
        return 1
    }
    NativeState.postProcessLock.lock()
    defer { NativeState.postProcessLock.unlock() }
    guard let state = ensurePostProcessDeviceStateLocked(device: device) else {
        return -1
    }
    return state.lutCache[cacheKey] != nil ? 1 : 0
}

private func uploadLut3dInternal(
    _ device: MTLDevice?,
    _ cacheKey: UInt64,
    _ size: UInt32,
    _ rgbFloats: UnsafePointer<Float>?,
    _ floatCount: UInt32,
    _ minX: Float,
    _ minY: Float,
    _ minZ: Float,
    _ maxX: Float,
    _ maxY: Float,
    _ maxZ: Float,
    activate: Bool
) -> Int32 {
    return autoreleasepool {
        guard let device else {
            return -1
        }
        if cacheKey == 0 {
            return activate ? metallum_select_cached_lut_3d_v1(device, 0) : 1
        }
        guard (2...65).contains(size),
              let rgbFloats,
              size <= 65 else {
            return -1
        }
        let n = Int(size)
        let texelCount = n * n * n
        guard Int(floatCount) == texelCount * 3 else {
            return -1
        }
        let descriptor = MTLTextureDescriptor()
        descriptor.textureType = .type3D
        descriptor.pixelFormat = .rgba16Float
        descriptor.width = n
        descriptor.height = n
        descriptor.depth = n
        descriptor.mipmapLevelCount = 1
        descriptor.usage = [.shaderRead]
        descriptor.storageMode = .shared
        guard let texture = device.makeTexture(descriptor: descriptor) else {
            return -1
        }
        texture.label = "Metallum 3D LUT \(n)x\(n)x\(n)"
        var halfPixels = [Float16](repeating: Float16(0.0), count: texelCount * 4)
        for i in 0..<texelCount {
            let srcBase = i * 3
            let dstBase = i * 4
            let r = rgbFloats[srcBase]
            let g = rgbFloats[srcBase + 1]
            let b = rgbFloats[srcBase + 2]
            halfPixels[dstBase] = Float16(r.isFinite ? min(max(r, 0.0), 1.0) : 0.0)
            halfPixels[dstBase + 1] = Float16(g.isFinite ? min(max(g, 0.0), 1.0) : 0.0)
            halfPixels[dstBase + 2] = Float16(b.isFinite ? min(max(b, 0.0), 1.0) : 0.0)
            halfPixels[dstBase + 3] = Float16(1.0)
        }
        let bytesPerRow = n * 4 * MemoryLayout<Float16>.stride
        let bytesPerImage = n * bytesPerRow
        halfPixels.withUnsafeBytes { bytes in
            texture.replace(
                region: MTLRegionMake3D(0, 0, 0, n, n, n),
                mipmapLevel: 0,
                slice: 0,
                withBytes: bytes.baseAddress!,
                bytesPerRow: bytesPerRow,
                bytesPerImage: bytesPerImage
            )
        }
        let domainMin = SIMD3<Float>(
            minX.isFinite ? minX : 0.0,
            minY.isFinite ? minY : 0.0,
            minZ.isFinite ? minZ : 0.0
        )
        let domainMax = SIMD3<Float>(
            maxX.isFinite && maxX > domainMin.x + 1.0e-4 ? maxX : domainMin.x + 1.0,
            maxY.isFinite && maxY > domainMin.y + 1.0e-4 ? maxY : domainMin.y + 1.0,
            maxZ.isFinite && maxZ > domainMin.z + 1.0e-4 ? maxZ : domainMin.z + 1.0
        )
        let entry = MetallumCachedLutEntry(
            texture: texture,
            size: size,
            domainMin: domainMin,
            domainMax: domainMax
        )
        NativeState.postProcessLock.lock()
        defer { NativeState.postProcessLock.unlock() }
        guard let state = ensurePostProcessDeviceStateLocked(device: device) else {
            return -1
        }
        state.lutCache[cacheKey] = entry
        if activate {
            applyActiveLutEntryLocked(state, key: cacheKey, entry: entry)
        } else {
            if let existingIdx = state.lutOrder.firstIndex(of: cacheKey) {
                state.lutOrder.remove(at: existingIdx)
            }
            state.lutOrder.append(cacheKey)
        }
        while state.lutCache.count > 16, let evictedKey = state.lutOrder.first {
            state.lutOrder.removeFirst()
            if evictedKey != state.activeLutKey {
                state.lutCache.removeValue(forKey: evictedKey)
            }
        }
        return 1
    }
}

@_cdecl("metallum_upload_lut_3d_v1")
public func metallum_upload_lut_3d_v1(
    _ device: MTLDevice?,
    _ cacheKey: UInt64,
    _ size: UInt32,
    _ rgbFloats: UnsafePointer<Float>?,
    _ floatCount: UInt32,
    _ minX: Float,
    _ minY: Float,
    _ minZ: Float,
    _ maxX: Float,
    _ maxY: Float,
    _ maxZ: Float
) -> Int32 {
    return uploadLut3dInternal(
        device, cacheKey, size, rgbFloats, floatCount,
        minX, minY, minZ, maxX, maxY, maxZ, activate: true
    )
}

@_cdecl("metallum_cache_lut_3d_v1")
public func metallum_cache_lut_3d_v1(
    _ device: MTLDevice?,
    _ cacheKey: UInt64,
    _ size: UInt32,
    _ rgbFloats: UnsafePointer<Float>?,
    _ floatCount: UInt32,
    _ minX: Float,
    _ minY: Float,
    _ minZ: Float,
    _ maxX: Float,
    _ maxY: Float,
    _ maxZ: Float
) -> Int32 {
    return uploadLut3dInternal(
        device, cacheKey, size, rgbFloats, floatCount,
        minX, minY, minZ, maxX, maxY, maxZ, activate: false
    )
}
