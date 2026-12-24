import Darwin
import Foundation
import Metal

private enum ValidationFailure: Error, CustomStringConvertible {
    case message(String)

    var description: String {
        switch self {
        case let .message(message):
            return message
        }
    }
}

private typealias NativeInitFunction = @convention(c) (UnsafeRawPointer?) -> Int32
private typealias NativeIsLutCachedFunction = @convention(c) (UnsafeRawPointer?, UInt64) -> Int32
private typealias NativeCacheLutFunction = @convention(c) (
    UnsafeRawPointer?, UInt64, UInt32, UnsafePointer<Float>?, UInt32,
    Float, Float, Float, Float, Float, Float
) -> Int32
private typealias NativeRenderPreviewFunction = @convention(c) (
    UnsafeRawPointer?, UnsafeRawPointer?, UnsafeRawPointer?, UnsafeRawPointer?,
    UnsafeRawPointer?, UInt32, UInt64, UInt64, UnsafeRawPointer?, UnsafeRawPointer?, UInt32
) -> Int32

private func objectPointer(_ object: AnyObject) -> UnsafeRawPointer {
    UnsafeRawPointer(Unmanaged.passUnretained(object).toOpaque())
}

private func writeFloat(_ buf: UnsafeMutableRawPointer, _ offset: Int, _ value: Float) {
    buf.storeBytes(of: value.bitPattern.littleEndian, toByteOffset: offset, as: UInt32.self)
}

private func writeInt32(_ buf: UnsafeMutableRawPointer, _ offset: Int, _ value: Int32) {
    buf.storeBytes(of: value.littleEndian, toByteOffset: offset, as: Int32.self)
}

private func writeFloat4(_ buf: UnsafeMutableRawPointer, _ offset: Int, _ x: Float, _ y: Float, _ z: Float, _ w: Float) {
    writeFloat(buf, offset, x)
    writeFloat(buf, offset + 4, y)
    writeFloat(buf, offset + 8, z)
    writeFloat(buf, offset + 12, w)
}

private func fillDefaultParamSet(
    _ buf: UnsafeMutableRawPointer,
    offset: Int,
    tonemapOperator: Int32,
    exposureEv: Float,
    saturation: Float,
    lutStrength: Float,
    enhancedWater: Bool
) {
    writeFloat4(buf, offset + 0, 1.0, 0.96, 0.90, 1.0)     // normalSunColor, sunIntensityScale
    writeFloat4(buf, offset + 16, 1.0, 0.58, 0.28, 0.25)   // horizonSunColor, sunPathRotation
    writeFloat4(buf, offset + 32, -0.05, 0.35, 1.0, 0.25)  // sunTransitionMin/Max, moonIntensityScale, moonPhaseFloor
    writeFloat4(buf, offset + 48, 0.65, 0.78, 1.0, 0.75)   // moonColor, moonPhaseResponse
    writeFloat4(buf, offset + 64, 0.55, 0.78, 1.0, 1.0)    // daySkyTint, skyIntensityScale
    writeFloat4(buf, offset + 80, 1.0, 0.55, 0.32, 0.85)   // sunsetSkyTint, sunsetAtmosphereWeight
    writeFloat4(buf, offset + 96, 0.14, 0.20, 0.38, 0.65)  // nightSkyTint, nightCoolWeight
    writeFloat4(buf, offset + 112, 0.85, 0.90, 1.0, 1.0)   // dayAmbientTint, ambientIntensityScale
    writeFloat4(buf, offset + 128, 0.22, 0.30, 0.48, 0.35) // nightAmbientTint, fogDistanceStartRatio
    writeFloat4(buf, offset + 144, 0.75, 0.55, 0.65, 1.0)  // rain/thunder/weatherDarkening, fogDensityScale
    writeFloat4(buf, offset + 160, 0.72, 0.84, 0.98, 0.40) // dayAtmosphereTint, dayAtmosphereWeight

    writeFloat4(buf, offset + 176, enhancedWater ? 1.0 : 0.0, 1.0, 0.75, 0.45) // waterflags, waveStrength, displacement
    writeFloat4(buf, offset + 192, 0.85, 0.85, 0.70, 0.75) // reflection, refraction, body, caustics
    writeFloat4(buf, offset + 208, 0.08, 0.88, 0.45, 1.0)  // roughness, transmission, opticalDepth, waveScale
    writeFloat4(buf, offset + 224, 0.12, 0.45, 0.62, 1.0)  // waterAbsorption, waveSpeed

    writeFloat4(buf, offset + 240, 1.0, 0.76, 0.42, 1.0)   // blocklightTint, blocklightIntensity
    writeFloat4(buf, offset + 256, 1.0, 1.0, 0.85, 1.0)    // giDiffuse, giBounceSat, thinSssCombined, emissive
    writeFloat4(buf, offset + 272, 0.80, 1.0, 0.25, 0.40)  // rainWetness, hdr, bloom, godRay

    writeFloat4(buf, offset + 288, 0.0, 0.0, 0.0, 0.0)     // fogColorOverride
    writeFloat4(buf, offset + 304, 0.0, 0.0, 0.0, 0.0)     // underwaterTintOverride

    writeInt32(buf, offset + 320, tonemapOperator)
    writeFloat(buf, offset + 324, exposureEv)
    writeFloat(buf, offset + 328, 1.05)                    // contrast
    writeFloat(buf, offset + 332, saturation)
    writeFloat(buf, offset + 336, 0.10)                    // vibrance
    writeFloat(buf, offset + 340, 0.0)                     // whiteBalanceTemp
    writeFloat(buf, offset + 344, 0.0)                     // whiteBalanceTint
    writeFloat(buf, offset + 348, 0.05)                    // vignetteStrength
    writeFloat(buf, offset + 352, lutStrength)
    writeFloat(buf, offset + 356, 2.0)                     // lutSize
    writeFloat(buf, offset + 360, 0.0)
    writeFloat(buf, offset + 364, 0.0)
    writeFloat4(buf, offset + 368, 0.0, 0.0, 0.0, 0.0)     // lutDomainMin
    writeFloat4(buf, offset + 384, 1.0, 1.0, 1.0, 0.0)     // lutDomainMax
}

private func buildUniforms(
    sceneId: Int32,
    condMode: Int32,
    timeSeconds: Float,
    compareEnabled: Bool,
    splitPos: Float,
    baseTonemap: Int32 = 0,
    baseExposure: Float = 0.0,
    baseSaturation: Float = 1.0,
    baseLutStrength: Float = 0.0,
    draftTonemap: Int32 = 4,
    draftExposure: Float = 0.0,
    draftSaturation: Float = 1.0,
    draftLutStrength: Float = 0.0,
    draftClouds: SIMD3<Float> = .zero
) -> Data {
    var data = Data(count: 864)
    data.withUnsafeMutableBytes { raw in
        let ptr = raw.baseAddress!
        writeInt32(ptr, 0, sceneId)
        writeInt32(ptr, 4, condMode)
        writeFloat(ptr, 8, timeSeconds)
        writeFloat(ptr, 12, compareEnabled ? splitPos : -1.0)
        writeFloat(ptr, 16, 480.0)
        writeFloat(ptr, 20, 270.0)
        writeInt32(ptr, 24, compareEnabled ? 1 : 0)
        writeInt32(ptr, 28, 0)
        fillDefaultParamSet(
            ptr,
            offset: 32,
            tonemapOperator: baseTonemap,
            exposureEv: baseExposure,
            saturation: baseSaturation,
            lutStrength: baseLutStrength,
            enhancedWater: true
        )
        fillDefaultParamSet(
            ptr,
            offset: 448,
            tonemapOperator: draftTonemap,
            exposureEv: draftExposure,
            saturation: draftSaturation,
            lutStrength: draftLutStrength,
            enhancedWater: true
        )
        writeFloat(ptr, 448 + 400, draftClouds.x)
        writeFloat(ptr, 448 + 404, draftClouds.y)
        writeFloat(ptr, 448 + 408, draftClouds.z)
        writeFloat(ptr, 448 + 412, draftClouds == .zero ? 0.0 : 1.0)
    }
    return data
}

private func readPixel(_ texture: MTLTexture, x: Int, y: Int) -> (UInt8, UInt8, UInt8, UInt8) {
    var px: [UInt8] = [0, 0, 0, 0]
    texture.getBytes(
        &px,
        bytesPerRow: 480 * 4,
        from: MTLRegionMake2D(x, y, 1, 1),
        mipmapLevel: 0
    )
    return (px[0], px[1], px[2], px[3])
}

@main
private enum StylePreviewValidationMain {
    static func main() {
        do {
            let args = CommandLine.arguments
            guard args.count == 2 else {
                throw ValidationFailure.message("Usage: StylePreviewValidation <libmetallum.dylib>")
            }
            guard let handle = dlopen(args[1], RTLD_NOW | RTLD_LOCAL) else {
                let err = dlerror().map { String(cString: $0) } ?? "unknown error"
                throw ValidationFailure.message("dlopen failed: \(err)")
            }
            defer { dlclose(handle) }

            guard let initSym = dlsym(handle, "metallum_init_pipelines"),
                  let isCachedSym = dlsym(handle, "metallum_is_lut_3d_cached_v1"),
                  let cacheLutSym = dlsym(handle, "metallum_cache_lut_3d_v1"),
                  let renderSym = dlsym(handle, "metallum_render_style_preview_v1") else {
                throw ValidationFailure.message("Missing style preview native symbols")
            }

            guard let device = MTLCreateSystemDefaultDevice(),
                  let queue = device.makeCommandQueue(),
                  let fence = device.makeFence() else {
                throw ValidationFailure.message("No Metal device / command queue / fence")
            }

            let initFn = unsafeBitCast(initSym, to: NativeInitFunction.self)
            let isCachedFn = unsafeBitCast(isCachedSym, to: NativeIsLutCachedFunction.self)
            let cacheLutFn = unsafeBitCast(cacheLutSym, to: NativeCacheLutFunction.self)
            let renderFn = unsafeBitCast(renderSym, to: NativeRenderPreviewFunction.self)

            let initStatus = initFn(objectPointer(device as AnyObject))
            guard initStatus == 1 || initStatus == 2 else {
                throw ValidationFailure.message("metallum_init_pipelines returned \(initStatus)")
            }

            // Cache two 2x2x2 test LUTs (key 101 neutral identity, key 202 warm tint transform)
            let lutIdentity: [Float] = [
                0, 0, 0,   1, 0, 0,   0, 1, 0,   1, 1, 0,
                0, 0, 1,   1, 0, 1,   0, 1, 1,   1, 1, 1
            ]
            let lutWarmTint: [Float] = [
                0.15, 0.02, 0.0,   1.0, 0.10, 0.0,   0.15, 0.90, 0.0,   1.0, 0.92, 0.1,
                0.15, 0.02, 0.70,  1.0, 0.25, 0.65,  0.20, 0.95, 0.75,  1.0, 0.95, 0.80
            ]
            let keyBase: UInt64 = 101
            let keyDraft: UInt64 = 202
            let c1 = lutIdentity.withUnsafeBufferPointer {
                cacheLutFn(objectPointer(device as AnyObject), keyBase, 2, $0.baseAddress, UInt32($0.count), 0, 0, 0, 1, 1, 1)
            }
            let c2 = lutWarmTint.withUnsafeBufferPointer {
                cacheLutFn(objectPointer(device as AnyObject), keyDraft, 2, $0.baseAddress, UInt32($0.count), 0, 0, 0, 1, 1, 1)
            }
            guard c1 == 1 && c2 == 1 && isCachedFn(objectPointer(device as AnyObject), keyBase) == 1 &&
                  isCachedFn(objectPointer(device as AnyObject), keyDraft) == 1 else {
                throw ValidationFailure.message("Failed to cache 3D preview LUTs")
            }

            let texDesc = MTLTextureDescriptor.texture2DDescriptor(
                pixelFormat: .rgba8Unorm,
                width: 480,
                height: 270,
                mipmapped: false
            )
            texDesc.usage = [.renderTarget, .shaderRead]
            texDesc.storageMode = .shared
            guard let targetTex = device.makeTexture(descriptor: texDesc) else {
                throw ValidationFailure.message("Failed to allocate preview validation target texture")
            }

            // 1. Validate all 10 diorama scenes render non-black pixels cleanly under shader validation
            for sceneId in Int32(0)...Int32(9) {
                let cond: Int32 = (sceneId == 3 || sceneId == 9) ? 5 : (sceneId == 1 ? 1 : 0)
                let u = buildUniforms(sceneId: sceneId, condMode: cond, timeSeconds: 0.75, compareEnabled: false,
                                      splitPos: -1.0, draftClouds: sceneId == 1 ? SIMD3<Float>(0.68, 0.31, 0.74) : .zero)
                guard let cmdBuf = queue.makeCommandBuffer() else {
                    throw ValidationFailure.message("Failed to create command buffer")
                }
                let rc = u.withUnsafeBytes { bytes in
                    renderFn(
                        objectPointer(device as AnyObject),
                        objectPointer(cmdBuf as AnyObject),
                        objectPointer(fence as AnyObject),
                        objectPointer(targetTex as AnyObject),
                        bytes.baseAddress,
                        UInt32(bytes.count),
                        0,
                        0,
                        nil,
                        nil,
                        0
                    )
                }
                cmdBuf.commit()
                cmdBuf.waitUntilCompleted()
                guard cmdBuf.status == .completed && rc == 1 else {
                    throw ValidationFailure.message("Scene \(sceneId) failed: rc=\(rc) status=\(cmdBuf.status.rawValue)")
                }
                let center = readPixel(targetTex, x: 240, y: 135)
                let skyOrUpper = readPixel(targetTex, x: 120, y: 40)
                let totalLuma = Int(center.0) + Int(center.1) + Int(center.2)
                    + Int(skyOrUpper.0) + Int(skyOrUpper.1) + Int(skyOrUpper.2)
                guard totalLuma > 0 && center.3 == 255 else {
                    throw ValidationFailure.message("Scene \(sceneId) produced empty/black/invalid alpha output: center=\(center) upper=\(skyOrUpper)")
                }
            }

            // 2. Validate split-screen comparison + dual 3D LUT + strong exposure difference
            let splitUniforms = buildUniforms(
                sceneId: 5, // SCENE_COLOR_CONTRAST
                condMode: 0,
                timeSeconds: 0.0,
                compareEnabled: true,
                splitPos: 0.5,
                baseTonemap: 0,
                baseExposure: -1.8,
                baseSaturation: 0.2,
                baseLutStrength: 0.0,
                draftTonemap: 4,
                draftExposure: 1.4,
                draftSaturation: 1.5,
                draftLutStrength: 1.0
            )
            guard let splitCmd = queue.makeCommandBuffer() else {
                throw ValidationFailure.message("Failed to allocate split command buffer")
            }
            let splitRc = splitUniforms.withUnsafeBytes { bytes in
                renderFn(
                    objectPointer(device as AnyObject),
                    objectPointer(splitCmd as AnyObject),
                    objectPointer(fence as AnyObject),
                    objectPointer(targetTex as AnyObject),
                    bytes.baseAddress,
                    UInt32(bytes.count),
                    keyBase,
                    keyDraft,
                    nil,
                    nil,
                    0
                )
            }
            splitCmd.commit()
            splitCmd.waitUntilCompleted()
            guard splitCmd.status == .completed && splitRc == 1 else {
                throw ValidationFailure.message("Split-screen render failed: rc=\(splitRc)")
            }
            let leftHalf = readPixel(targetTex, x: 100, y: 150)
            let rightHalf = readPixel(targetTex, x: 380, y: 150)
            let diff = abs(Int(leftHalf.0) - Int(rightHalf.0))
                + abs(Int(leftHalf.1) - Int(rightHalf.1))
                + abs(Int(leftHalf.2) - Int(rightHalf.2))
            guard diff >= 40 else {
                throw ValidationFailure.message("Split-screen halves did not diverge as expected: left=\(leftHalf) right=\(rightHalf)")
            }

            print("Style preview native validation passed (10 scenes + split-screen dual LUT, mode=\(initStatus))")
        } catch {
            fputs("Style preview native validation FAILED: \(error)\n", stderr)
            exit(EXIT_FAILURE)
        }
    }
}
