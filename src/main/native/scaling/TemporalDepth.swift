import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

func ensureTemporalDiagnosticPipeline(device: MTLDevice, lod: Bool = false) -> MTLRenderPipelineState? {
    let key = objectAddress(device)
    if let cached = lod ? NativeState.temporalLodPipelines[key] : NativeState.temporalDiagnosticPipelines[key] {
        return cached
    }
    do {
        let library = try resolveBuiltinShaderLibrary(device: device, shaderSet: .temporalDiagnostics)
        guard let vertex = library.makeFunction(name: "metallum_temporal_diagnostic_vs"),
              let fragment = library.makeFunction(name: lod ? "metallum_temporal_lod_fs" : "metallum_temporal_diagnostic_fs") else {
            recordBuiltinPipelineCreation(device: device, succeeded: false)
            return nil
        }
        let descriptor = MTLRenderPipelineDescriptor()
        descriptor.label = lod ? "Metallum temporal LOD depth and motion" : "Metallum temporal camera-motion diagnostic"
        descriptor.vertexFunction = vertex
        descriptor.fragmentFunction = fragment
        descriptor.colorAttachments[0].pixelFormat = .rg16Float
        descriptor.colorAttachments[1].pixelFormat = .r8Unorm
        descriptor.colorAttachments[1].isBlendingEnabled = true
        descriptor.colorAttachments[1].sourceRGBBlendFactor = .one
        descriptor.colorAttachments[1].destinationRGBBlendFactor = .one
        descriptor.colorAttachments[1].rgbBlendOperation = .max
        descriptor.colorAttachments[1].sourceAlphaBlendFactor = .one
        descriptor.colorAttachments[1].destinationAlphaBlendFactor = .one
        descriptor.colorAttachments[1].alphaBlendOperation = .max
        descriptor.colorAttachments[1].writeMask = .red
        if NativeState.debugVisualizationMode != 0 {
            descriptor.colorAttachments[2].pixelFormat = .r8Unorm
        }
        let pipeline = try device.makeRenderPipelineState(descriptor: descriptor)
        recordBuiltinPipelineCreation(device: device, succeeded: true)
        if lod {
            NativeState.temporalLodPipelines[key] = pipeline
            NSLog("[metallum] Temporal LOD motion active")
        } else {
            NativeState.temporalDiagnosticPipelines[key] = pipeline
        }
        return pipeline
    } catch {
        recordBuiltinPipelineCreation(device: device, succeeded: false)
        NSLog("[metallum] Failed to create temporal diagnostic pipeline: %@", String(describing: error))
        return nil
    }
}

func ensureTemporalDepthHistory(
    device: MTLDevice,
    width: Int,
    height: Int
) -> MetallumTemporalDepthHistory? {
    let key = TemporalDepthResourceKey(
        deviceAddress: objectAddress(device),
        width: width,
        height: height
    )
    if let cached = NativeState.temporalDepthHistories[key] {
        touchTemporalDepthResource(cached)
        return cached
    }
    let descriptor = MTLTextureDescriptor.texture2DDescriptor(
        pixelFormat: .depth32Float,
        width: width,
        height: height,
        mipmapped: false
    )
    descriptor.storageMode = .private
    descriptor.hazardTrackingMode = .tracked
    // FI can sample this pre-hand depth snapshot directly. Retain the same
    // usage as the world depth attachment that previously supplied FI.
    descriptor.usage = [.shaderRead, .renderTarget]
    guard let texture = device.makeTexture(descriptor: descriptor) else {
        return nil
    }
    texture.label = "Metallum temporal previous depth"
    let history = MetallumTemporalDepthHistory(width: width, height: height, texture: texture)
    NativeState.temporalDepthHistories[key] = history
    touchTemporalDepthResource(history)
    evictInactiveTemporalDepthResourceIfNeeded(
        deviceAddress: key.deviceAddress,
        retaining: key,
        histories: true
    )
    return history
}

func ensureTemporalInputDepth(
    device: MTLDevice,
    width: Int,
    height: Int
) -> MetallumTemporalInputDepth? {
    let key = TemporalDepthResourceKey(
        deviceAddress: objectAddress(device),
        width: width,
        height: height
    )
    if let cached = NativeState.temporalInputDepths[key] {
        touchTemporalDepthResource(cached)
        return cached
    }
    let descriptor = MTLTextureDescriptor.texture2DDescriptor(
        pixelFormat: .depth32Float,
        width: width,
        height: height,
        mipmapped: false
    )
    descriptor.storageMode = .private
    descriptor.hazardTrackingMode = .tracked
    // The temporal input is both sampled by MetalFX and used as the depth
    // attachment for entity-velocity replay. Extra usage bits are permitted
    // by MetalFX and keep both consumers on one fixed texture.
    descriptor.usage = [.shaderRead, .renderTarget]
    guard let texture = device.makeTexture(descriptor: descriptor) else {
        return nil
    }
    texture.label = "Metallum temporal dynamic input depth"
    let input = MetallumTemporalInputDepth(width: width, height: height, texture: texture)
    NativeState.temporalInputDepths[key] = input
    touchTemporalDepthResource(input)
    evictInactiveTemporalDepthResourceIfNeeded(
        deviceAddress: key.deviceAddress,
        retaining: key,
        histories: false
    )
    return input
}

private func touchTemporalDepthResource(_ history: MetallumTemporalDepthHistory) {
    NativeState.temporalDepthResourceUseToken &+= 1
    history.lastUseToken = NativeState.temporalDepthResourceUseToken
}

private func touchTemporalDepthResource(_ input: MetallumTemporalInputDepth) {
    NativeState.temporalDepthResourceUseToken &+= 1
    input.lastUseToken = NativeState.temporalDepthResourceUseToken
}

private func evictInactiveTemporalDepthResourceIfNeeded(
    deviceAddress: UInt,
    retaining resourceKey: TemporalDepthResourceKey,
    histories: Bool
) {
    if histories {
        let deviceResources = NativeState.temporalDepthHistories.filter {
            $0.key.deviceAddress == deviceAddress
        }
        guard deviceResources.count > NativeState.temporalDepthResourceCacheCapacityPerDevice,
              let stale = deviceResources
                .filter({ $0.key != resourceKey })
                .min(by: { $0.value.lastUseToken < $1.value.lastUseToken })
        else {
            return
        }
        NativeState.temporalDepthHistories.removeValue(forKey: stale.key)
    } else {
        let deviceResources = NativeState.temporalInputDepths.filter {
            $0.key.deviceAddress == deviceAddress
        }
        guard deviceResources.count > NativeState.temporalDepthResourceCacheCapacityPerDevice,
              let stale = deviceResources
                .filter({ $0.key != resourceKey })
                .min(by: { $0.value.lastUseToken < $1.value.lastUseToken })
        else {
            return
        }
        NativeState.temporalInputDepths.removeValue(forKey: stale.key)
    }
}
