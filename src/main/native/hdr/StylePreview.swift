import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

private func ensureStylePreviewPipeline(
    device: MTLDevice,
    colorFormat: MTLPixelFormat
) -> MTLRenderPipelineState? {
    let key = PresentPipelineKey(deviceAddress: objectAddress(device), colorFormat: colorFormat)
    if let cached = NativeState.stylePreviewPipelines[key] {
        return cached
    }
    do {
        let library = try resolveBuiltinShaderLibrary(device: device, shaderSet: .stylePreview)
        guard let vertex = library.makeFunction(name: "metallum_preview_vs"),
              let fragment = library.makeFunction(name: "metallum_style_preview_fs") else {
            recordBuiltinPipelineCreation(device: device, succeeded: false)
            return nil
        }
        let descriptor = MTLRenderPipelineDescriptor()
        descriptor.label = "Metallum Style Preview Pipeline"
        descriptor.vertexFunction = vertex
        descriptor.fragmentFunction = fragment
        descriptor.colorAttachments[0].pixelFormat = colorFormat
        descriptor.colorAttachments[0].isBlendingEnabled = false
        let pipeline = try device.makeRenderPipelineState(descriptor: descriptor)
        recordBuiltinPipelineCreation(device: device, succeeded: true)
        NativeState.stylePreviewPipelines[key] = pipeline
        return pipeline
    } catch {
        recordBuiltinPipelineCreation(device: device, succeeded: false)
        NSLog("[metallum] Failed to create style preview pipeline: %@", String(describing: error))
        return nil
    }
}

private func writeFloat(_ dst: UnsafeMutableRawPointer, offset: Int, value: Float) {
    var v = value
    withUnsafeBytes(of: &v) { src in
        if let base = src.baseAddress {
            memcpy(dst.advanced(by: offset), base, MemoryLayout<Float>.size)
        }
    }
}

private func patchPreviewLutUniforms(
    basePtr: UnsafeMutableRawPointer,
    paramOffset: Int,
    entry: MetallumCachedLutEntry?
) {
    if let entry {
        writeFloat(basePtr, offset: paramOffset + 356, value: Float(entry.size))
        writeFloat(basePtr, offset: paramOffset + 360, value: 1.0)
        writeFloat(basePtr, offset: paramOffset + 368, value: entry.domainMin.x)
        writeFloat(basePtr, offset: paramOffset + 372, value: entry.domainMin.y)
        writeFloat(basePtr, offset: paramOffset + 376, value: entry.domainMin.z)
        writeFloat(basePtr, offset: paramOffset + 380, value: 1.0)
        writeFloat(basePtr, offset: paramOffset + 384, value: entry.domainMax.x)
        writeFloat(basePtr, offset: paramOffset + 388, value: entry.domainMax.y)
        writeFloat(basePtr, offset: paramOffset + 392, value: entry.domainMax.z)
        writeFloat(basePtr, offset: paramOffset + 396, value: 0.0)
    } else {
        writeFloat(basePtr, offset: paramOffset + 356, value: 2.0)
        writeFloat(basePtr, offset: paramOffset + 360, value: 0.0)
        writeFloat(basePtr, offset: paramOffset + 368, value: 0.0)
        writeFloat(basePtr, offset: paramOffset + 372, value: 0.0)
        writeFloat(basePtr, offset: paramOffset + 376, value: 0.0)
        writeFloat(basePtr, offset: paramOffset + 380, value: 0.0)
        writeFloat(basePtr, offset: paramOffset + 384, value: 1.0)
        writeFloat(basePtr, offset: paramOffset + 388, value: 1.0)
        writeFloat(basePtr, offset: paramOffset + 392, value: 1.0)
        writeFloat(basePtr, offset: paramOffset + 396, value: 0.0)
    }
}

private func ensureStylePreviewFallbackAtlas(device: MTLDevice) -> MTLTexture? {
    let key = objectAddress(device)
    NativeState.postProcessLock.lock()
    if let existing = NativeState.stylePreviewFallbackAtlases[key] {
        NativeState.postProcessLock.unlock()
        return existing
    }
    NativeState.postProcessLock.unlock()

    let tileCount = 24
    let tileSize = 16
    let width = tileCount * tileSize
    let height = tileSize
    let descriptor = MTLTextureDescriptor.texture2DDescriptor(
        pixelFormat: .rgba8Unorm,
        width: width,
        height: height,
        mipmapped: false
    )
    descriptor.usage = [.shaderRead]
    descriptor.storageMode = .shared
    guard let texture = device.makeTexture(descriptor: descriptor) else {
        return nil
    }
    texture.label = "Metallum Style Preview Fallback Atlas 24x16"

    var pixels = [UInt8](repeating: 255, count: width * height * 4)
    func hashByte(_ x: Int, _ y: Int, _ tile: Int) -> Int {
        var h = UInt32(truncatingIfNeeded: (x &* 374761393) ^ (y &* 668265263) ^ (tile &* 2147483647))
        h ^= h >> 16
        h &*= 0x7feb352d
        h ^= h >> 15
        h &*= 0x846ca68b
        h ^= h >> 16
        return Int(h & 31) - 16
    }
    func putPx(_ tile: Int, _ x: Int, _ y: Int, _ r: Int, _ g: Int, _ b: Int, _ a: Int = 255) {
        let idx = (y * width + tile * tileSize + x) * 4
        pixels[idx] = UInt8(clamping: r)
        pixels[idx + 1] = UInt8(clamping: g)
        pixels[idx + 2] = UInt8(clamping: b)
        pixels[idx + 3] = UInt8(clamping: a)
    }

    for tile in 0..<tileCount {
        for y in 0..<tileSize {
            for x in 0..<tileSize {
                let n = hashByte(x, y, tile)
                switch tile {
                case 0: // grass_block_top (grayscale for linear biome tint)
                    let base = 188 + n * 2
                    putPx(tile, x, y, base, base + 6, base)
                case 1: // grass_block_side (dirt body)
                    putPx(tile, x, y, 134 + n, 96 + (n * 2) / 3, 67 + n / 2)
                case 2: // grass_block_side_overlay (top 3px fringe with alpha)
                    let drop = (x * 7 + 3) % 3
                    if y < 2 + (drop == 0 ? 1 : 0) {
                        let base = 200 + n * 2
                        putPx(tile, x, y, base, base, base, 255)
                    } else {
                        putPx(tile, x, y, 0, 0, 0, 0)
                    }
                case 3: // dirt
                    putPx(tile, x, y, 134 + n, 96 + (n * 2) / 3, 67 + n / 2)
                case 4: // sand
                    putPx(tile, x, y, 219 + n, 207 + n, 163 + (n * 2) / 3)
                case 5: // stone
                    let c = 125 + n
                    putPx(tile, x, y, c, c, c + 2)
                case 6: // cobblestone
                    let mortar = (y % 5 == 0 || (x + (y / 5) * 3) % 6 == 0) ? -28 : 8
                    let c = 126 + mortar + n
                    putPx(tile, x, y, c, c, c)
                case 7: // oak_log side bark
                    let ridge = (x & 1) == 0 ? -12 : 10
                    putPx(tile, x, y, 108 + ridge + n / 2, 84 + ridge + n / 2, 50 + ridge / 2)
                case 8: // oak_log_top rings
                    let ring = max(abs(x - 7), abs(y - 7)) % 2 == 0 ? 16 : -14
                    putPx(tile, x, y, 152 + ring + n / 2, 122 + ring + n / 2, 74 + ring / 2)
                case 9: // oak_leaves (grayscale pattern)
                    let gap = ((x * 5 + y * 9) % 11 == 0) ? -45 : 18
                    let c = 175 + gap + n * 2
                    putPx(tile, x, y, c, c, c)
                case 10: // oak_planks
                    let seam = (y % 4 == 0 || ((x + (y / 4) * 5) % 8 == 0)) ? -30 : 0
                    putPx(tile, x, y, 162 + seam + n / 2, 130 + seam + n / 2, 78 + seam / 2)
                case 11: // red_terracotta
                    putPx(tile, x, y, 146 + n, 60 + n / 2, 46 + n / 2)
                case 12: // white_terracotta (pale warm stone/clay)
                    putPx(tile, x, y, 209 + n / 2, 178 + n / 2, 161 + n / 2)
                case 13: // torch
                    let flame = (x >= 7 && x <= 8 && y >= 4 && y <= 7)
                    let stick = (x >= 7 && x <= 8 && y >= 8 && y <= 15)
                    if flame {
                        putPx(tile, x, y, 255, y <= 5 ? 240 : 185, 65)
                    } else if stick {
                        putPx(tile, x, y, 120 + n / 2, 88 + n / 2, 52)
                    } else {
                        putPx(tile, x, y, 255, 220, 120, 255)
                    }
                case 14: // lantern
                    let core = (x >= 5 && x <= 10 && y >= 6 && y <= 13)
                    let frame = (x == 4 || x == 11 || y == 5 || y == 14)
                    if core {
                        putPx(tile, x, y, 255, 208, 102)
                    } else if frame {
                        putPx(tile, x, y, 62 + n / 2, 66 + n / 2, 76)
                    } else {
                        putPx(tile, x, y, 78, 82, 92)
                    }
                case 15: // glowstone
                    let bright = ((x / 3 + y / 3) % 2 == 0) ? 20 : -24
                    putPx(tile, x, y, 232 + bright + n, 185 + bright + n, 92 + bright)
                case 16: // netherrack
                    putPx(tile, x, y, 112 + n, 52 + n / 2, 52 + n / 2)
                case 17: // end_stone
                    putPx(tile, x, y, 219 + n, 222 + n, 158 + n)
                case 18: // obsidian
                    let fleck = ((x * 7 + y * 11) % 13 == 0) ? 35 : 0
                    putPx(tile, x, y, 28 + fleck + n / 2, 20 + fleck / 2, 46 + fleck + n / 2)
                case 19: // deepslate
                    let c = 76 + (y % 3 == 0 ? -10 : 6) + n
                    putPx(tile, x, y, c, c + 2, c + 6)
                case 20: // diamond_ore
                    let gem = ((x == 4 || x == 5) && (y == 4 || y == 5)) || ((x == 10 || x == 11) && (y == 10 || y == 11))
                    if gem {
                        putPx(tile, x, y, 75, 235, 228)
                    } else {
                        let c = 122 + n
                        putPx(tile, x, y, c, c, c)
                    }
                case 21: // lava_still
                    let cell = ((x / 2 + y / 2) % 3 == 0) ? 28 : -16
                    putPx(tile, x, y, 238 + cell, 105 + cell, 18)
                case 22: // yellow_terracotta
                    putPx(tile, x, y, 186 + n, 133 + n, 36 + n / 2)
                default: // cyan_terracotta
                    putPx(tile, x, y, 86 + n, 91 + n, 91 + n)
                }
            }
        }
    }

    texture.replace(
        region: MTLRegionMake2D(0, 0, width, height),
        mipmapLevel: 0,
        withBytes: pixels,
        bytesPerRow: width * 4
    )

    NativeState.postProcessLock.lock()
    NativeState.stylePreviewFallbackAtlases[key] = texture
    NativeState.postProcessLock.unlock()
    return texture
}

private func writeDefaultPreviewAtlasRects(_ dst: UnsafeMutableRawPointer) {
    let tileCount = 24
    for i in 0..<tileCount {
        let minU = Float(i) / Float(tileCount)
        let maxU = Float(i + 1) / Float(tileCount)
        let base = i * 16
        writeFloat(dst, offset: base, value: minU)
        writeFloat(dst, offset: base + 4, value: 0.0)
        writeFloat(dst, offset: base + 8, value: maxU)
        writeFloat(dst, offset: base + 12, value: 1.0)
    }
}

private func ensureLiveWorldCapturePipeline(device: MTLDevice) -> MTLRenderPipelineState? {
    let key = objectAddress(device)
    if let cached = NativeState.liveWorldCapturePipelines[key] {
        return cached
    }
    let pipeline = buildPresentPipeline(
        device: device,
        colorFormat: .rgba8Unorm,
        fragmentName: "metallum_live_world_preview_capture_fs"
    )
    if let pipeline {
        NativeState.liveWorldCapturePipelines[key] = pipeline
    }
    return pipeline
}

private struct LiveWorldCaptureUniforms {
    var applyColorGrading: UInt32
    var sourceEncoding: UInt32
    var currentHeadroom: Float
    var _pad: UInt32
}

@_cdecl("metallum_capture_live_world_preview_v1")
public func metallum_capture_live_world_preview_v1(
    _ device: MTLDevice?,
    _ commandBuffer: MTLCommandBuffer?,
    _ fence: MTLFence?,
    _ sourceTexture: MTLTexture?,
    _ destinationTexture: MTLTexture?,
    _ applyColorGrading: Int32,
    _ sourceEncoding: Int32,
    _ currentHeadroom: Float
) -> Int32 {
    return autoreleasepool {
        guard let device,
              let commandBuffer,
              let sourceTexture,
              let destinationTexture,
              sourceTexture.width > 0,
              sourceTexture.height > 0,
              destinationTexture.width > 0,
              destinationTexture.height > 0,
              sourceTexture.usage.contains(.shaderRead),
              destinationTexture.usage.contains(.renderTarget),
              objectAddress(sourceTexture) != objectAddress(destinationTexture),
              let pipeline = ensureLiveWorldCapturePipeline(device: device),
              let samplers = presentSamplers(device: device) else {
            return -1
        }
        let passDescriptor = MTLRenderPassDescriptor()
        passDescriptor.colorAttachments[0].texture = destinationTexture
        passDescriptor.colorAttachments[0].loadAction = .dontCare
        passDescriptor.colorAttachments[0].storeAction = .store
        guard let encoder = trackedMakeRenderCommandEncoder(commandBuffer, descriptor: passDescriptor) else {
            return -1
        }
        encoder.label = "Metallum Live World Preview Crop"
        if let fence {
            encoder.waitForFence(fence, before: .fragment)
        }
        encoder.setRenderPipelineState(pipeline)
        encoder.setViewport(MTLViewport(
            originX: 0.0,
            originY: 0.0,
            width: Double(destinationTexture.width),
            height: Double(destinationTexture.height),
            znear: 0.0,
            zfar: 1.0
        ))
        encoder.setFragmentTexture(sourceTexture, index: 0)
        encoder.setFragmentSamplerState(samplers.linear, index: 1)
        var uniforms = LiveWorldCaptureUniforms(
            applyColorGrading: applyColorGrading != 0 ? 1 : 0,
            sourceEncoding: UInt32(max(0, min(sourceEncoding, 2))),
            currentHeadroom: currentHeadroom.isFinite ? max(currentHeadroom, 1.0) : 1.0,
            _pad: 0
        )
        withUnsafeBytes(of: &uniforms) { bytes in
            if let base = bytes.baseAddress {
                encoder.setFragmentBytes(base, length: bytes.count, index: 0)
            }
        }
        bindColorGradingResources(encoder: encoder, device: device)
        encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
        if let fence {
            encoder.updateFence(fence, after: .fragment)
        }
        trackedEndEncoding(encoder)
        return 1
    }
}

@_cdecl("metallum_render_style_preview_v1")
public func metallum_render_style_preview_v1(
    _ device: MTLDevice?,
    _ commandBuffer: MTLCommandBuffer?,
    _ fence: MTLFence?,
    _ targetTexture: MTLTexture?,
    _ uniformsBytes: UnsafeRawPointer?,
    _ uniformsLength: UInt32,
    _ baseLutKey: UInt64,
    _ draftLutKey: UInt64,
    _ blockAtlasTexture: MTLTexture?,
    _ atlasRectsBytes: UnsafeRawPointer?,
    _ atlasRectsLength: UInt32
) -> Int32 {
    return autoreleasepool {
        guard let device,
              let commandBuffer,
              let targetTexture,
              let uniformsBytes,
              Int(uniformsLength) == 864,
              targetTexture.width > 0,
              targetTexture.height > 0 else {
            return -1
        }
        guard let pipeline = ensureStylePreviewPipeline(device: device, colorFormat: targetTexture.pixelFormat) else {
            return -1
        }
        NativeState.postProcessLock.lock()
        let postState = ensurePostProcessDeviceStateLocked(device: device)
        let baseEntry = baseLutKey == 0 ? nil : postState?.lutCache[baseLutKey]
        let draftEntry = draftLutKey == 0 ? nil : postState?.lutCache[draftLutKey]
        let baseLutTexture = baseEntry?.texture ?? postState?.identityLutTexture
        let draftLutTexture = draftEntry?.texture ?? postState?.identityLutTexture
        let lutSampler = postState?.lutSampler
        NativeState.postProcessLock.unlock()

        let resolvedAtlasTexture: MTLTexture?
        let useExternalAtlas = blockAtlasTexture != nil
            && blockAtlasTexture!.textureType == .type2D
            && blockAtlasTexture!.usage.contains(.shaderRead)
            && objectAddress(blockAtlasTexture!.device) == objectAddress(device)
            && atlasRectsBytes != nil
            && Int(atlasRectsLength) == 384
        if useExternalAtlas {
            resolvedAtlasTexture = blockAtlasTexture
        } else {
            resolvedAtlasTexture = ensureStylePreviewFallbackAtlas(device: device)
        }

        guard let baseLutTexture, let draftLutTexture, let lutSampler, let resolvedAtlasTexture else {
            return -1
        }

        var localUniforms = [UInt8](repeating: 0, count: 864)
        localUniforms.withUnsafeMutableBytes { dstBytes in
            guard let dstBase = dstBytes.baseAddress else { return }
            memcpy(dstBase, uniformsBytes, 864)
            patchPreviewLutUniforms(basePtr: dstBase, paramOffset: 32, entry: baseEntry)
            patchPreviewLutUniforms(basePtr: dstBase, paramOffset: 448, entry: draftEntry)
        }

        var localAtlasRects = [UInt8](repeating: 0, count: 384)
        localAtlasRects.withUnsafeMutableBytes { dstBytes in
            guard let dstBase = dstBytes.baseAddress else { return }
            if useExternalAtlas, let atlasRectsBytes {
                memcpy(dstBase, atlasRectsBytes, 384)
            } else {
                writeDefaultPreviewAtlasRects(dstBase)
            }
        }

        let passDescriptor = MTLRenderPassDescriptor()
        passDescriptor.colorAttachments[0].texture = targetTexture
        passDescriptor.colorAttachments[0].loadAction = .dontCare
        passDescriptor.colorAttachments[0].storeAction = .store

        guard let encoder = trackedMakeRenderCommandEncoder(commandBuffer, descriptor: passDescriptor) else {
            return -1
        }
        encoder.label = "Metallum Style Preview 3D Diorama"
        if let fence {
            encoder.waitForFence(fence, before: [.vertex, .fragment])
        }
        encoder.setRenderPipelineState(pipeline)
        encoder.setViewport(MTLViewport(
            originX: 0.0,
            originY: 0.0,
            width: Double(targetTexture.width),
            height: Double(targetTexture.height),
            znear: 0.0,
            zfar: 1.0
        ))
        localUniforms.withUnsafeBytes { bytes in
            if let base = bytes.baseAddress {
                encoder.setFragmentBytes(base, length: 864, index: 0)
            }
        }
        localAtlasRects.withUnsafeBytes { bytes in
            if let base = bytes.baseAddress {
                encoder.setFragmentBytes(base, length: 384, index: 1)
            }
        }
        encoder.setFragmentTexture(baseLutTexture, index: 0)
        encoder.setFragmentTexture(draftLutTexture, index: 1)
        encoder.setFragmentTexture(resolvedAtlasTexture, index: 2)
        encoder.setFragmentSamplerState(lutSampler, index: 0)
        encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
        if let fence {
            encoder.updateFence(fence, after: [.vertex, .fragment])
        }
        trackedEndEncoding(encoder)
        return 1
    }
}
