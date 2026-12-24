import Foundation
import Metal
import simd

// Offscreen regression test: all readbacks happen after command completion,
// outside Minecraft's render loop.
private struct Params {
    var extents: SIMD4<UInt32>
    var physicalAndFlags: SIMD4<UInt32>
    var jitter: SIMD4<Float> = .zero
}

private func require(_ condition: @autoclosure () -> Bool, _ message: String) {
    guard condition() else { fatalError(message) }
}

@main
private struct LocalRayTemporalReactiveValidation {
    static func main() throws {
        guard let device = MTLCreateSystemDefaultDevice(),
              let queue = device.makeCommandQueue(), CommandLine.arguments.count == 2 else {
            fatalError("Expected a Metal device and the compiled metallib path")
        }
        let library = try device.makeLibrary(URL: URL(fileURLWithPath: CommandLine.arguments[1]))
        func pipeline(_ fragment: String) throws -> MTLRenderPipelineState {
            let desc = MTLRenderPipelineDescriptor()
            desc.vertexFunction = library.makeFunction(name: "metallum_hdr_vs")
            desc.fragmentFunction = library.makeFunction(name: fragment)
            desc.colorAttachments[0].pixelFormat = .r8Unorm
            desc.colorAttachments[0].isBlendingEnabled = true
            desc.colorAttachments[0].rgbBlendOperation = .max
            desc.colorAttachments[0].alphaBlendOperation = .max
            desc.colorAttachments[0].sourceRGBBlendFactor = .one
            desc.colorAttachments[0].destinationRGBBlendFactor = .one
            desc.colorAttachments[0].sourceAlphaBlendFactor = .one
            desc.colorAttachments[0].destinationAlphaBlendFactor = .one
            desc.colorAttachments[1].pixelFormat = .r8Unorm
            return try device.makeRenderPipelineState(descriptor: desc)
        }
        let currentPipeline = try pipeline("metallum_god_ray_local_temporal_reactive_current_fs")
        let historyPipeline = try pipeline("metallum_god_ray_local_temporal_reactive_history_fs")
        func texture(_ format: MTLPixelFormat, _ width: Int, _ height: Int,
                     _ usage: MTLTextureUsage, _ storage: MTLStorageMode = .shared) -> MTLTexture {
            let desc = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: format, width: width,
                                                                 height: height, mipmapped: false)
            desc.usage = usage
            desc.storageMode = storage
            guard let result = device.makeTexture(descriptor: desc) else { fatalError("Texture allocation failed") }
            return result
        }
        func upload<T>(_ texture: MTLTexture, _ values: [T]) {
            values.withUnsafeBytes { bytes in
                texture.replace(region: MTLRegionMake2D(0, 0, texture.width, texture.height), mipmapLevel: 0,
                                withBytes: bytes.baseAddress!, bytesPerRow: texture.width * MemoryLayout<T>.stride)
            }
        }
        func depth(_ clear: Double) -> MTLTexture {
            let value = texture(.depth32Float, 8, 8, [.renderTarget, .shaderRead], .private)
            let command = queue.makeCommandBuffer()!
            let pass = MTLRenderPassDescriptor()
            pass.depthAttachment.texture = value
            pass.depthAttachment.loadAction = .clear
            pass.depthAttachment.storeAction = .store
            pass.depthAttachment.clearDepth = clear
            command.makeRenderCommandEncoder(descriptor: pass)!.endEncoding()
            command.commit()
            command.waitUntilCompleted()
            require(command.status == .completed, "Depth initialization failed")
            return value
        }
        // A distant pixel visible through a small gap can have only shorter
        // rays nearby. Preserve their common path but reject light behind a wall.
        let celestial = MTLRenderPipelineDescriptor()
        celestial.vertexFunction = library.makeFunction(name: "metallum_hdr_vs")
        celestial.fragmentFunction = library.makeFunction(name: "metallum_god_ray_celestial_composite_fs")
        celestial.colorAttachments[0].pixelFormat = .rgba16Float
        let composite = try device.makeRenderPipelineState(descriptor: celestial)
        let scene = depth(0.05 / 40.0)
        let low = texture(.rgba16Float, 4, 4, .shaderRead)
        let result = texture(.rgba16Float, 8, 8, .renderTarget)
        var packet = [SIMD4<Float>](repeating: .zero, count: 16)
        packet[0].x = 1
        packet[1].y = 1
        packet[2].w = 20
        packet[3].z = -1
        packet[11] = SIMD4(Float(bitPattern: 8), Float(bitPattern: 8), Float(bitPattern: 4), Float(bitPattern: 4))
        packet[12] = SIMD4(0.05, 128, 128, 128)
        for endpoint in [Float16(20), 0, 100] {
            upload(low, Array(repeating: SIMD4<Float16>(0.25, 0, 0, endpoint), count: 16))
            let pass = MTLRenderPassDescriptor()
            pass.colorAttachments[0].texture = result
            pass.colorAttachments[0].storeAction = .store
            let command = queue.makeCommandBuffer()!
            let encoder = command.makeRenderCommandEncoder(descriptor: pass)!
            encoder.setRenderPipelineState(composite)
            encoder.setFragmentTexture(low, index: 0)
            encoder.setFragmentTexture(scene, index: 1)
            packet.withUnsafeBytes { encoder.setFragmentBytes($0.baseAddress!, length: $0.count, index: 0) }
            encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
            encoder.endEncoding()
            command.commit()
            command.waitUntilCompleted()
            require(command.status == .completed, "Celestial composite failed")
            var center = SIMD4<Float16>.zero
            result.getBytes(&center, bytesPerRow: 8, from: MTLRegionMake2D(4, 4, 1, 1), mipmapLevel: 0)
            require(center.x == (endpoint == 20 ? 0.25 : 0), "Invalid gap radiance for endpoint \(endpoint)")
        }
        print("Celestial gap, invalid endpoint and foreground occlusion passed")

        // Look along the light. Each ray stays at one shadow UV while its
        // neighbors sweep fractional texels. The repeating leaf transmission
        // mask must give the same 1/4 of open-sky radiance in every lane.
        celestial.fragmentFunction = library.makeFunction(name: "metallum_god_ray_celestial_integrate_fs")
        let integrate = try device.makeRenderPipelineState(descriptor: celestial)
        let lowResult = texture(.rgba16Float, 4, 4, .renderTarget)
        let shadow = texture(.depth32Float, 8, 8, .shaderRead)
        let samplerDesc = MTLSamplerDescriptor()
        samplerDesc.compareFunction = .greaterEqual
        samplerDesc.minFilter = .linear
        samplerDesc.magFilter = .linear
        let comparison = device.makeSamplerState(descriptor: samplerDesc)!
        var air = packet
        air[4].x = 1
        air[5].y = 1
        air[6].z = 1
        air[9].z = -1
        air[10].w = 1
        air[12] = SIMD4(0.05, 8, 8, 8)
        air[13] = SIMD4(1, 0, 0, 1)
        var environment = [SIMD4<Float>](repeating: .zero, count: 40)
        environment[12].w = 1
        environment[13].x = 1
        environment[16] = SIMD4(repeating: 8)
        environment[19] = SIMD4(0, Float(bitPattern: 1), 0, Float(bitPattern: 1))
        func integrateShadow(_ depths: [Float]) -> [Float] {
            upload(shadow, depths)
            let command = queue.makeCommandBuffer()!
            let pass = MTLRenderPassDescriptor()
            pass.colorAttachments[0].texture = lowResult
            pass.colorAttachments[0].storeAction = .store
            let encoder = command.makeRenderCommandEncoder(descriptor: pass)!
            encoder.setRenderPipelineState(integrate)
            encoder.setFragmentTexture(scene, index: 0)
            encoder.setFragmentTexture(low, index: 1)
            for slot in 13...15 {
                encoder.setFragmentTexture(shadow, index: slot)
                encoder.setFragmentSamplerState(comparison, index: slot)
            }
            air.withUnsafeBytes { encoder.setFragmentBytes($0.baseAddress!, length: $0.count, index: 0) }
            for y in 0..<4 {
                for x in 0..<4 {
                    // Collapse each projection onto one point in the shadow map.
                    environment[3] = SIMD4(Float(x) * 0.125 - 0.19, Float(y) * 0.125 - 0.19, 0.5, 1)
                    environment.withUnsafeBytes { encoder.setFragmentBytes($0.baseAddress!, length: $0.count, index: 26) }
                    encoder.setScissorRect(MTLScissorRect(x: x, y: y, width: 1, height: 1))
                    encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
                }
            }
            encoder.endEncoding()
            command.commit()
            command.waitUntilCompleted()
            require(command.status == .completed, "Celestial integration failed")
            var samples = [SIMD4<Float16>](repeating: .zero, count: 16)
            samples.withUnsafeMutableBytes {
                lowResult.getBytes($0.baseAddress!, bytesPerRow: 32, from: MTLRegionMake2D(0, 0, 4, 4), mipmapLevel: 0)
            }
            return samples.map { Float($0.x) }
        }
        let openSky = integrateShadow(Array(repeating: 0, count: 64))
        let opaque = integrateShadow(Array(repeating: 1, count: 64))
        let leaves = integrateShadow((0..<64).map { (($0 % 8) | ($0 / 8)) & 1 == 0 ? 0 : 1 })
        for i in openSky.indices {
            require(openSky[i] > 0.5 && opaque[i] == 0, "Invalid open or blocked shaft")
            require(abs(leaves[i] / openSky[i] - 0.25) < 0.001, "Leaf mask visible at shadow phase \(i)")
        }
        print("Celestial integration passed all 16 leaf phases, open sky and opaque blockers")

        let motion = texture(.rg16Float, 8, 8, .shaderRead)
        let previous = texture(.r8Unorm, 8, 8, .shaderRead)
        let near = texture(.rgba16Float, 2, 2, .shaderRead)
        let far = texture(.rgba16Float, 2, 2, .shaderRead)
        let worldDepth = depth(0.4)
        let handClear = depth(0.0)
        let handOccludes = depth(0.8)
        var motions = [SIMD2<Float16>](repeating: .zero, count: 64)
        var oldMask = [UInt8](repeating: 0, count: 64)
        let nearRays = [SIMD4<Float16>](repeating: .zero, count: 4)
        var farRays = nearRays
        upload(motion, motions); upload(previous, oldMask); upload(near, nearRays); upload(far, farRays)

        func render(_ params: Params, current: Bool, hand: MTLTexture) -> ([UInt8], [UInt8]) {
            let reactive = texture(.r8Unorm, 8, 8, [.renderTarget, .shaderRead])
            let history = texture(.r8Unorm, 8, 8, [.renderTarget, .shaderRead])
            var material = [UInt8](repeating: 0, count: 64)
            material[0] = 64
            upload(reactive, material)
            let command = queue.makeCommandBuffer()!
            let pass = MTLRenderPassDescriptor()
            pass.colorAttachments[0].texture = reactive
            pass.colorAttachments[0].loadAction = .load
            pass.colorAttachments[0].storeAction = .store
            pass.colorAttachments[1].texture = history
            pass.colorAttachments[1].loadAction = .clear
            pass.colorAttachments[1].storeAction = .store
            let encoder = command.makeRenderCommandEncoder(descriptor: pass)!
            encoder.setRenderPipelineState(current ? currentPipeline : historyPipeline)
            encoder.setFragmentTexture(motion, index: 0)
            encoder.setFragmentTexture(previous, index: 1)
            if current {
                encoder.setFragmentTexture(near, index: 2)
                encoder.setFragmentTexture(far, index: 3)
                encoder.setFragmentTexture(worldDepth, index: 4)
                encoder.setFragmentTexture(hand, index: 5)
            }
            var uniforms = params
            encoder.setFragmentBytes(&uniforms, length: MemoryLayout<Params>.stride, index: 1)
            encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
            encoder.endEncoding()
            command.commit()
            command.waitUntilCompleted()
            require(command.status == .completed, "Reactive shader command failed: \(String(describing: command.error))")
            var result = [UInt8](repeating: 0, count: 64)
            var currentOnly = result
            reactive.getBytes(&result, bytesPerRow: 8, from: MTLRegionMake2D(0, 0, 8, 8), mipmapLevel: 0)
            history.getBytes(&currentOnly, bytesPerRow: 8, from: MTLRegionMake2D(0, 0, 8, 8), mipmapLevel: 0)
            return (result, currentOnly)
        }
        require(MemoryLayout<Params>.stride == 48, "Reactive params ABI changed")
        let full = Params(extents: SIMD4(8, 8, 8, 8), physicalAndFlags: SIMD4(8, 8, 0, 1))
        farRays[3] = SIMD4(1, 0, 0, 1)
        upload(far, farRays)
        let (current, currentHistory) = render(full, current: true, hand: handClear)
        require(current[2 + 2 * 8] == 255 && currentHistory[2 + 2 * 8] == 255,
                "A far-side neighboring ray was not marked reactive")
        require(current[0] == 64, "Existing material reactive mask was not preserved")
        let (occluded, _) = render(full, current: true, hand: handOccludes)
        require(occluded[2 + 2 * 8] == 0, "Foreground hand must occlude the current ray mask")

        oldMask[3 + 2 * 8] = 255
        motions[2 + 2 * 8] = SIMD2(1, 0)
        upload(previous, oldMask); upload(motion, motions)
        let previousValid = Params(extents: SIMD4(8, 8, 8, 8), physicalAndFlags: SIMD4(8, 8, 1, 0))
        let (removed, removedHistory) = render(previousValid, current: false, hand: handClear)
        require(removed[2 + 2 * 8] == 255 && removedHistory[2 + 2 * 8] == 0,
                "Removed ray must invalidate reprojected history exactly once")
        require(removed[0] == 64, "History-only pass must preserve material mask")

        oldMask = [UInt8](repeating: 0, count: 64)
        motions = [SIMD2<Float16>](repeating: .zero, count: 64)
        oldMask[1 + 1 * 8] = 255
        upload(previous, oldMask); upload(motion, motions)
        let resized = Params(extents: SIMD4(8, 8, 4, 4), physicalAndFlags: SIMD4(8, 8, 1, 0))
        let (reprojected, _) = render(resized, current: false, hand: handClear)
        require(reprojected[3 + 3 * 8] == 255, "History reprojection failed across DRS extents")
        oldMask = [UInt8](repeating: 0, count: 64)
        oldMask[3 + 2 * 8] = 255
        upload(previous, oldMask)
        var jittered = previousValid
        jittered.jitter = SIMD4(0.25, 0, -0.25, 0)
        let (fractional, _) = render(jittered, current: false, hand: handClear)
        require(fractional[2 + 2 * 8] == 255,
                "Fractional jitter reprojection must include neighboring history pixels")
        let forced = Params(extents: SIMD4(4, 4, 4, 4), physicalAndFlags: SIMD4(8, 8, 0, 2))
        let (uncertain, _) = render(forced, current: false, hand: handClear)
        require(uncertain[2 + 2 * 8] == 255 && uncertain[7 + 7 * 8] == 0,
                "Uncertain history must invalidate only the active rectangle")
        print("Local God-Ray Temporal reactive GPU validation passed")
    }
}
