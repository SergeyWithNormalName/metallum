import Darwin
import Foundation
import Metal
import simd

private struct Failure: Error, CustomStringConvertible {
    let description: String
}

private typealias CreateFunction = @convention(c) (
    UnsafeRawPointer?, UnsafePointer<CChar>?, UInt32, UInt32, UInt32
) -> UnsafeMutableRawPointer?

// With GPU validation, bindingInfo alone can omit all resources other
// than the stage-in buffer, including the fragment texture and sampler
// lists. Request full reflection before checking either stage's ABI.
private let reflectionOptions: MTLPipelineOption = [.bindingInfo, .bufferTypeInfo]

private let width = 7
private let height = 4
private let row = 1
private let stride = 20
private let drawId = (5 << 5) | (3 << 2) | 2
private let regionId = 2
private let positions: [SIMD3<Float>] = [SIMD3(-1, -1, 0), SIMD3(3, -1, 0), SIMD3(-1, 3, 0)]
private let regionTranslation = SIMD3<Float>(0.25, -0.125, 0.5)
private let modelTranslation = SIMD3<Float>(0.125, 0.25, 0.125)
private let vertexColor: [UInt8] = [128, 64, 192, 171]
private let neutralLight = SIMD4<Float>(0.5, 0.25, 0.75, 0.5)

// This declaration doubles as an independent check of the shader stage interface.
private let fragmentSource = """
    #include <metal_stdlib>
    using namespace metal;
    constant bool probeDynamicGi [[function_constant(0)]];
    struct Input {
        float4 position [[position]];
        float4 litColor;
        float4 tintColor;
        float2 atlasUv;
        float2 fogDistance;
        float fadeFactor;
        float3 viewPosition;
        float skyVisibility;
        float blockLight;
        uint material [[flat]];
        uint positionCarrier [[flat]];
        float4 giLighting [[function_constant(probeDynamicGi)]];
    };
    fragment float4 terrain_vertex_probe(Input in [[stage_in]]) {
        switch (uint(in.position.x)) {
        case 0: return in.tintColor;
        case 1: return in.litColor;
        case 2: return float4(in.atlasUv, in.skyVisibility, in.blockLight);
        case 3: return float4(in.fogDistance, in.fadeFactor, in.position.z);
        case 4: return float4(in.viewPosition, float(in.positionCarrier));
        case 5: return float4(float(in.material), 0.0f, 0.0f, 1.0f);
        default: return probeDynamicGi ? in.giLighting : float4(0.0f);
        }
    }
    """

private func write<T>(_ value: T, to bytes: inout [UInt8], at offset: Int) {
    withUnsafeBytes(of: value) { source in
        bytes.replaceSubrange(offset..<(offset + source.count), with: source)
    }
}

private func globalsBytes() -> [UInt8] {
    var bytes = [UInt8](repeating: 0, count: 192)
    for matrixOffset in [0, 64] {
        for column in 0..<4 { write(Float(1), to: &bytes, at: matrixOffset + column * 20) }
    }
    let viewTranslation = regionTranslation + modelTranslation
    write(-viewTranslation.x, to: &bytes, at: 48)
    write(-viewTranslation.y, to: &bytes, at: 52)
    write(modelTranslation.x, to: &bytes, at: 112)
    write(modelTranslation.y, to: &bytes, at: 116)
    write(modelTranslation.z, to: &bytes, at: 120)
    write(Float(1.0 / 512.0), to: &bytes, at: 168)
    write(Float(1.0 / 1024.0), to: &bytes, at: 172)
    write(Float(1.0 / 16.0), to: &bytes, at: 176)
    return bytes
}

private func drawBytes() -> [UInt8] {
    var bytes = [UInt8](repeating: 0, count: 20)
    write(regionTranslation.x - 80, to: &bytes, at: 0)
    write(regionTranslation.y - 32, to: &bytes, at: 4)
    write(regionTranslation.z - 48, to: &bytes, at: 8)
    write(Int32(110), to: &bytes, at: 12)
    write(UInt32(regionId), to: &bytes, at: 16)
    return bytes
}

private func vertexBytes() -> [UInt8] {
    var bytes = [UInt8](repeating: 0, count: positions.count * stride)
    for (vertex, point) in positions.enumerated() {
        let base = vertex * stride
        var high: UInt32 = 0
        var low: UInt32 = 3 << 30  // Carrier 0xC, independent of the packed position.
        for axis in 0..<3 {
            let bits = UInt32((point[axis] + 8) * 32_768)
            let shift = UInt32(axis * 10)
            high |= (bits >> 10) << shift
            low |= (bits & 0x3ff) << shift
        }
        write(high, to: &bytes, at: base)
        write(low, to: &bytes, at: base + 4)
        bytes.replaceSubrange((base + 8)..<(base + 12), with: vertexColor)
        write(UInt16(0x9000), to: &bytes, at: base + 12)
        write(UInt16(0x5000), to: &bytes, at: base + 14)
        bytes.replaceSubrange((base + 16)..<(base + 20), with: [128, 188, 0x9a, UInt8(drawId)])
    }
    return bytes
}

private func vertexDescriptor() -> MTLVertexDescriptor {
    let descriptor = MTLVertexDescriptor()
    descriptor.layouts[5].stride = stride
    descriptor.layouts[5].stepFunction = .perVertex
    let formats: [MTLVertexFormat] = [.uint2, .uchar4Normalized, .ushort2, .uchar4]
    for (attribute, offset) in [0, 8, 12, 16].enumerated() {
        descriptor.attributes[attribute].format = formats[attribute]
        descriptor.attributes[attribute].offset = offset
        descriptor.attributes[attribute].bufferIndex = 5
    }
    return descriptor
}

private func sceneLinear(_ value: Float) -> Float {
    value <= 0.04045 ? value / 12.92 : pow((value + 0.055) / 1.055, 2.4)
}

private func validatePixels(_ pixels: [SIMD4<Float>], sky: Float, block: Float, gi: Bool) throws {
    let tint = SIMD4(sceneLinear(Float(vertexColor[0]) / 255), sceneLinear(Float(vertexColor[1]) / 255),
                     sceneLinear(Float(vertexColor[2]) / 255), Float(vertexColor[3]) / 255)
    let light = SIMD4(sceneLinear(neutralLight.x), sceneLinear(neutralLight.y), sceneLinear(neutralLight.z), neutralLight.w)
    let distance = positions.map { position -> SIMD2<Float> in
        let relative = position + regionTranslation
        return SIMD2(max(hypot(relative.x, relative.z), abs(relative.y)),
                     sqrt(relative.x * relative.x + relative.y * relative.y + relative.z * relative.z))
    }
    let y = (Float(row) + 0.5) * 2 / Float(height) - 1
    let xAtFog = 3.5 * 2 / Float(width) - 1
    let weightX = (xAtFog + 1) / 4
    let weightY = (y + 1) / 4
    let fog = distance[0] * (1 - weightX - weightY) + distance[1] * weightX + distance[2] * weightY
    let xAtView = 4.5 * 2 / Float(width) - 1
    let view = SIMD3<Float>(xAtView, y, 0) + regionTranslation + modelTranslation
    let giCoverage: Float = gi ? 128.0 / 255.0 : 0
    let expected = [
        tint,
        tint * light,
        SIMD4<Float>(0.125 + 1.0 / 512.0, 0.625 - 1.0 / 1024.0, sky, block),
        SIMD4<Float>(fog.x, fog.y, 0.625, 0.625),
        SIMD4<Float>(view.x, view.y, view.z, 12),
        SIMD4<Float>(154, 0, 0, 1),
        SIMD4<Float>(1, 2, 4, 1) * giCoverage
    ]
    let names = ["tint", "neutral light", "atlas and light", "fog, fade and clip depth", "view and carrier", "material", "GI"]
    for column in 0..<width {
        let actual = pixels[row * width + column]
        for component in 0..<4 where !(abs(actual[component] - expected[column][component]) < 0.0002) {
            throw Failure(description: "\(names[column]) differs: actual=\(actual) expected=\(expected[column])")
        }
    }
}

private func setVertexBytes(_ bytes: [UInt8], index: Int, encoder: MTLRenderCommandEncoder) {
    bytes.withUnsafeBytes { encoder.setVertexBytes($0.baseAddress!, length: $0.count, index: index) }
}

private struct GiFixture {
    let textures: [MTLTexture]
    let topology: MTLBuffer
    let camera: [UInt8]
    let params: [UInt8]

    init(device: MTLDevice) throws {
        let cameraBlock = SIMD3<Int32>(28_000_005, -50, -27_000_011)
        var camera = [UInt8](repeating: 0, count: 96)
        var params = [UInt8](repeating: 0, count: 208)
        for axis in 0..<3 {
            write(cameraBlock[axis], to: &camera, at: 64 + axis * 4)
            write(cameraBlock[axis] - 16, to: &params, at: axis * 4)
            write(Float(1.0 / 32.0), to: &params, at: 48 + axis * 4)
        }
        write(UInt32(1), to: &params, at: 96)  // Only the fine cascade is ready.
        write(UInt32(1), to: &params, at: 100) // Compact position carrier is safe.
        write(UInt32(5), to: &params, at: 104)
        write(UInt32(96), to: &params, at: 112)
        write(UInt32(2), to: &params, at: 116)
        write(UInt64.max, to: &params, at: 128)
        guard let topology = device.makeBuffer(length: 4, options: .storageModeShared) else {
            throw Failure(description: "Could not allocate the inactive GI topology binding")
        }
        topology.contents().storeBytes(of: UInt32(0), as: UInt32.self)

        // Strict carrier face 4 reads the second pair from the green atlas.
        let faceWord: UInt32 = 64 | (128 << 9) | (256 << 18) | (18 << 27)
        let facePair = SIMD4<UInt16>(0, 0, UInt16(truncatingIfNeeded: faceWord), UInt16(faceWord >> 16))
        let confidence = SIMD2<UInt8>(128, 1 << 3)
        self.textures = [
            try Self.atlas(device: device, format: .rgba16Unorm, texel: SIMD4<UInt16>.zero),
            try Self.atlas(device: device, format: .rgba16Unorm, texel: facePair),
            try Self.atlas(device: device, format: .rgba16Unorm, texel: SIMD4<UInt16>.zero),
            try Self.atlas(device: device, format: .rg8Unorm, texel: confidence)
        ]
        self.topology = topology
        self.camera = camera
        self.params = params
    }

    private static func atlas<T>(device: MTLDevice, format: MTLPixelFormat, texel: T) throws -> MTLTexture {
        let edge = 32
        let depth = 3 * edge
        let desc = MTLTextureDescriptor()
        desc.textureType = .type3D
        desc.pixelFormat = format
        desc.width = edge
        desc.height = edge
        desc.depth = depth
        desc.usage = .shaderRead
        desc.storageMode = .shared
        guard let texture = device.makeTexture(descriptor: desc) else {
            throw Failure(description: "Could not allocate GI probe atlas \(format)")
        }
        let texels = [T](repeating: texel, count: edge * edge * depth)
        let rowBytes = edge * MemoryLayout<T>.stride
        texels.withUnsafeBytes {
            texture.replace(region: MTLRegionMake3D(0, 0, 0, edge, edge, depth), mipmapLevel: 0, slice: 0,
                            withBytes: $0.baseAddress!, bytesPerRow: rowBytes, bytesPerImage: rowBytes * edge)
        }
        return texture
    }

    func bind(_ encoder: MTLRenderCommandEncoder) {
        setVertexBytes(camera, index: 16, encoder: encoder)
        setVertexBytes(params, index: 25, encoder: encoder)
        encoder.setVertexBuffer(topology, offset: 0, index: 28)
        encoder.setVertexBuffer(topology, offset: 0, index: 29)
        for (slot, texture) in textures.enumerated() { encoder.setVertexTexture(texture, index: 6 + slot) }
    }
}

private func validateVertex(device: MTLDevice, create: CreateFunction) throws {
    let probeLibrary = try device.makeLibrary(source: fragmentSource, options: nil)
    guard let queue = device.makeCommandQueue() else {
        throw Failure(description: "Could not create the terrain probe pipeline resources")
    }

    let outputDesc = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: .rgba32Float, width: width,
                                                              height: height, mipmapped: false)
    outputDesc.usage = .renderTarget
    outputDesc.storageMode = .shared
    let lightDesc = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: .rgba32Float, width: 1,
                                                             height: 1, mipmapped: false)
    lightDesc.usage = .shaderRead
    lightDesc.storageMode = .shared
    let sectionCount = (regionId + 1) * 256
    let unalignedRow = sectionCount * MemoryLayout<Int32>.stride
    let alignment = device.minimumLinearTextureAlignment(for: .r32Sint)
    let sectionRow = (unalignedRow + alignment - 1) / alignment * alignment
    let sectionDesc = MTLTextureDescriptor.textureBufferDescriptor(with: .r32Sint, width: sectionCount,
                                                                      resourceOptions: .storageModeShared, usage: .shaderRead)
    guard let light = device.makeTexture(descriptor: lightDesc), let output = device.makeTexture(descriptor: outputDesc),
          let timeBuffer = device.makeBuffer(length: sectionRow, options: .storageModeShared),
          let times = timeBuffer.makeTexture(descriptor: sectionDesc, offset: 0, bytesPerRow: sectionRow),
          let sampler = device.makeSamplerState(descriptor: MTLSamplerDescriptor()) else {
        throw Failure(description: "Could not allocate terrain probe textures or sampler")
    }
    var texel = neutralLight
    withUnsafeBytes(of: &texel) {
        light.replace(region: MTLRegionMake2D(0, 0, 1, 1), mipmapLevel: 0,
                      withBytes: $0.baseAddress!, bytesPerRow: $0.count)
    }
    let sectionTimes = timeBuffer.contents().bindMemory(to: Int32.self, capacity: sectionCount)
    sectionTimes.initialize(repeating: -1, count: sectionCount)
    sectionTimes[regionId * 256 + drawId] = 100

    let vertexData = vertexBytes()
    let globalsData = globalsBytes()
    let drawData = drawBytes()
    let devicePointer = UnsafeRawPointer(Unmanaged.passUnretained(device as AnyObject).toOpaque())
    let giFixture = try GiFixture(device: device)
    for features: UInt32 in [0, 2, 3, 4] {
        let handle = "terrain_vertex_sodium".withCString { create(devicePointer, $0, features, 0, 0) }
        guard let handle, let vertex = Unmanaged<AnyObject>.fromOpaque(handle).takeRetainedValue() as? MTLFunction else {
            throw Failure(description: "Could not specialize the packaged Sodium vertex for mask \(features)")
        }
        var gi = (features & 4) != 0
        let fragmentConstants = MTLFunctionConstantValues()
        fragmentConstants.setConstantValue(&gi, type: .bool, index: 0)
        let desc = MTLRenderPipelineDescriptor()
        desc.vertexFunction = vertex
        desc.fragmentFunction = try probeLibrary.makeFunction(name: "terrain_vertex_probe", constantValues: fragmentConstants)
        desc.vertexDescriptor = vertexDescriptor()
        desc.colorAttachments[0].pixelFormat = .rgba32Float
        let (pipeline, reflection) = try device.makeRenderPipelineState(
            descriptor: desc, options: reflectionOptions)
        let vertexBuffers = Set(reflection?.vertexBindings.filter { $0.type == .buffer }.map(\.index) ?? [])
        let vertexTextures = Set(reflection?.vertexBindings.filter { $0.type == .texture }.map(\.index) ?? [])
        let sidecar = (features & 1) != 0
        guard vertexBuffers.contains(0), vertexBuffers.contains(4),
              vertexBuffers.contains(21) == sidecar, vertexBuffers.contains(22) == sidecar,
              [16, 25, 28, 29].allSatisfy({ vertexBuffers.contains($0) == gi }),
              [6, 7, 8, 9].allSatisfy({ vertexTextures.contains($0) == gi }) else {
            throw Failure(description: "Unexpected vertex bindings for mask \(features): buffers=\(vertexBuffers.sorted()) textures=\(vertexTextures.sorted())")
        }
        let render = MTLRenderPassDescriptor()
        render.colorAttachments[0].texture = output
        render.colorAttachments[0].loadAction = .clear
        render.colorAttachments[0].storeAction = .store
        guard let commands = queue.makeCommandBuffer(), let encoder = commands.makeRenderCommandEncoder(descriptor: render) else {
            throw Failure(description: "Could not start the terrain probe render encoder")
        }
        encoder.setRenderPipelineState(pipeline)
        setVertexBytes(globalsData, index: 0, encoder: encoder)
        setVertexBytes(drawData, index: 4, encoder: encoder)
        setVertexBytes(vertexData, index: 5, encoder: encoder)
        encoder.setVertexTexture(light, index: 2)
        encoder.setVertexSamplerState(sampler, index: 2)
        encoder.setVertexTexture(times, index: 3)
        if gi { giFixture.bind(encoder) }
        if sidecar {
            let raw = [UInt16](repeating: 248 | (68 << 8), count: positions.count)
            raw.withUnsafeBytes { encoder.setVertexBytes($0.baseAddress!, length: $0.count, index: 21) }
            var active: UInt32 = 1
            encoder.setVertexBytes(&active, length: MemoryLayout<UInt32>.stride, index: 22)
        }
        encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: positions.count)
        encoder.endEncoding()
        commands.commit()
        commands.waitUntilCompleted()
        guard commands.status == .completed else {
            throw Failure(description: "Terrain vertex execution failed: \(String(describing: commands.error))")
        }
        var pixels = [SIMD4<Float>](repeating: .zero, count: width * height)
        pixels.withUnsafeMutableBytes {
            output.getBytes($0.baseAddress!, bytesPerRow: width * MemoryLayout<SIMD4<Float>>.stride,
                            from: MTLRegionMake2D(0, 0, width, height), mipmapLevel: 0)
        }
        try validatePixels(pixels, sky: sidecar ? 0.25 : 0.75,
                           block: sidecar ? 1 : (features == 2 ? 0.5 : 0), gi: gi)
    }
    try validateVanillaVertices(device: device, create: create, queue: queue, probeLibrary: probeLibrary,
                                output: output, light: light, sampler: sampler)
}

private func validateVanillaVertices(
    device: MTLDevice, create: CreateFunction, queue: MTLCommandQueue, probeLibrary: MTLLibrary,
    output: MTLTexture, light: MTLTexture, sampler: MTLSamplerState
) throws {
    let camera = SIMD3<Int32>(28_000_005, -50, -27_000_011)
    var identity = [UInt8](repeating: 0, count: 64)
    for component in 0..<4 { write(Float(1), to: &identity, at: component * 20) }
    var projection = identity
    write(Float(0.625), to: &projection, at: 56)
    var vertices = [UInt8](repeating: 0, count: positions.count * 28)
    for (vertex, point) in positions.enumerated() {
        let base = vertex * 28
        for component in 0..<3 { write(point[component], to: &vertices, at: base + component * 4) }
        vertices.replaceSubrange((base + 12)..<(base + 16), with: vertexColor)
        write(Float(0.125), to: &vertices, at: base + 16)
        write(Float(0.625), to: &vertices, at: base + 20)
        write(UInt16(0xbf80), to: &vertices, at: base + 24)
        write(UInt16(0xccb0), to: &vertices, at: base + 26)
    }
    var directSection = [UInt8](repeating: 0, count: 16)
    var legacySection = identity + [UInt8](repeating: 0, count: 32)
    let terrain = identity + [UInt8](repeating: 0, count: 16)
    for component in 0..<3 {
        write(camera[component], to: &directSection, at: component * 4)
        write(camera[component], to: &legacySection, at: 80 + component * 4)
    }
    write(Float(0.625), to: &directSection, at: 12)
    write(Float(0.625), to: &legacySection, at: 64)
    let pointer = UnsafeRawPointer(Unmanaged.passUnretained(device as AnyObject).toOpaque())
    var gi = false
    let constants = MTLFunctionConstantValues()
    constants.setConstantValue(&gi, type: .bool, index: 0)
    let probe = try probeLibrary.makeFunction(name: "terrain_vertex_probe", constantValues: constants)
    for (renderPearl, multidraw) in [(false, false), (true, false), (true, true)] {
        let features: UInt32 = (1 << 19) | (renderPearl ? 1 << 20 : 0) | (multidraw ? 1 << 21 : 0) | 2
        let handle = "terrain_vertex_vanilla".withCString { create(pointer, $0, features, 0, 0) }
        guard let handle, let vertex = Unmanaged<AnyObject>.fromOpaque(handle).takeRetainedValue() as? MTLFunction else {
            throw Failure(description: "Could not specialize the vanilla terrain vertex for mask \(features)")
        }
        let descriptor = MTLRenderPipelineDescriptor()
        descriptor.vertexFunction = vertex
        descriptor.fragmentFunction = probe
        descriptor.colorAttachments[0].pixelFormat = .rgba32Float
        let layout = MTLVertexDescriptor()
        layout.layouts[0].stride = 28
        let formats: [MTLVertexFormat] = [.float3, .uchar4Normalized, .float2, .short2]
        for (attribute, offset) in [0, 12, 16, 24].enumerated() {
            layout.attributes[attribute].format = formats[attribute]
            layout.attributes[attribute].offset = offset
        }
        if multidraw {
            layout.layouts[1].stride = 16
            layout.layouts[1].stepFunction = .perInstance
            layout.attributes[4].format = .int3
            layout.attributes[4].bufferIndex = 1
            layout.attributes[5].format = .float
            layout.attributes[5].offset = 12
            layout.attributes[5].bufferIndex = 1
        }
        descriptor.vertexDescriptor = layout
        let pipeline = try device.makeRenderPipelineState(descriptor: descriptor)
        let pass = MTLRenderPassDescriptor()
        pass.colorAttachments[0].texture = output
        pass.colorAttachments[0].loadAction = .clear
        pass.colorAttachments[0].storeAction = .store
        guard let commands = queue.makeCommandBuffer(), let encoder = commands.makeRenderCommandEncoder(descriptor: pass) else {
            throw Failure(description: "Could not start the vanilla terrain probe")
        }
        var globals = [UInt8](repeating: 0, count: renderPearl ? 48 : 56)
        for component in 0..<3 { write(camera[component], to: &globals, at: component * 4) }
        encoder.setRenderPipelineState(pipeline)
        setVertexBytes(vertices, index: 0, encoder: encoder)
        setVertexBytes(globals, index: 5, encoder: encoder)
        setVertexBytes(projection, index: 6, encoder: encoder)
        if renderPearl { setVertexBytes(terrain, index: 8, encoder: encoder) }
        if multidraw {
            setVertexBytes(directSection, index: 1, encoder: encoder)
        } else {
            setVertexBytes(renderPearl ? directSection : legacySection, index: 10, encoder: encoder)
        }
        encoder.setVertexTexture(light, index: 2)
        encoder.setVertexSamplerState(sampler, index: 2)
        encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: positions.count)
        encoder.endEncoding()
        commands.commit()
        commands.waitUntilCompleted()
        guard commands.status == .completed else {
            throw Failure(description: "Vanilla terrain vertex execution failed: \(String(describing: commands.error))")
        }
        var pixels = [SIMD4<Float>](repeating: .zero, count: width * height)
        pixels.withUnsafeMutableBytes {
            output.getBytes($0.baseAddress!, bytesPerRow: width * MemoryLayout<SIMD4<Float>>.stride,
                            from: MTLRegionMake2D(0, 0, width, height), mipmapLevel: 0)
        }
        let base = row * width
        let expected: [(Int, SIMD4<Float>)] = [
            (2, SIMD4(0.125, 0.625, 176.0 / 240.0, 128.0 / 240.0)),
            (4, SIMD4(4.5 * 2 / Float(width) - 1, (Float(row) + 0.5) * 2 / Float(height) - 1, 0, 12)),
            (5, SIMD4(Float(0x180 | (60 << 9)), 0, 0, 1))
        ]
        for (column, values) in expected {
            let actual = pixels[base + column]
            for component in 0..<4 where !(abs(actual[component] - values[component]) < 0.0002) {
                throw Failure(description: "Vanilla mask \(features), column \(column): actual=\(actual) expected=\(values)")
            }
        }
        let actualFade = pixels[base + 3].z
        let actualDepth = pixels[base + 3].w
        guard abs(actualFade - (renderPearl ? 1 : 0.625)) < 0.0002, abs(actualDepth - 0.625) < 0.0002 else {
            throw Failure(description: "Vanilla mask \(features): fade=\(actualFade), depth=\(actualDepth)")
        }
    }
}

private func expandMetalHeader(_ name: String, directory: URL) throws -> String {
    let source = try String(contentsOf: directory.appendingPathComponent(name), encoding: .utf8)
    return try source.components(separatedBy: "\n").map { line in
        let prefix = "#include \""
        guard line.hasPrefix(prefix), line.hasSuffix("\"") else { return line }
        return try expandMetalHeader(String(line.dropFirst(prefix.count).dropLast()), directory: directory)
    }.joined(separator: "\n")
}

private func validateFoliageAndWaterInputs(device: MTLDevice, directory: URL) throws {
    let source = try expandMetalHeader("MetallumTerrainSurface.h", directory: directory) + """

    using namespace metal;
    using namespace metallum_terrain;
    kernel void foliage_probe(texture2d<float> atlas [[texture(0)]], device float4* out [[buffer(0)]]) {
        float2 uv(0.25f), dx(0.5f,0), dy(0,0.5f);
        out[0] = float4(readLabPbrThinSssBlue(atlas, uv, dx, dy, false),
                        readLabPbrThinSssBlue(atlas, uv, dx, dy, true),
                        readLabPbrThinSssBlue(atlas, uv, 0.0f, 0.0f, true),
                        readLabPbrThinSssBlue(atlas, float2(-0.1f), dx, dy, false));
        const float3 up(0,1,0);
        out[1] = float4(waterNightSkyWeight(true, false, true, up, up, 0, 1, 1),
                        waterNightSkyWeight(true, true, true, up, up, 0, 1, 1),
                        waterNightSkyWeight(true, false, true, up, up, 0, 0, 1),
                        waterNightSkyWeight(true, false, true, up, up, 0, 1, 0));
        float3 wave = normalize(float3(0.08f, 1, 0));
        float3 sky = waterSkyNormal(up, wave);
        out[2] = float4(sky.x / wave.x, length(sky), waterSkyNormal(up, up).y, wave.x);
        // The red channel of the shared test atlas is clear reverse-Z.
        // No bottom means no transmitted background above the surface.
        constexpr sampler nearest(coord::normalized, address::clamp_to_edge, filter::nearest);
        WaterTransmission settings{0.55f, 0, 1, 0, 0, true, true, false, float4(0)};
        const float4 surface(0.4f, 0.6f, 0.8f, 0.5f);
        for (uint i = 0; i < 3; ++i) {
            settings.shoreOptics = (i == 0);
            settings.underwater = (i == 2);
            WaterSceneMix scene{};
            out[3+i] = waterRefractScene(surface, float2(2), float3(0,-5,-50), up, float2(0),
                    float4x4(1.0f), WaterStyleProfile{}, settings, scene, atlas, nearest, atlas, nearest);
        }
        // Legacy ALL, SUN, disabled, and an orphan SUN modifier.
        out[6] = float4(terrainLocalSssWeight(0.625f, 0x8102u), terrainLocalSssWeight(0.625f, 0x8302u),
                        terrainLocalSssWeight(0.625f, 0x8002u), terrainLocalSssWeight(0.625f, 0x8202u));
        // A waterfall can replace its background only while the opaque capture
        // still describes it. Test HDR rounding, a blue lake and a dark layer.
        float3 rock(1.5f, 0.25f, 0.125f);
        out[7] = float4(waterfallBackgroundConfidence(rock, rock),
                        waterfallBackgroundConfidence(rock, rock * 0.999f),
                        waterfallBackgroundConfidence(rock, float3(0.05f, 0.15f, 0.4f)),
                        waterfallBackgroundConfidence(float3(0.0f), float3(0.0f, 0.0f, 0.02f)));
        settings.underwater = false;
        settings.shoreOptics = true;
        for (uint i = 0; i < 2; ++i) {
            settings.fog = float4(surface.rgb, 0.5f * (i + 1));
            WaterSceneMix scene{};
            out[8+i] = waterRefractScene(surface, float2(2), float3(0,-5,-50), up, float2(0),
                    float4x4(1.0f), WaterStyleProfile{}, settings, scene, atlas, nearest, atlas, nearest);
        }
    }
    """
    let library = try device.makeLibrary(source: source, options: nil)
    let desc = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: .rgba8Unorm, width: 4, height: 4, mipmapped: true)
    desc.storageMode = .shared
    desc.usage = .shaderRead
    guard let kernel = library.makeFunction(name: "foliage_probe"), let atlas = device.makeTexture(descriptor: desc),
          let data = device.makeBuffer(length: 10 * MemoryLayout<SIMD4<Float>>.stride, options: .storageModeShared),
          let queue = device.makeCommandQueue(), let cmd = queue.makeCommandBuffer(),
          let enc = cmd.makeComputeCommandEncoder() else { throw Failure(description: "Foliage probe setup failed") }
    // Deliberately distinct mip sentinels identify the level actually read.
    for (level, blue) in [0, 128, 255].enumerated() {
        let size = 4 >> level
        let pixels = [UInt32](repeating: UInt32(blue) << 16, count: size * size)
        pixels.withUnsafeBytes {
            atlas.replace(region: MTLRegionMake2D(0, 0, size, size), mipmapLevel: level,
                          withBytes: $0.baseAddress!, bytesPerRow: size * 4)
        }
    }
    enc.setComputePipelineState(try device.makeComputePipelineState(function: kernel))
    enc.setTexture(atlas, index: 0)
    enc.setBuffer(data, offset: 0, index: 0)
    let one = MTLSize(width: 1, height: 1, depth: 1)
    enc.dispatchThreads(one, threadsPerThreadgroup: one)
    enc.endEncoding()
    cmd.commit()
    cmd.waitUntilCompleted()
    let result = data.contents().assumingMemoryBound(to: SIMD4<Float>.self)
    guard cmd.status == .completed, result[0].x == 1, abs(result[0].y - 128.0 / 255.0) < 0.001,
          result[0].z == 0, result[0].w == 0, result[1] == SIMD4<Float>(1,0,0,0) else {
        throw Failure(description: "Thin SSS mip selection or night sky gating failed: \(result[0]), \(result[1])")
    }
    guard simd_distance(result[8], SIMD4<Float>(0.3, 0.45, 0.6, 1)) < 0.00001,
          simd_distance(result[9], SIMD4<Float>(0.4, 0.6, 0.8, 1)) < 0.00001 else {
        throw Failure(description: "Clear-depth water did not fade into air fog: \(result[8]), \(result[9])")
    }
    guard result[7] == SIMD4<Float>(1, 1, 0, 0) else {
        throw Failure(description: "Waterfall lost the live background or blocked valid refraction: \(result[7])")
    }
    guard result[6] == SIMD4<Float>(0.625, 0, 0, 0) else {
        throw Failure(description: "Unexpected local Thin SSS contribution by mode: \(result[6])")
    }
    guard (0.0...0.20).contains(result[2].x), abs(result[2].y - 1) < 0.00001,
          result[2].z == 1, result[2].w > 0.07,
          result[3] == SIMD4<Float>(0.2, 0.3, 0.4, 1),
          result[4] == SIMD4<Float>(0.4, 0.6, 0.8, 0.5), result[5] == result[4] else {
        throw Failure(description: "Water sky slope or clear-depth transmission mismatch: \(result[2]), \(result[3]), \(result[4]), \(result[5])")
    }
    print("Generated and authored SSS masks, invalid UV and night sky gating passed")
}

private func validatePlantWind(device: MTLDevice, directory: URL) throws {
    let source = try expandMetalHeader("MetallumTerrainCommon.h", directory: directory) + """

    using namespace metal;
    using namespace metallum_terrain;
    kernel void wind_probe(device float4* out [[buffer(0)]]) {
        float3 p(2, 1, 4);
        float4 wind(24, 32, 0.25f, 1);
        out[0] = float4(swayPlant(p, 15, false, wind) - p, 0);
        out[1] = float4(swayPlant(p, 15, true, wind) - p, 0);
        out[2] = float4(swayPlant(p, 8, false, wind) - p, 0);
        out[3] = float4(swayPlant(p, 8, true, wind) - p, 0);
        out[4] = float4(swayPlant(p, 14, true, wind) - p, 0);
        out[5] = float4(swayPlant(p, 7, true, float4(wind.xyz, 0)) - p, 0);
        out[6] = float4(swayPlant(p, 7, true, float4(wind.xyz, 2)) - p, 0);
        float3 moved = p - float3(1,0,2);
        out[7] = float4(swayPlant(moved, 7, true, wind + float4(1,2,0,0)) - moved, 0);
        out[8] = float4(swayPlant(p, 15, true, wind + float4(0,0,0.01f,0)) - p, 0);
        uint plant = 15u | movingPlantFlag(15u, wind.w);
        out[9] = float4(plantWindReactive(plant, 8), plantWindReactive(plant, 15),
                        plantWindReactive(plant, 22), plantWindReactive(plant, 56));
        float3 farTip(22, 0, 0);
        out[10] = float4(swayPlant(farTip, 8, true, wind) - farTip,
                         float(movingPlantFlag(14u, 1) | movingPlantFlag(7u, 0)));
        float3 mid(15, 0, 0);
        // Preserve the wave phase while moving the camera into the fade band.
        out[11] = float4(swayPlant(mid, 15, true, float4(wind.xy + p.xz - mid.xz, wind.zw)) - mid, 0);
    }
    """
    let library = try device.makeLibrary(source: source, options: nil)
    guard let kernel = library.makeFunction(name: "wind_probe"),
          let buffer = device.makeBuffer(length: 12 * MemoryLayout<SIMD4<Float>>.stride, options: .storageModeShared),
          let queue = device.makeCommandQueue(), let cmd = queue.makeCommandBuffer(),
          let enc = cmd.makeComputeCommandEncoder() else { throw Failure(description: "Plant wind setup failed") }
    enc.setComputePipelineState(try device.makeComputePipelineState(function: kernel))
    enc.setBuffer(buffer, offset: 0, index: 0)
    let one = MTLSize(width: 1, height: 1, depth: 1)
    enc.dispatchThreads(one, threadsPerThreadgroup: one)
    enc.endEncoding()
    cmd.commit()
    cmd.waitUntilCompleted()
    let v = buffer.contents().assumingMemoryBound(to: SIMD4<Float>.self)
    func near(_ a: SIMD4<Float>, _ b: SIMD4<Float>) -> Bool {
        let d = a - b
        return abs(d.x) + abs(d.y) + abs(d.z) < 0.00001
    }
    guard cmd.status == .completed, v[0] == .zero, v[4] == .zero, v[5] == .zero,
          !near(v[1], .zero), near(v[1], v[2]), near(v[1] * 2, v[3]),
          near(v[3], v[6]), near(v[1], v[7]), !near(v[1], v[8]) else {
        throw Failure(description: "Plant roots, shared edge, rigid faces, strength or world phase changed")
    }
    guard near(v[9], SIMD4<Float>(0.55, 0.275, 0, 0)), v[9].w == 0, v[10] == .zero,
          near(v[11], v[1] * 0.5) else {
        throw Failure(description: "Wind displacement and Temporal mask fade diverged")
    }
    print("Plant wind passed (roots, tall plant seam, solid faces, strength, camera translation and time)")
}

private func validateLocalHighlights(device: MTLDevice, directory: URL) throws {
    let source = try expandMetalHeader("MetallumTerrainSpecular.h", directory: directory) + """

    using namespace metal;
    using namespace metallum_terrain;
    float probe(float x, float y, uint flags) {
        return terrainBoxEmitterCoverage(float3(x, y, 3), float3(0, 0, 1), float3(1e5, 1e5, 1),
                                         0.05f, (flags | 0x17u) & METALLUM_EMITTER_SHAPE_V1);
    }
    float lobe(float x, float y, float size, float roughness, bool reflected, float3 axis) {
        return terrainHighlight(float4(x, y, 4, size), float3(0,0,1), axis, roughness, true, reflected);
    }
    kernel void highlight_probe(device float4* out [[buffer(0)]]) {
        out[0] = float4(probe(0.48, 0.48, 8u), probe(0.57, 0, 8u),
                        probe(0.16, 0.16, 192u), probe(0.25, 0, 192u));
        out[1] = float4(probe(0.08, 0.14, 32u), probe(0.17, 0.06, 32u),
                        probe(0.285, -0.24, 64u), probe(0.285, -0.24, 96u));
        out[2] = float4(terrainMaskDepth(0.5f, 237u, true), terrainMaskDepth(0.5f, 1u, true),
                        terrainMaskDepth(0.5f, 237u, false), terrainMaskDepth(0.5f, 0x8eu, true));
        out[3] = float4(terrainMaskDepth(0.0005f, 253u, true), 0, 0, 0);
        float3 grain = terrainHighlightAxis(float3(0, 1, 0), true);
        float3 endOn = float3(0, 0, 1);
        out[4] = float4(lobe(0,0,0.5,0.2,false,grain), lobe(0.4,0,0.5,0.2,false,grain),
                        lobe(0.8,0,0.5,0.2,false,grain), lobe(0,0.8,0.5,0.2,false,grain));
        out[5] = float4(lobe(0,0,0.5,0.2,true,grain), lobe(0.4,0,0.085,0.2,false,grain),
                        lobe(0,0,0.5,0.4,false,grain), lobe(5,0,0.5,0.4,false,grain));
        const float3 fruit = float3(0.93f, 0.76f, 0.14f);
        const float3 leaf = float3(0.08f, 0.15f, 0.04f);
        out[7] = float4(terrainEmissionFloor(0xefu, fruit, float2(1), 1).r,
                        terrainEmissionFloor(0xefu, fruit, float2(112), 1).r,
                        terrainEmissionFloor(0xedu, fruit, float2(112), 1).r,
                        terrainEmissionFloor(0xefu, fruit, float2(1), 0).r);
        out[8] = float4(terrainEmissionFloor(0x2fu, leaf, float2(1), 1).g,
                        terrainEmissionFloor(0x2fu, leaf, float2(112), 1).g,
                        terrainEmissionFloor(5u, leaf, float2(1), 1).g,
                        terrainEmissionFloor(0x2fu, fruit, float2(112), 1).r);
        out[6] = float4(lobe(0.5,0,0.5,0.2,false,endOn), lobe(0,0.5,0.5,0.2,false,endOn),
                        lobe(-0.8,0,0.5,0.2,false,grain), lobe(0.8,0,0.5,0.2,false,endOn));
    }
    """
    let library = try device.makeLibrary(source: source, options: nil)
    guard let kernel = library.makeFunction(name: "highlight_probe"),
          let buffer = device.makeBuffer(length: 9 * MemoryLayout<SIMD4<Float>>.stride, options: .storageModeShared),
          let queue = device.makeCommandQueue(), let cmd = queue.makeCommandBuffer(),
          let enc = cmd.makeComputeCommandEncoder() else { throw Failure(description: "Highlight probe setup failed") }
    enc.setComputePipelineState(try device.makeComputePipelineState(function: kernel))
    enc.setBuffer(buffer, offset: 0, index: 0)
    let one = MTLSize(width: 1, height: 1, depth: 1)
    enc.dispatchThreads(one, threadsPerThreadgroup: one)
    enc.endEncoding()
    cmd.commit()
    cmd.waitUntilCompleted()
    let v = buffer.contents().assumingMemoryBound(to: SIMD4<Float>.self)
    let coverage = SIMD4<Float>(1, 0, 1, 0)
    guard cmd.status == .completed, v[0] == coverage, v[1] == coverage,
          v[2].x > 0.5, v[2].x < 0.50001, v[2].y == 0.5, v[2].z == 0.5, v[2].w == 0.5,
          v[3].x > 0.0005, v[3].x < 0.00050001 else {
        throw Failure(description: "Emitter shape or mask depth changed: \(v[0]), \(v[1]), \(v[2]), \(v[3])")
    }
    guard v[4].x > v[4].y, v[4].y > v[4].z, v[4].z > 2 * v[4].w, v[4].w > 0,
          v[5].x < v[4].x, v[5].y < v[4].y, v[5].z < v[4].x, v[5].w == 0,
          abs(v[6].x - v[6].y) < 0.0001, abs(v[6].z - v[4].z) < 0.0001, v[6].w < v[4].z else {
        throw Failure(description: "Anisotropic profile, view angle, roughness or reflection balance changed")
    }
    guard v[7].x > 3, v[7].x == v[7].y, v[7].z < 1, v[7].w == 0,
          v[8].x > 0, v[8].x < 0.15, v[8].x == v[8].y, v[8].z == 0, v[8].w > 2 else {
        throw Failure(description: "Berry, vine, distance or authored mask changed: \(v[7]), \(v[8])")
    }
    print("Anisotropic falloff, view angle, roughness and reflection balance passed")
    print("Local highlights passed (cube corners, lantern, torches and masked depth)")
}

private func validateOpaqueMetalOptics(device: MTLDevice, directory: URL) throws {
    let source = try expandMetalHeader("MetallumTerrainOpaqueOptics.h", directory: directory) + """

    using namespace metal;
    using namespace metallum_terrain;
    kernel void opaque_metal_optics_probe(
            constant TerrainEnvironment& env [[buffer(0)]],
            depth2d<float> shadow0 [[texture(0)]], sampler sampler0 [[sampler(0)]],
            depth2d<float> shadow1 [[texture(1)]], sampler sampler1 [[sampler(1)]],
            depth2d<float> shadow2 [[texture(2)]], sampler sampler2 [[sampler(2)]],
            texture2d<float> cloud [[texture(3)]], sampler cloudSampler [[sampler(3)]],
            device float4* out [[buffer(1)]]) {
        TerrainWorldTransform transform{float3x3(1.0f), int3(0), float3(0.0f), 5u};
        TerrainSunQuality quality{3u, false};
        const float skies[4] = {0.0f, 0.05f, 0.65f, 1.0f};
        for (int i = 0; i < 4; ++i) {
            TerrainVertexOut in{};
            in.viewPosition = float3(0.0f, 0.0f, -4.0f);
            in.skyVisibility = skies[i];
            in.material = 0x82u; // vanilla Iron Block (SurfaceKind::Metal, metalness 0.92)
            TerrainFragmentSurface surface{};
            surface.color = float4(0.08f, 0.08f, 0.08f, 1.0f);
            surface.unlitAlbedo = float3(0.72f);
            surface.diffuseAlbedo = surface.unlitAlbedo;
            surface.geometricNormal = float3(0.0f, 0.0f, 1.0f);
            surface.shadingNormal = surface.geometricNormal;
            surface.ambientOcclusion = 1.0f;
            const auto admission = classifyTerrainOptics(in.material, 0u, surface.geometricNormal,
                    in.skyVisibility, false, false, env);
            const auto optics = prepareTerrainOpaqueOptics(surface, in, admission, false, false, true, env,
                    transform, quality, WaterStyleProfile{}, shadow0, sampler0, shadow1, sampler1,
                    shadow2, sampler2, cloud, cloudSampler);
            out[i] = float4(optics.weight, surface.diffuseAlbedo.x, surface.color.r, surface.color.b);
        }
        // SmoothDielectric (0x84) stays active at zero sky without darkening dry diffuse.
        TerrainVertexOut smoothIn{};
        smoothIn.viewPosition = float3(0.0f, 0.0f, -4.0f);
        smoothIn.skyVisibility = 0.0f;
        smoothIn.material = 0x84u;
        TerrainFragmentSurface smoothSurface{};
        smoothSurface.color = float4(0.10f, 0.10f, 0.10f, 1.0f);
        smoothSurface.unlitAlbedo = float3(0.72f);
        smoothSurface.diffuseAlbedo = smoothSurface.unlitAlbedo;
        smoothSurface.geometricNormal = float3(0.0f, 0.0f, 1.0f);
        smoothSurface.shadingNormal = smoothSurface.geometricNormal;
        smoothSurface.ambientOcclusion = 1.0f;
        const auto smoothAdm = classifyTerrainOptics(smoothIn.material, 0u, smoothSurface.geometricNormal, 0.0f, false, false, env);
        const auto smoothOptics = prepareTerrainOpaqueOptics(smoothSurface, smoothIn, smoothAdm, false, false, true, env,
                transform, quality, WaterStyleProfile{}, shadow0, sampler0, shadow1, sampler1,
                shadow2, sampler2, cloud, cloudSampler);
        out[4] = float4(smoothOptics.weight, smoothSurface.diffuseAlbedo.x, smoothSurface.color.r, 0.0f);
        // Authored LabPBR metal (hasAuthoredSpecular = true, f0=230 Iron) preserves conductor diffuse suppression.
        TerrainVertexOut labIn{};
        labIn.viewPosition = float3(0.0f, 0.0f, -4.0f);
        labIn.skyVisibility = 0.5f;
        labIn.material = 0x80u;
        TerrainFragmentSurface labSurface{};
        labSurface.color = float4(0.10f, 0.10f, 0.10f, 1.0f);
        labSurface.unlitAlbedo = float3(0.72f);
        labSurface.diffuseAlbedo = labSurface.unlitAlbedo;
        labSurface.geometricNormal = float3(0.0f, 0.0f, 1.0f);
        labSurface.shadingNormal = labSurface.geometricNormal;
        labSurface.ambientOcclusion = 1.0f;
        labSurface.authoredSpecular = float4(0.9f, 230.0f / 255.0f, 0.0f, 0.0f);
        labSurface.hasAuthoredSpecular = true;
        const auto labAdm = classifyTerrainOptics(labIn.material, 0u, labSurface.geometricNormal, 0.5f, true, false, env);
        const auto labOptics = prepareTerrainOpaqueOptics(labSurface, labIn, labAdm, false, false, true, env,
                transform, quality, WaterStyleProfile{}, shadow0, sampler0, shadow1, sampler1,
                shadow2, sampler2, cloud, cloudSampler);
        out[5] = float4(labOptics.weight, labSurface.diffuseAlbedo.x, labSurface.color.r, 0.0f);
        for (int i = 0; i < 2; ++i) {
            float r = i == 0 ? 0.075f : 0.050f;
            float3 light(0,0,1), up(0,1,0);
            out[6+i] = float4(
                terrainCelestialProfile(light, light, up, 0.08f, i == 1),
                terrainCelestialProfile(normalize(float3(0.8f*r, 0.8f*r, 1)), light, up, 0.08f, i == 1),
                terrainCelestialProfile(normalize(float3(1.13f*r, 0, 1)), light, up, 0.08f, i == 1),
                terrainCelestialProfile(-light, light, up, 0.08f, i == 1));
        }
        out[8] = float4(terrainSkyAperture(SurfaceKind::Metal, 0), terrainSkyAperture(SurfaceKind::Metal, 0.25f),
                        terrainSkyAperture(SurfaceKind::Metal, 1), terrainSkyAperture(SurfaceKind::Stone, 0.25f));
    }
    """
    let library = try device.makeLibrary(source: source, options: nil)
    let depthDesc = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: .depth32Float, width: 1, height: 1, mipmapped: false)
    depthDesc.usage = .shaderRead
    let cloudDesc = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: .rgba8Unorm, width: 1, height: 1, mipmapped: false)
    cloudDesc.usage = .shaderRead
    let samplerDesc = MTLSamplerDescriptor()
    samplerDesc.compareFunction = .lessEqual
    let cloudSamplerDesc = MTLSamplerDescriptor()
    // Build TerrainEnvironment packet matching MetallumTerrainLighting.h (sizeof == 640).
    let envStride = 640
    let constants = MTLFunctionConstantValues()
    var zero: UInt32 = 0
    var hybridMode: UInt32 = 3
    constants.setConstantValue(&zero, type: .uint, index: 0)
    constants.setConstantValue(&zero, type: .uint, index: 1)
    constants.setConstantValue(&hybridMode, type: .uint, index: 2)
    let kernel = try library.makeFunction(name: "opaque_metal_optics_probe", constantValues: constants)
    guard let envBuf = device.makeBuffer(length: envStride, options: .storageModeShared),
          let outBuf = device.makeBuffer(length: 9 * MemoryLayout<SIMD4<Float>>.stride, options: .storageModeShared),
          let d0 = device.makeTexture(descriptor: depthDesc),
          let d1 = device.makeTexture(descriptor: depthDesc),
          let d2 = device.makeTexture(descriptor: depthDesc),
          let cTex = device.makeTexture(descriptor: cloudDesc),
          let s0 = device.makeSamplerState(descriptor: samplerDesc),
          let cSamp = device.makeSamplerState(descriptor: cloudSamplerDesc),
          let queue = device.makeCommandQueue(), let cmd = queue.makeCommandBuffer(),
          let enc = cmd.makeComputeCommandEncoder() else {
        throw Failure(description: "Opaque metal optics probe setup failed")
    }
    let floats = envBuf.contents().assumingMemoryBound(to: SIMD4<Float>.self)
    for i in 0..<(envStride / 16) { floats[i] = .zero }
    // Offsets in MetallumTerrainLighting.h: [12]=directionAndFlags (192), [14]=skyIrradiance (224), [19]=contract (304), [20]=worldUpAndMedium (320), [23]=materialContract (368)
    floats[12] = SIMD4<Float>(0.0, -1.0, 0.0, 0.0)
    floats[14] = SIMD4<Float>(0.04, 0.05, 0.10, 0.0)
    floats[20] = SIMD4<Float>(0.0, 1.0, 0.0, 0.0)
    let uints = envBuf.contents().assumingMemoryBound(to: SIMD4<UInt32>.self)
    uints[19] = SIMD4<UInt32>(0, 0, 0, 4096 | 4) // contract.w: surface & water reflections selected
    uints[23] = SIMD4<UInt32>(0, 0, 0, 0)
    enc.setComputePipelineState(try device.makeComputePipelineState(function: kernel))
    enc.setBuffer(envBuf, offset: 0, index: 0)
    enc.setBuffer(outBuf, offset: 0, index: 1)
    enc.setTexture(d0, index: 0); enc.setTexture(d1, index: 1); enc.setTexture(d2, index: 2); enc.setTexture(cTex, index: 3)
    enc.setSamplerState(s0, index: 0); enc.setSamplerState(s0, index: 1); enc.setSamplerState(s0, index: 2); enc.setSamplerState(cSamp, index: 3)
    let one = MTLSize(width: 1, height: 1, depth: 1)
    enc.dispatchThreads(one, threadsPerThreadgroup: one)
    enc.endEncoding()
    cmd.commit()
    cmd.waitUntilCompleted()
    let v = outBuf.contents().assumingMemoryBound(to: SIMD4<Float>.self)
    let expectedMetalDiffuse = 0.72 * (1.0 - 0.92 * 0.52)
    guard cmd.status == .completed else { throw Failure(description: "Opaque metal probe command failed") }
    for i in 0..<4 {
        guard v[i].x == 1.0,
              abs(v[i].y - Float(expectedMetalDiffuse)) < 1e-4,
              v[i].z >= 0.08, v[i].w >= v[i].z else {
            throw Failure(description: "Vanilla metal diffuse/body broken at sky index \(i): \(v[i])")
        }
    }
    for i in 6...7 {
        guard v[i].x > 0.98, v[i].y > 0.65, v[i].z < 0.35, v[i].w == 0 else {
            throw Failure(description: "Celestial lobe lost the source corners or leaked behind the receiver")
        }
    }
    guard v[8].x == 0, v[8].y > 0, v[8].y < 0.10, v[8].z == 1, v[8].w == 0.25 else {
        throw Failure(description: "Indirect sky aperture invalid")
    }
    guard v[0].z == 0.08, v[0].w == 0.08,
          v[1].w > v[0].w, v[2].w > v[1].w, v[3].w > v[2].w,
          v[4].x == 1.0, abs(v[4].y - 0.72) < 1e-4, abs(v[4].z - 0.10) < 1e-4,
          v[5].x == 1.0, v[5].y == 0.0, v[5].z > 0.0, v[5].z < 0.02 else {
        throw Failure(description: "Sky reflection continuity or LabPBR/SmoothDielectric contract failed: \(v[0]), \(v[3]), \(v[4]), \(v[5])")
    }
    print("Opaque metal optics validation passed (continuous weight/diffuse across skyVisibility 0..1, SmoothDielectric, LabPBR)")
}

// Exercise the exact L6 shortcut against its ordered four-tap fallback, all
// cube faces, both radial and plane tests, and explicit forced-fallback cases.
private func validateInteriorShadowFilter(device: MTLDevice, directory: URL) throws {
    let source = try expandMetalHeader("MetallumTerrainLocalShadows.h", directory: directory) + """
    using namespace metal;
    using namespace metallum_terrain;
    kernel void interior_probe(device uint* failure [[buffer(0)]],
            constant TerrainLocalShadow& shadow [[buffer(1)]],
            device const uint2* hits [[buffer(2)]], uint id [[thread_position_in_grid]]) {
        const uint face = (id / 32u) % 6u;
        const uint mode = id / (32u * 6u);
        const float2 uv = mode == 3u ? float2(0.99f, 0.45f)
                : (float2(id % 8u, (id / 8u) % 4u) - float2(3.5f, 1.5f)) * float2(0.13f, 0.27f);
        const float3 ray = cubeDirection(face, uv) * 2.0f;
        const float3 n = mode == 1u ? -cubeDirection(face, float2(0.0f)) : float3(0.0f);
        const uint base = mode == 2u ? 6u * 8u * 8u * 4u : 0u;
        const float distance = length(ray);
        float fast = 0.0f;
        const bool known = binaryInteriorVisibility(base, 8u, ray, distance, n, shadow, hits, fast);
        const float3 nearest = nearestCachedVisibility(base, 8u, ray, distance, n, shadow, hits);
        const float3 full = filteredCachedVisibility(base, 8u, ray, distance, n, nearest, shadow, hits);
        const float3 radial = filteredCachedVisibility(base, 8u, ray, distance, n, float3(0.0f),
                shadow, hits, true);
        const bool badRadial = mode != 1u && (!all(isfinite(radial)) || any(abs(radial - full) > 1e-6f));
        failure[id] = (badRadial || known != (mode < 2u) || (known &&
                (!isfinite(fast) || any(abs(full - fast) > 1e-6f)))) ? 1u : 0u;
    }
    """
    let library = try device.makeLibrary(source: source, options: nil)
    let cases = 4 * 6 * 32
    let page = 6 * 8 * 8 * 4
    var hits = [SIMD2<UInt32>](repeating: SIMD2(Float.infinity.bitPattern, UInt32.max), count: 2 * page)
    // At oblique angles 2.18 lies beyond the tangent plane but inside the
    // radial distance. It must cast a shadow only for the zero-normal case.
    let depths: [Float] = [1, 4, 2.18, 1.95]
    for tap in 0..<(page / 4) {
        let depth = depths[tap % 4]
        hits[4 * tap] = SIMD2(depth.bitPattern, 0xff000000)
        hits[page + 4 * tap] = SIMD2(Float(1).bitPattern, 0xff204080)
        hits[page + 4 * tap + 1] = SIMD2(Float(1.5).bitPattern, 0xff102040)
        hits[page + 4 * tap + 2] = SIMD2(Float(1.8).bitPattern, 0xff081020)
        hits[page + 4 * tap + 3] = SIMD2(max(depth, 1.9).bitPattern, 0xff000000)
    }
    var shadow = [UInt8](repeating: 0, count: 256)
    write(SIMD4<Int32>(0, 0, 0, Int32(hits.count)), to: &shadow, at: 64)
    guard let kernel = library.makeFunction(name: "interior_probe"),
          let out = device.makeBuffer(length: cases * MemoryLayout<UInt32>.stride, options: .storageModeShared),
          let atlas = hits.withUnsafeBytes({ device.makeBuffer(bytes: $0.baseAddress!, length: $0.count) }),
          let queue = device.makeCommandQueue(), let cmd = queue.makeCommandBuffer(),
          let enc = cmd.makeComputeCommandEncoder() else {
        throw Failure(description: "Cannot initialize interior L6 probe")
    }
    enc.setComputePipelineState(try device.makeComputePipelineState(function: kernel))
    enc.setBuffer(out, offset: 0, index: 0)
    shadow.withUnsafeBytes { enc.setBytes($0.baseAddress!, length: $0.count, index: 1) }
    enc.setBuffer(atlas, offset: 0, index: 2)
    enc.dispatchThreads(MTLSize(width: cases, height: 1, depth: 1),
                        threadsPerThreadgroup: MTLSize(width: 32, height: 1, depth: 1))
    enc.endEncoding()
    cmd.commit()
    cmd.waitUntilCompleted()
    guard cmd.status == .completed else { throw Failure(description: "L6 interior probe failed") }
    let results = out.contents().bindMemory(to: UInt32.self, capacity: cases)
    for i in 0..<cases where results[i] != 0 {
        throw Failure(description: "L6 interior shadow mismatch at case \(i)")
    }
}

private func validatePartialLocalShadowReceivers(device: MTLDevice, directory: URL) throws {
    let source = try expandMetalHeader("MetallumTerrainLocalShadows.h", directory: directory) + """

    using namespace metal;
    using namespace metallum_terrain;
    kernel void partial_receivers(device float* out [[buffer(0)]],
            constant TerrainEnvironment& environment [[buffer(1)]],
            constant MetallumLightingParamsV1& lighting [[buffer(2)]],
            constant TerrainLocalShadow& shadow [[buffer(3)]],
            device const TerrainVoxelProxies& proxies [[buffer(4)]],
            device const MetallumGpuLightV1* lights [[buffer(5)]],
            device const MetallumClusterHeaderV1* headers [[buffer(6)]],
            device const ushort* indices [[buffer(7)]],
            device const float4* worldLights [[buffer(8)]],
            device const uint4* refs [[buffer(9)]],
            device const uint2* hits [[buffer(10)]],
            uint id [[thread_position_in_grid]]) {
        const bool rail = id < 3u;
        const bool leaf = id >= 9u;
        const float3 direction = leaf ? normalize(float3(1, 0, 1)) : rail ? float3(0, 1, 0) : float3(1, 0, 0);
        const float3 normal = id >= 10u ? -direction : direction;
        const float depth = rail ? 2.4375f : 2.125f;
        const float3 position = lights[0].positionRadius.xyz - direction * depth;
        TerrainHalfDiffuseCapture capture{};
        out[id] = evaluateClusteredDirectMode<false, false, true, true>(
                position, normal, normal, float3(1.0f), leaf && id != 14u ? 0.6f : 0.0f,
                float2(0.5f), leaf || id == 7u ? 1.0f / 15.0f : 0.0f,
                environment, lighting, lights + (id == 8u ? 1u : 0u), headers, indices, worldLights, refs + id,
                shadow, proxies, hits, 0u, nullptr, float3(0.0f), capture, rail || leaf).r;
    }
    """
    let library = try device.makeLibrary(source: source, options: nil)
    let cases = 15
    guard let kernel = library.makeFunction(name: "partial_receivers"),
          let output = device.makeBuffer(length: cases * MemoryLayout<Float>.stride, options: .storageModeShared),
          let queue = device.makeCommandQueue(), let command = queue.makeCommandBuffer(),
          let encoder = command.makeComputeCommandEncoder() else {
        throw Failure(description: "Could not start the partial-surface shadow probe")
    }
    let faceEdge = 8
    let pageHits = 6 * faceEdge * faceEdge * 4
    let pageBytes = pageHits * MemoryLayout<SIMD2<UInt32>>.stride
    let visible = SIMD2(Float.infinity.bitPattern, UInt32.max)
    var hits = [SIMD2<UInt32>](repeating: visible, count: 4 * pageHits)
    // Blocker, open air, contact on the rail plane, and contact on the fence plane.
    for (page, distance) in [(0, Float(1)), (2, 2.4375), (3, 2.125)] {
        for tap in Swift.stride(from: page * pageHits, to: (page + 1) * pageHits, by: 4) {
            hits[tap] = SIMD2(distance.bitPattern, 0xff000000)
        }
    }
    var refs: [SIMD4<UInt32>] = [0, 1, 2, 0, 1, 3].map { SIMD4(1, UInt32($0 * pageBytes), 0, UInt32(faceEdge)) }
    refs += Array(repeating: SIMD4<UInt32>.zero, count: 3)
    // Crossed cutout: front, transmitted, blocked, stale, approximate and zero strength.
    var stale = refs[1]
    stale.x = 2
    refs += [refs[1], refs[1], refs[0], stale, .zero, refs[1]]
    var shadow = [UInt8](repeating: 0, count: 256)
    for column in 0..<4 { write(Float(1), to: &shadow, at: column * 20) }
    write(SIMD4<Int32>(0, 0, 0, Int32(hits.count)), to: &shadow, at: 64)
    write(SIMD4<UInt32>(5, 1, 96, 1), to: &shadow, at: 96)
    write(SIMD4<Int32>(-128, -128, -128, 256), to: &shadow, at: 160)
    write(SIMD4<UInt32>(0, 0, 1, 0), to: &shadow, at: 240)
    var lighting = [UInt8](repeating: 0, count: 256)
    write(SIMD4<UInt32>(1, 1, 6, 1), to: &lighting, at: 128)
    write(SIMD4<UInt32>(64, 64, 1, 0), to: &lighting, at: 144)
    write(SIMD4<UInt32>(6, 1, 1, 64), to: &lighting, at: 192)
    write(SIMD4<UInt32>(0, 0, 0, 1), to: &lighting, at: 208)
    let position = SIMD4<Float>(0.5, 0.5, -4.0, 8.0)
    var light = [UInt8](repeating: 0, count: 48)
    write(position, to: &light, at: 0)
    write(SIMD4<Float>(1, 1, 1, 1), to: &light, at: 16)
    write(SIMD4<UInt32>(0, 0, 0, 16), to: &light, at: 32)
    func bind<T>(_ values: [T], index: Int) {
        values.withUnsafeBytes { encoder.setBytes($0.baseAddress!, length: $0.count, index: index) }
    }
    guard let atlas = hits.withUnsafeBytes({ device.makeBuffer(bytes: $0.baseAddress!, length: $0.count) }) else {
        throw Failure(description: "Could not allocate the partial-surface shadow atlas")
    }
    encoder.setComputePipelineState(try device.makeComputePipelineState(function: kernel))
    encoder.setBuffer(output, offset: 0, index: 0)
    bind([UInt8](repeating: 0, count: 640), index: 1)
    bind(lighting, index: 2)
    bind(shadow, index: 3)
    bind([UInt8](repeating: 0, count: 1024), index: 4)
    var moving = light
    write(SIMD4<UInt32>.zero, to: &moving, at: 32)
    bind(light + moving, index: 5)
    bind([SIMD2<UInt32>](repeating: SIMD2(0, 1), count: 6), index: 6)
    bind([UInt16(0)], index: 7)
    bind([position], index: 8)
    bind(refs, index: 9)
    encoder.setBuffer(atlas, offset: 0, index: 10)
    encoder.dispatchThreads(MTLSize(width: cases, height: 1, depth: 1),
                            threadsPerThreadgroup: MTLSize(width: cases, height: 1, depth: 1))
    encoder.endEncoding()
    command.commit()
    command.waitUntilCompleted()
    let values = output.contents().bindMemory(to: Float.self, capacity: cases)
    guard command.status == .completed else {
        throw Failure(description: "Partial-surface shadow probe failed: \(String(describing: command.error))")
    }
    for first in [0, 3] {
        guard values[first] < 0.000001, values[first + 1] > 0.1,
              abs(values[first + 1] - values[first + 2]) < 0.000001 else {
            throw Failure(description: "Partial-surface blocker/open/contact mismatch at \(first): "
                + "\(values[first]), \(values[first + 1]), \(values[first + 2])")
        }
    }
    // Same geometry, no resident page. Only an unlit static fallback is rejected.
    guard values[6] < 0.000001, abs(values[7] - values[4]) < 0.000001,
          abs(values[8] - values[4]) < 0.000001 else {
        throw Failure(description: "Uncached static dark/lit and moving mismatch: "
            + "\(values[6]), \(values[7]), \(values[8])")
    }
    guard values[9] > 0.1, abs(values[10] - 0.6 * values[9]) < 0.000001,
          (11..<cases).allSatisfy({ abs(values[$0]) < 0.000001 }) else {
        throw Failure(description: "Unexpected local leaf transmission: " + String(describing: (9..<cases).map { values[$0] }))
    }
    print("Partial-surface shadow validation passed (rail and fence, blocked/open/contact)")
}

// Compare the production fragment path with the pre-optimization PCF then
// override rule (0cba0199). Separate draws prevent CSE between the two paths.
private func validateSeabedShadows(device: MTLDevice, directory: URL) throws {
    let source = try expandMetalHeader("MetallumTerrainEnvironment.h", directory: directory) + """

    using namespace metal;
    using namespace metallum_terrain;
    struct SunVertex { float4 position [[position]]; };
    vertex SunVertex sun_vertex(uint id [[vertex_id]]) {
        return {float4(id == 1u ? 3.0f : -1.0f, id == 2u ? 3.0f : -1.0f, 0.0f, 1.0f)};
    }
    fragment float4 sun_probe(float4 p [[position]], constant TerrainEnvironment &env [[buffer(0)]],
                              constant float4 *columns [[buffer(1)]], constant float4 *rows [[buffer(2)]],
                              constant uint &mode [[buffer(3)]], depth2d<float> map [[texture(0)]],
                              texture2d<float> clouds [[texture(1)]]) {
        constexpr sampler cmp(coord::normalized, address::clamp_to_edge, filter::linear, compare_func::greater_equal);
        constexpr sampler cloud(coord::normalized, address::repeat, filter::nearest);
        const float4 c = columns[uint(p.x)], r = rows[uint(p.y)];
        const bool back = r.w == 1 || r.w == 2;
        const bool sss = r.w == 1;
        const bool sun = r.w != 5;
        const float sky = r.w == 4 ? 0.0f : 1.0f;
        const float3 n(0.0f, back ? -1.0f : 1.0f, 0.0f);
        const float3 v(r.x * 0.25f - 1.125f, 0.0f, -r.y);
        const TerrainDiffuseReceiver receiver{v, n, n, float3(1.0f), sky, 1.0f, 0.75f, c.x / 255.0f, uint(c.y)};
        const TerrainWorldTransform world{float3x3(1.0f), int3(0, mode >= 3u ? -64 : 0, 0), float3(0), 5u};
        const TerrainSunQuality quality{r.w == 3 ? 2u : 3u, r.w == 3};
        const auto water = resolveWaterStyle(env.materialContract.x, env.styleWaterOptics0,
                env.styleWaterOptics1, env.styleWaterOptics2, env.styleWaterAbsorption,
                env.styleSurfaceAndWave, env.styleWaterTimingExt);
        if (mode == 5u) {
            float3 wall(1, 0, 0);
            TerrainDiffuseReceiver bark{v, wall, wall, float3(1), sky, 1, 0, 1, 0u};
            float3 light = terrainEnvironmentDiffuse<true>(bark, env, world, quality, true, false, float4(0),
                    TerrainGiAmbientMode::Off, water, map, cmp, map, cmp, map, cmp, clouds, cloud, true);
            return float4(light, sky);
        }
        if (mode == 4u) {
            // Compare opposite faces of the same leaf under the same sun. Outside
            // the last cascade there is no shadow to mask excessive transmission.
            uint x = uint(p.x), y = uint(p.y);
            float cosine = float(x % 8u) / 7.0f;
            float3 face(sqrt(1.0f - cosine * cosine), cosine, 0.0f);
            float pigment = x < 8u ? 0.025f : 0.75f;
            float strength = y < 5u ? 0.0f : y < 10u ? 0.63f : y < 15u ? 1.5f : 3.0f;
            float3 eye(0, float(y % 5u) * 15.0f, -30.0f);
            TerrainDiffuseReceiver pair{eye, -face, -face, float3(pigment), 1, 1, strength, 1, 0u};
            float3 through = terrainEnvironmentDiffuse<true>(pair, env, world, quality, true, true, float4(0),
                    TerrainGiAmbientMode::Off, water, map, cmp, map, cmp, map, cmp, clouds, cloud);
            pair.normal = pair.shadowNormal = face;
            pair.viewPosition.y = -eye.y;
            float3 lit = terrainEnvironmentDiffuse<true>(pair, env, world, quality, true, true, float4(0),
                    TerrainGiAmbientMode::Off, water, map, cmp, map, cmp, map, cmp, clouds, cloud);
            return float4(through.x, lit.x, through.z, lit.z);
        }
        if (mode == 3u) {
            // Scan both parities and fractional positions, away from the clamp edge.
            const float2 uv = (float2(2.0f) + p.xy * 0.15f) * 0.125f;
            const float narrow = terrainTransmissionPcf(uv, 0.5f, 0.125f, true, map, cmp);
            const float wide = terrainTransmissionPcf(uv, 0.5f, 0.125f, false, map, cmp);
            // Half the rows face the light through a dark leaf, the rest have no sky.
            // Place the receiver beyond the cascade to isolate its directional response.
            const float3 leafNormal(0, -1, 0);
            const TerrainDiffuseReceiver leaf{float3(0,30,-30), leafNormal, leafNormal, float3(0.04f),
                    p.y < 10.0f ? 1.0f : 0.0f, 1.0f, 0.60f, 1.0f, 0u};
            float3 light = terrainEnvironmentDiffuse<true>(leaf, env, world, quality, true, true, float4(0),
                    TerrainGiAmbientMode::Off, water, map, cmp, map, cmp, map, cmp, clouds, cloud);
            return float4(narrow, wide, light.x, light.z);
        }
        if (mode == 0u) {
            // The three channels isolate directional, sky and ambient energy.
            // The PCF probe uses the corrected normal, even on rows with no direct light.
            const float pcf = terrainSunVisibility(v, float3(0,1,0), env, quality, map, cmp, map, cmp, map, cmp);
            const float weight = !sun ? 0.0f : sky * (sss ? 0.75f : back ? 0.0f : 1.0f);
            float visibility = weight > 0.0f ? pcf : 1.0f;
            if (c.z > 0.0f) visibility = 1.0f;
            const float gain = underwaterCausticGain(v, n, receiver.packedMaterial, receiver.receiverAlpha,
                    world.worldFromView, world.cameraBlock, world.cameraFraction, world.voxelVersion,
                    env.materialContract.x, env.materialContract.z == 1u, env.directionAndFlags.xyz,
                    env.directionalRadiance.rgb, env.materialWeatherAndTime.w, env.materialWeatherAndTime.z, water);
            const float indirect = sky * (back ? 0.30f : 1.0f) * mix(0.42f, 1.0f, visibility);
            float direct = weight * visibility;
            if (sss) direct *= 0.8f / 1.75f * (1.0f + 0.75f * (1.0f - visibility));
            return float4(float3(direct * 0.5f * gain, indirect, 0.125f) * terrainInversePi, pcf);
        }
        float3 rgb = mode == 1u
            ? terrainEnvironmentDiffuse<true>(receiver, env, world, quality, sun, sss, float4(0),
                    TerrainGiAmbientMode::Off, water, map, cmp, map, cmp, map, cmp, clouds, cloud)
            : terrainEnvironmentDiffuse<false>(receiver, env, world, quality, sun, sss, float4(0),
                    TerrainGiAmbientMode::Off, water, map, cmp, map, cmp, map, cmp, clouds, cloud);
        return float4(rgb, terrainSubmergedReceiver(receiver.packedMaterial, receiver.receiverAlpha) ? 1.0f : 0.0f);
    }
    """
    // Alpha in byte units, material, expected submerged flag. Adjacent lanes straddle both thresholds.
    let columns: [SIMD4<Float>] = [
        .init(191,0,0,0), .init(192,0,1,0), .init(254,0,1,0), .init(255,0,0,0),
        .init(191.49,0,0,0), .init(191.51,0,1,0), .init(254.49,0,1,0), .init(254.51,0,0,0),
        .init(0,256,1,0), .init(0,512,0,0), .init(255,769,1,0), .init(255,131,0,0),
        .init(-1,0,0,0), .init(256,256,1,0), .init(256,0,0,0), .init(0,0,0,0)
    ]
    // X texel, view depth, expected raw PCF, variant. Half the 8x8 map blocks reversed-Z.
    let rows: [SIMD4<Float>] = [
        .init(0,4,0,0), .init(3,4,1.0/3,0), .init(3.5,4,0.5,0), .init(4,4,2.0/3,0),
        .init(7,4,1,0), .init(-0.5,4,0,0), .init(-1,4,1,0), .init(3,4,1.0/3,1),
        .init(3,4,1.0/3,2), .init(3,4,0,3), .init(0,4,0,4), .init(0,4,0,5),
        .init(0,7,0.5,0), .init(0,8,1,0), .init(0,15,0.5,0), .init(0,20,0,0),
        .init(0,23,0.5,0), .init(0,25,1,0), .init(0,20,1,3), .init(0,7,0.5,3)
    ]
    let w = columns.count, h = rows.count
    let lib = try device.makeLibrary(source: source, options: nil)
    let desc = MTLRenderPipelineDescriptor()
    desc.vertexFunction = lib.makeFunction(name: "sun_vertex")
    desc.fragmentFunction = try lib.makeFunction(name: "sun_probe", constantValues: MTLFunctionConstantValues())
    desc.colorAttachments[0].pixelFormat = .rgba32Float
    let pipeline = try device.makeRenderPipelineState(descriptor: desc)
    func texture(_ format: MTLPixelFormat, _ w: Int, _ h: Int) throws -> MTLTexture {
        let d = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: format, width: w, height: h, mipmapped: false)
        d.storageMode = format == .depth32Float ? .private : .shared
        d.usage = format == .rgba32Float ? .renderTarget : .shaderRead
        guard let t = device.makeTexture(descriptor: d) else { throw Failure(description: "No sun probe texture") }
        return t
    }
    let depth = try texture(.depth32Float, 8, 8)
    let canopy = try texture(.depth32Float, 8, 8)
    let clouds = try texture(.r32Float, 1, 1)
    var transmission: Float = 0.5
    clouds.replace(region: MTLRegionMake2D(0, 0, 1, 1), mipmapLevel: 0, withBytes: &transmission, bytesPerRow: 4)
    guard let queue = device.makeCommandQueue(), let cmd = queue.makeCommandBuffer(),
          let upload = device.makeBuffer(length: 8 * 256, options: .storageModeShared),
          let blit = cmd.makeBlitCommandEncoder() else { throw Failure(description: "No sun probe command") }
    let pixels = upload.contents().assumingMemoryBound(to: Float.self)
    for y in 0..<8 { for x in 0..<8 { pixels[y * 64 + x] = x < 4 ? 0.75 : 0.25 } }
    blit.copy(from: upload, sourceOffset: 0, sourceBytesPerRow: 256, sourceBytesPerImage: 2048,
              sourceSize: MTLSize(width: 8, height: 8, depth: 1), to: depth,
              destinationSlice: 0, destinationLevel: 0, destinationOrigin: .init())
    guard let mask = device.makeBuffer(length: 8 * 256, options: .storageModeShared) else {
        throw Failure(description: "No canopy upload")
    }
    let blockers = mask.contents().assumingMemoryBound(to: Float.self)
    for y in 0..<8 { for x in 0..<8 { blockers[y * 64 + x] = (x | y) & 1 == 0 ? 0.25 : 0.75 } }
    blit.copy(from: mask, sourceOffset: 0, sourceBytesPerRow: 256, sourceBytesPerImage: 2048,
              sourceSize: MTLSize(width: 8, height: 8, depth: 1), to: canopy,
              destinationSlice: 0, destinationLevel: 0, destinationOrigin: .init())
    blit.endEncoding()

    // TerrainEnvironment ABI. Cascade zero shifts X by the normal bias. The
    // other cascades project to fixed lit and shadowed texels respectively.
    var env = [UInt8](repeating: 0, count: 640)
    func field(_ offset: Int, _ value: SIMD4<Float>) { write(value, to: &env, at: offset) }
    field(0, .init(1,0,0,0)); field(16, .init(1,0,0,0))
    field(48, .init(0,0,0.5,1)); field(112, .init(0.875,0,0.5,1)); field(176, .init(-0.875,0,0.5,1))
    field(192, .init(0,1,0,0)); field(208, .init(1,0,0,0)); field(224, .init(0,1,0,0))
    field(240, .init(0,0,0.125,0)); field(256, .init(8,16,24,0)); field(272, .init(0.125,0,0.25,1))
    field(288, .init(0.25,0.25,0.25,0)); field(320, .init(0,1,0,0)); field(352, .init(0,0,1,4))
    field(384, .init(0,0,16,16)); field(400, .init(8,1,1,0)); field(528, .init(0,0,0,0.5))
    field(608, .init(1,0,0,1)); field(624, .init(1,0,0,0))
    write(SIMD4<UInt32>(1,3,0,1), to: &env, at: 304)
    write(SIMD4<UInt32>(3,1,0,4), to: &env, at: 432)
    var outputs: [MTLTexture] = []
    for camera in UInt32(0)...1 {
        write(SIMD4<UInt32>(2,0,camera,0), to: &env, at: 368)
        for mode in UInt32(0)...5 {
            let target = try texture(.rgba32Float, w, h)
            outputs.append(target)
            let pass = MTLRenderPassDescriptor()
            pass.colorAttachments[0].texture = target
            pass.colorAttachments[0].loadAction = .dontCare
            pass.colorAttachments[0].storeAction = .store
            guard let enc = cmd.makeRenderCommandEncoder(descriptor: pass) else {
                throw Failure(description: "No sun probe render encoder")
            }
            enc.setRenderPipelineState(pipeline)
            env.withUnsafeBytes { enc.setFragmentBytes($0.baseAddress!, length: $0.count, index: 0) }
            columns.withUnsafeBytes { enc.setFragmentBytes($0.baseAddress!, length: $0.count, index: 1) }
            rows.withUnsafeBytes { enc.setFragmentBytes($0.baseAddress!, length: $0.count, index: 2) }
            var selector = mode
            enc.setFragmentBytes(&selector, length: 4, index: 3)
            enc.setFragmentTexture(mode == 3 ? canopy : depth, index: 0)
            enc.setFragmentTexture(clouds, index: 1)
            enc.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
            enc.endEncoding()
        }
    }
    cmd.commit()
    cmd.waitUntilCompleted()
    guard cmd.status == .completed else { throw Failure(description: "Sun probe failed \(String(describing: cmd.error))") }
    let samples = outputs.map { target in
        var result = [SIMD4<Float>](repeating: .zero, count: w * h)
        result.withUnsafeMutableBytes {
            target.getBytes($0.baseAddress!, bytesPerRow: w * 16, from: MTLRegionMake2D(0, 0, w, h), mipmapLevel: 0)
        }
        return result
    }
    var peakFilterError: Float = 0
    for camera in 0...1 {
        for i in 0..<(w * h) {
            let wall = samples[camera * 6 + 5][i]
            let aperture: Float = rows[i / w].w == 4 ? 0 : 1
            guard abs(wall.x - aperture * 0.24 / .pi) < 0.000002,
                  abs(wall.y - aperture * 0.64 / .pi) < 0.000002 else {
                throw Failure(description: "Side irradiance or closed cave mismatch at \(i): \(wall)")
            }
            let pair = samples[camera * 6 + 4][i]
            let grazing = i % 8 == 0
            let scatter = !grazing && i / w >= 5
            guard pair.x.isFinite, pair.y.isFinite, pair.x >= 0, pair.y >= 0,
                  (pair.x > 0) == scatter, (pair.y > 0) == !grazing,
                  pair.x <= 0.8 * pair.y + 0.000001, abs(pair.z - pair.w) < 0.000001 else {
                throw Failure(description: "Inverted thin material at column \(i % w), row \(i / w): \(pair)")
            }
            let leaf = samples[camera * 6 + 3][i]
            // 0.6 SSS, 45-degree alignment, gain 4 in dark pigment, 50% cloud visibility.
            let response: Float = 0.60 * 1.675 * 4
            let transmission: Float = 0.80 * response / (1 + response)
            let expected: Float = i / w < 10 ? 0.04 * 1.90 * transmission * 0.5 / .pi : 0
            // Allow one 8-bit interpolation step for bilinear depth comparisons.
            peakFilterError = max(peakFilterError, abs(leaf.x - 0.25), abs(leaf.y - 0.25))
            guard peakFilterError <= 1.0 / 256.0,
                  abs(leaf.z - expected) < 0.000002, abs(leaf.w - 0.005 / .pi) < 0.000002 else {
                throw Failure(description: "Canopy filter or scattering mismatch at \(i): \(leaf)")
            }
            let ref = samples[camera * 6][i]
            guard abs(ref.w - rows[i / w].z) < 0.000002 else {
                throw Failure(description: "PCF row \(i / w) returned \(ref.w), expected \(rows[i / w].z)")
            }
            for mode in 1...2 {
                let got = samples[camera * 6 + mode][i]
                guard got.w == columns[i % w].z, abs(got.x - ref.x) < 0.000002,
                      abs(got.y - ref.y) < 0.000002, abs(got.z - ref.z) < 0.000002 else {
                    throw Failure(description: "Sun probe x=\(i % w) y=\(i / w) camera=\(camera) mode=\(mode) got \(got), reference \(ref)")
                }
            }
        }
    }
    print("Canopy validation passed (2x2 and 4x4 PCF max error \(peakFilterError), opposite faces, backlight and zero sky)")
    print("Seabed PCF validation passed (\(w * h * 4) opaque and translucent RGB comparisons)")
}

private func validateSolidEnclosureSky(device: MTLDevice, directory: URL) throws {
    let source = try expandMetalHeader("MetallumTerrainEnvironment.h", directory: directory) + """

    using namespace metal;
    using namespace metallum_terrain;
    kernel void enclosure_sky_probe(
            constant TerrainEnvironment& env [[buffer(0)]],
            depth2d<float> shadow [[texture(0)]], sampler shadowSampler [[sampler(0)]],
            texture2d<float> cloud [[texture(1)]], sampler cloudSampler [[sampler(1)]],
            device float4* out [[buffer(1)]]) {
        const TerrainWorldTransform world{float3x3(1.0f), int3(0), float3(0.0f), 5u};
        const TerrainSunQuality quality{3u, false};
        const WaterStyleProfile water{};
        // Cases: (sky, normal.x, normal.y)
        // 0: open wall (1.0), 1: forest wall (0.87), 2: mid-room wall (0.60),
        // 3: deep-room wall (0.33), 4: sealed wall (0.0), 5: enclosed ceiling (0.60)
        const float skies[6] = {1.0f, 0.87f, 0.60f, 0.33f, 0.0f, 0.60f};
        const float3 normals[6] = {
            float3(1, 0, 0), float3(1, 0, 0), float3(1, 0, 0),
            float3(1, 0, 0), float3(1, 0, 0), float3(0, -1, 0)
        };
        for (int i = 0; i < 6; ++i) {
            TerrainDiffuseReceiver receiver{
                float3(0.0f, 0.0f, -4.0f), normals[i], normals[i], float3(1.0f),
                skies[i], 1.0f, 0.0f, 1.0f, 0u
            };
            float3 light = terrainEnvironmentDiffuse<true>(
                    receiver, env, world, quality, true, false, float4(0.0f),
                    TerrainGiAmbientMode::Off, water,
                    shadow, shadowSampler, shadow, shadowSampler, shadow, shadowSampler,
                    cloud, cloudSampler, true);
            out[i] = float4(light, skies[i]);
        }
    }
    """
    let library = try device.makeLibrary(source: source, options: nil)
    let depthDesc = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: .depth32Float, width: 1, height: 1, mipmapped: false)
    depthDesc.usage = .shaderRead
    let cloudDesc = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: .r32Float, width: 1, height: 1, mipmapped: false)
    cloudDesc.usage = .shaderRead
    let cmpDesc = MTLSamplerDescriptor()
    cmpDesc.compareFunction = .greaterEqual
    let cloudSampDesc = MTLSamplerDescriptor()

    var env = [UInt8](repeating: 0, count: 640)
    func field(_ offset: Int, _ value: SIMD4<Float>) { write(value, to: &env, at: offset) }
    field(0, .init(1, 0, 0, 0)); field(16, .init(1, 0, 0, 0))
    field(192, .init(0, 1, 0, 0))  // toLight = +Y (noon)
    field(208, .init(1, 0, 0, 0))  // directionalRadiance = R
    field(224, .init(0, 1, 0, 0))  // skyIrradiance = G
    field(240, .init(0, 0, 0, 0))  // ambientRadiance = 0
    field(256, .init(8, 16, 24, 0))
    field(272, .init(0, 0, 0, 0))
    field(320, .init(0, 1, 0, 0))  // worldUp = +Y
    write(SIMD4<UInt32>(1, 3, 0, 1), to: &env, at: 304)

    guard let kernel = try? library.makeFunction(name: "enclosure_sky_probe", constantValues: MTLFunctionConstantValues()),
          let outBuf = device.makeBuffer(length: 6 * MemoryLayout<SIMD4<Float>>.stride, options: .storageModeShared),
          let depth = device.makeTexture(descriptor: depthDesc),
          let cloud = device.makeTexture(descriptor: cloudDesc),
          let cmp = device.makeSamplerState(descriptor: cmpDesc),
          let cloudSamp = device.makeSamplerState(descriptor: cloudSampDesc),
          let queue = device.makeCommandQueue(), let cmd = queue.makeCommandBuffer(),
          let enc = cmd.makeComputeCommandEncoder() else {
        throw Failure(description: "Solid enclosure sky probe setup failed")
    }
    enc.setComputePipelineState(try device.makeComputePipelineState(function: kernel))
    env.withUnsafeBytes { enc.setBytes($0.baseAddress!, length: $0.count, index: 0) }
    enc.setBuffer(outBuf, offset: 0, index: 1)
    enc.setTexture(depth, index: 0); enc.setTexture(cloud, index: 1)
    enc.setSamplerState(cmp, index: 0); enc.setSamplerState(cloudSamp, index: 1)
    let one = MTLSize(width: 1, height: 1, depth: 1)
    enc.dispatchThreads(one, threadsPerThreadgroup: one)
    enc.endEncoding()
    cmd.commit()
    cmd.waitUntilCompleted()
    guard cmd.status == .completed else {
        throw Failure(description: "Solid enclosure sky probe failed")
    }
    let v = outBuf.contents().assumingMemoryBound(to: SIMD4<Float>.self)
    // Open sky (1.0): full ground bounce (0.24 / pi) and full lateral sky (0.64 / pi).
    guard abs(v[0].x - 0.24 / .pi) < 0.000002,
          abs(v[0].y - 0.64 / .pi) < 0.000002,
          // Forest wall (0.87): keeps strong lateral sky while damping ground bounce.
          v[1].y > 0.35 / .pi, v[1].x > 0, v[1].x < 0.10 / .pi,
          // Enclosed room wall (0.60): zero sunlit ground bounce, strongly damped sky.
          v[2].x == 0, v[2].y > 0, v[2].y < 0.06 / .pi,
          // Deep room wall (0.33): zero bounce, near-dark sky.
          v[3].x == 0, v[3].y > 0, v[3].y < 0.02 / .pi,
          // Sealed room (0.0): zero.
          v[4].x == 0, v[4].y == 0,
          // Enclosed ceiling (0.60): does not promote skyShadow to 1.0.
          v[5].x == 0, v[5].y > 0, v[5].y <= 0.60 * 0.30 * 0.42 / .pi else {
        throw Failure(description: "Solid enclosure sky probe mismatch: \(v[0]), \(v[1]), \(v[2]), \(v[3]), \(v[4]), \(v[5])")
    }
    print("Solid enclosure sky validation passed (open=\(v[0].y), forest=\(v[1].y), room=\(v[2].y), ceiling=\(v[5].y))")
}

private func validateRasterPipelines(device: MTLDevice, create: CreateFunction) throws {
    let devicePointer = UnsafeRawPointer(Unmanaged.passUnretained(device as AnyObject).toOpaque())
    let ambient: UInt32 = 1 << 3
    let halfDiffuse: UInt32 = 1 << 5
    let sparse: UInt32 = 1 << 6
    let tiled: UInt32 = 1 << 25
    let labPbr: UInt32 = 1 << 7
    let thinSss: UInt32 = 1 << 8
    let sunOnly: UInt32 = thinSss | (1 << 9)
    let reactive: UInt32 = 1 << 10
    let zeroSky: UInt32 = 1 << 11
    let capture: UInt32 = 1 << 12
    let lowSun: UInt32 = (1 << 13) | (1 << 14)
    let variants: [(String, UInt32, UInt32)] = [
        ("solid", 0, 6),
        ("cutout reactive", 1, 6 | reactive),
        ("cutout ambient low", 1, 2 | ambient | lowSun),
        ("solid zero sky", 0, 2 | zeroSky),
        ("solid authored", 0, 6 | labPbr | thinSss),
        ("cutout solar SSS", 1, 6 | sunOnly),
        ("solid authored solar SSS", 0, 6 | labPbr | sunOnly),
        ("sparse solid solar SSS", 0, 2 | halfDiffuse | sparse | sunOnly),
        ("half diffuse capture", 0, 2 | halfDiffuse | capture),
        ("sparse solid reactive", 0, 2 | halfDiffuse | sparse | reactive),
        ("sparse cutout reactive", 1, 2 | sparse | reactive),
        ("tile solid", 0, 2 | halfDiffuse | sparse | tiled),
        ("tile solid without field", 0, 2 | sparse | tiled),
        ("tile solid without field reactive", 0, 2 | sparse | tiled | reactive),
        ("tile solid reactive", 0, 2 | halfDiffuse | sparse | tiled | reactive),
        ("tile cutout SSS", 1, 2 | sparse | tiled | thinSss),
        ("tile cutout reactive", 1, 2 | sparse | tiled | reactive | thinSss)
    ]
    func function(_ name: String, _ features: UInt32, _ pass: UInt32, _ reflectionMode: UInt32 = 0) throws -> MTLFunction {
        let handle = name.withCString { create(devicePointer, $0, features, pass, reflectionMode) }
        guard let handle, let compiled = Unmanaged<AnyObject>.fromOpaque(handle).takeRetainedValue() as? MTLFunction else {
            throw Failure(description: "Could not specialize \(name), mask \(features), pass \(pass)")
        }
        return compiled
    }
    // Mirror MetalDevice.getOrCompileFunction. Passing fragment-only flags to
    // the vertex specialization can lose binding metadata under GPU validation.
    func sodiumVertex(_ features: UInt32, _ pass: UInt32) throws -> MTLFunction {
        try function("terrain_vertex_sodium", features & 0b111, pass == 1 ? 1 : 0)
    }
    for (label, pass, features) in variants {
        let descriptor = MTLRenderPipelineDescriptor()
        descriptor.label = label
        descriptor.vertexFunction = try sodiumVertex(features, pass)
        descriptor.fragmentFunction = try function("terrain_fragment_opaque", features, pass)
        descriptor.vertexDescriptor = vertexDescriptor()
        descriptor.colorAttachments[0].pixelFormat = features & capture != 0 ? .rgba32Float : .rgba16Float
        if features & reactive != 0 { descriptor.colorAttachments[1].pixelFormat = .r8Unorm }
        if features & sparse != 0 {
            descriptor.colorAttachments[2].pixelFormat = .rgba32Float
            if pass == 0 || features & tiled != 0 {
                descriptor.colorAttachments[3].pixelFormat = .rgba32Float
                descriptor.colorAttachments[4].pixelFormat = .rgba32Float
                if features & tiled == 0 { descriptor.colorAttachments[5].pixelFormat = .rg32Float }
            }
        }
        descriptor.depthAttachmentPixelFormat = .depth32Float
        let (_, reflection) = try device.makeRenderPipelineState(descriptor: descriptor, options: reflectionOptions)
        let wind = reflection?.vertexBindings.contains { $0.type == .buffer && $0.index == 23 } ?? false
        guard wind == (pass == 1) else { throw Failure(description: "Wrong plant wind binding for \(label), pass \(pass), bound=\(wind)") }
        let textures = Set(reflection?.fragmentBindings.filter { $0.type == .texture }.map(\.index) ?? [])
        guard textures.contains(1),
              textures.contains(3) == (features & labPbr != 0),
              textures.contains(4) == (features & (labPbr | thinSss) != 0),
              textures.contains(24) == (features & halfDiffuse != 0 && features & capture == 0),
              textures.contains(15) == (features & (ambient | zeroSky | capture | lowSun) == 0) else {
            throw Failure(description: "Unexpected fragment texture bindings for \(label): \(textures.sorted())")
        }
    }

    for (pass, flags): (UInt32, UInt32) in [(0, 0), (1, 0), (0, thinSss), (1, thinSss), (1, thinSss | labPbr)] {
        let descriptor = MTLRenderPipelineDescriptor()
        descriptor.label = "terrain sun shadow"
        descriptor.vertexFunction = try function("terrain_shadow_vertex_sodium", flags, pass)
        descriptor.fragmentFunction = try function("terrain_shadow_fragment", flags, pass)
        descriptor.vertexDescriptor = vertexDescriptor()
        descriptor.colorAttachments[0].pixelFormat = .r8Unorm
        descriptor.depthAttachmentPixelFormat = .depth32Float
        let (_, reflection) = try device.makeRenderPipelineState(descriptor: descriptor, options: reflectionOptions)
        let wind = reflection?.vertexBindings.contains { $0.type == .buffer && $0.index == 23 } ?? false
        guard wind == (pass == 1) else { throw Failure(description: "Wrong plant wind binding for shadow pass \(pass), flags \(flags), bound=\(wind)") }
        let textures = Set(reflection?.fragmentBindings.filter { $0.type == .texture }.map(\.index) ?? [])
        guard textures.contains(1) == (pass == 1),
              textures.contains(4) == (pass == 1 && (flags & thinSss) != 0) else {
            throw Failure(description: "Unexpected shadow atlas binding for pass \(pass)")
        }
    }
    let waterStars: UInt32 = 1 << 16
    let waterTextureWarp: UInt32 = 1 << 17
    let waterRefraction: UInt32 = 1 << 18
    let waterOnly: UInt32 = 1 << 24
    let waterOptions = waterStars | waterTextureWarp | waterRefraction
    let translucentVariants: [(label: String, mode: UInt32, reactive: Bool, options: UInt32)] = [
        ("dual off", 0, false, waterOptions),
        ("dual off without stars", 0, false, waterOptions & ~waterStars),
        ("dual hybrid", 3, false, waterOptions),
        ("dual hybrid solar SSS", 3, false, waterOptions | sunOnly),
        ("water only hybrid", 3, false, waterOptions | waterOnly),
        ("water only off with LabPBR", 0, false, waterOptions | waterOnly | labPbr),
        ("reactive off", 0, true, waterOptions),
        ("reactive hybrid", 3, true, waterOptions),
        ("reactive water only hybrid", 3, true, waterOptions | waterOnly | reactive),
        ("reactive water only off with LabPBR", 0, true, waterOptions | waterOnly | reactive | labPbr),
        ("reactive hybrid without stars", 3, true, waterOptions & ~waterStars),
        ("hybrid with fixed atlas UV", 3, true, waterOptions & ~waterTextureWarp),
        ("hybrid without water refraction", 3, true, waterOptions & ~waterRefraction),
        ("hybrid zero sky", 3, false, waterOptions | zeroSky),
        ("ambient off", 0, false, waterOptions | ambient),
        ("ambient hybrid with LabPBR", 3, true, waterOptions | ambient | labPbr),
        ("hybrid LabPBR two cascades", 3, true, waterOptions | labPbr | lowSun)
    ]
    for variant in translucentVariants {
        let ambientOnly = variant.options & ambient != 0
        let flags: UInt32 = 6 | (ambientOnly ? 0 : thinSss) | variant.options
        let entry = variant.reactive ? "terrain_fragment_translucent_reactive" : "terrain_fragment_translucent_dual"
        let descriptor = MTLRenderPipelineDescriptor()
        descriptor.label = variant.label
        descriptor.vertexFunction = try sodiumVertex(flags, 2)
        descriptor.fragmentFunction = try function(entry, flags, 2, variant.mode)
        descriptor.vertexDescriptor = vertexDescriptor()
        descriptor.colorAttachments[0].pixelFormat = .rgba16Float
        if variant.reactive {
            descriptor.colorAttachments[1].pixelFormat = .r8Unorm
        } else {
            let target = descriptor.colorAttachments[0]!
            target.isBlendingEnabled = true
            target.sourceRGBBlendFactor = .one
            target.destinationRGBBlendFactor = .source1Color
            target.sourceAlphaBlendFactor = .one
            target.destinationAlphaBlendFactor = .oneMinusSourceAlpha
        }
        descriptor.depthAttachmentPixelFormat = .depth32Float
        let (_, reflection) = try device.makeRenderPipelineState(descriptor: descriptor, options: reflectionOptions)
        let bindings = reflection?.fragmentBindings ?? []
        let textures = Set(bindings.filter { $0.type == .texture }.map(\.index))
        let samplers = Set(bindings.filter { $0.type == .sampler }.map(\.index))
        let hasStars = !ambientOnly && flags & waterStars != 0
        var expected: Set<Int> = [1, 6, 7]
        if flags & (labPbr | thinSss) != 0 { expected.insert(4) }
        if flags & labPbr != 0 { expected.insert(3) }
        if variant.mode == 3 && flags & waterOnly == 0 { expected.insert(25) }
        if !ambientOnly {
            expected.formUnion([23, 26])
            if variant.mode == 3 { expected.formUnion([9, 11]) }
            if flags & zeroSky == 0 {
                expected.formUnion([12, 13, 14])
                if flags & lowSun == 0 { expected.insert(15) }
            }
        }
        if hasStars { expected.insert(8) }
        guard textures == expected, samplers.contains(8) == hasStars,
              samplers.contains(6), samplers.contains(7) else {
            throw Failure(description: "Unexpected bindings for \(variant.label): "
                    + "textures \(textures.sorted()), samplers \(samplers.sorted())")
        }
    }

    let hiZ = MTLRenderPipelineDescriptor()
    hiZ.label = "terrain water Hi-Z receivers"
    hiZ.vertexFunction = try sodiumVertex(0, 2)
    hiZ.fragmentFunction = try function("terrain_fragment_hiz_water", 0, 2, 3)
    hiZ.vertexDescriptor = vertexDescriptor()
    hiZ.colorAttachments[0].pixelFormat = .rgba32Float
    hiZ.depthAttachmentPixelFormat = .depth32Float
    let (_, hiZReflection) = try device.makeRenderPipelineState(descriptor: hiZ, options: reflectionOptions)
    let hiZTextures = Set(hiZReflection?.fragmentBindings.filter { $0.type == .texture }.map(\.index) ?? [])
    guard hiZTextures == [1] else {
        throw Failure(description: "Unexpected fragment texture bindings for water Hi-Z: \(hiZTextures.sorted())")
    }
    print("Terrain raster pipeline validation passed (\(variants.count) opaque, 5 shadow, \(translucentVariants.count) translucent and Hi-Z receiver)")
}

// Keep the production derivative and texture gather in a fragment shader.
private func validateHybridWaterGather(device: MTLDevice, header: URL) throws {
    let text = try String(contentsOf: header, encoding: .utf8)
    guard let start = text.range(of: "inline float3 unpackTerrainWaterReceiver("),
          let end = text.range(of: "inline float terrainWaterSquareCelestial("),
          start.lowerBound < end.lowerBound else {
        throw Failure(description: "Could not locate the hybrid surface resolver")
    }
    let source = """
    #include <metal_stdlib>
    using namespace metal;
    \(text[start.lowerBound..<end.lowerBound])
    struct WaterProbeVertex { float4 position [[position]]; };
    vertex WaterProbeVertex water_probe_vertex(uint id [[vertex_id]]) {
        return {float4(id == 1u ? 3.0f : -1.0f, id == 2u ? 3.0f : -1.0f, 0.0f, 1.0f)};
    }
    fragment float4 water_probe(float4 pos [[position]], constant uint2 &scene [[buffer(0)]],
                                texture2d<float> receivers [[texture(0)]], texture2d<float> hits [[texture(1)]]) {
        if (scene.x == 0u) {
            if (pos.x >= 1.0f) {
                const uint4 clouds(3u, 0u, 0u, 8u);
                return float4(terrainWaterSky(1.0f, 0.0f, 0.0f, clouds) == TerrainWaterSky::Covered ? 1.0f : 0.0f,
                              terrainWaterSky(0.999999f, 1.0f, 0.60f, clouds) == TerrainWaterSky::Horizon ? 1.0f : 0.0f,
                              terrainWaterSky(0.25f, 1.0f, 0.59f, clouds) == TerrainWaterSky::Analytic ? 1.0f : 0.0f,
                              terrainWaterSky(0.0f, 1.0f, 1.0f, uint4(0u)) == TerrainWaterSky::Analytic ? 1.0f : 0.0f);
            }
            return float4(terrainWaterHorizonWeight(0.0f, 1.0f, 0.0f),
                          terrainWaterHorizonWeight(0.0f, 0.0f, 0.0f),
                          terrainWaterHorizonWeight(0.25f, 1.0f, 0.0f),
                          terrainWaterHorizonWeight(1.0f, 1.0f, 0.7f));
        }
        const float2 extent(receivers.get_width(), receivers.get_height());
        const float2 q = pos.xy * extent / float2(scene) - 0.5f;
        // Linear inverse depth exercises dfdx/dfdy in quads with divergent coverage.
        const float depth = 2048.0f / (128.0f + q.x + q.y);
        const float3 normal(0.0f, 0.0f, 1.0f);
        return resolveTerrainHybridSurface(pos.xy, depth, normal, normal, scene, receivers, hits);
    }
    """
    let library = try device.makeLibrary(source: source, options: nil)
    let pipeline = MTLRenderPipelineDescriptor()
    pipeline.vertexFunction = library.makeFunction(name: "water_probe_vertex")
    pipeline.fragmentFunction = library.makeFunction(name: "water_probe")
    pipeline.colorAttachments[0].pixelFormat = .rgba32Float
    let state = try device.makeRenderPipelineState(descriptor: pipeline)
    guard let queue = device.makeCommandQueue() else { throw Failure(description: "No water probe queue") }
    func texture(_ format: MTLPixelFormat, _ w: Int, _ h: Int, _ usage: MTLTextureUsage) throws -> MTLTexture {
        let d = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: format, width: w, height: h, mipmapped: false)
        d.storageMode = .shared
        d.usage = usage
        guard let t = device.makeTexture(descriptor: d) else { throw Failure(description: "No water probe texture") }
        return t
    }
    func upload<T>(_ t: MTLTexture, _ data: [T]) {
        data.withUnsafeBytes {
            t.replace(region: MTLRegionMake2D(0, 0, t.width, t.height), mipmapLevel: 0,
                      withBytes: $0.baseAddress!, bytesPerRow: t.width * MemoryLayout<T>.stride)
        }
    }

    // One 2x2 block per base-seven number. The first 98x98 grid contains all
    // 7^4 combinations of occlusion, miss, smallest normal half and visible hits.
    let alpha: [Float16] = [1, -2, -1, 0, 0x1p-14, 0x1p-13, 0x1p-9]
    let factors = [1, 7, 49, 343]
    let grids = [(196, 196, 98, 98), (98, 98, 98, 98), (99, 101, 99, 101),
                 (195, 201, 98, 101), (129, 131, 98, 99)]
    var compared = 0
    for (w, h, rw, rh) in grids {
        let receivers = try texture(.rgba32Float, rw, rh, .shaderRead)
        let hits = try texture(.rgba16Float, rw, rh, .shaderRead)
        // The additional column bypasses the gather without changing any
        // clamped read. This selects the four-tap path from 0cba0199.
        let padded = try texture(.rgba16Float, rw + 1, rh, .shaderRead)
        let output = try texture(.rgba32Float, w, h, .renderTarget)
        var planes = [SIMD4<Float>]()
        var values = [SIMD4<Float16>]()
        var control = [SIMD4<Float16>]()
        for y in 0..<rh {
            for x in 0..<rw {
                planes.append(SIMD4(0, 0, 2048 / Float(128 + x + y), 32))
                let block = (y / 2) * 49 + x / 2
                let tap = (y % 2) * 2 + x % 2
                let a = alpha[(block / factors[tap]) % alpha.count]
                let hit = SIMD4<Float16>(0, Float16(x % 2) * 2, Float16(y % 2) * 4, a)
                values.append(hit)
                control.append(hit)
            }
            control.append(SIMD4<Float16>(repeating: -2))
        }
        upload(receivers, planes)
        upload(hits, values)
        upload(padded, control)

        func render(_ input: MTLTexture, horizon: Bool = false) throws -> [SIMD4<Float>] {
            let pass = MTLRenderPassDescriptor()
            pass.colorAttachments[0].texture = output
            pass.colorAttachments[0].loadAction = .clear
            pass.colorAttachments[0].clearColor = MTLClearColorMake(-1, -1, -1, -1)
            pass.colorAttachments[0].storeAction = .store
            guard let cmd = queue.makeCommandBuffer(),
                  let encoder = cmd.makeRenderCommandEncoder(descriptor: pass) else {
                throw Failure(description: "No water probe encoder")
            }
            var scene = SIMD2(horizon ? 0 : UInt32(w), UInt32(h))
            encoder.setRenderPipelineState(state)
            encoder.setFragmentBytes(&scene, length: MemoryLayout<SIMD2<UInt32>>.stride, index: 0)
            encoder.setFragmentTexture(receivers, index: 0)
            encoder.setFragmentTexture(input, index: 1)
            encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
            encoder.endEncoding()
            cmd.commit()
            cmd.waitUntilCompleted()
            guard cmd.status == .completed else {
                throw Failure(description: "Water probe failed: \(String(describing: cmd.error))")
            }
            var pixels = [SIMD4<Float>](repeating: .zero, count: w * h)
            pixels.withUnsafeMutableBytes {
                output.getBytes($0.baseAddress!, bytesPerRow: w * MemoryLayout<SIMD4<Float>>.stride,
                                from: MTLRegionMake2D(0, 0, w, h), mipmapLevel: 0)
            }
            return pixels
        }
        if compared == 0 {
            let sky = try render(hits, horizon: true)
            guard sky[1] == SIMD4<Float>(repeating: 1) else {
                throw Failure(description: "Covered, partial or uncaptured water sky selection failed")
            }
            let horizon = sky[0]
            guard horizon.x == 0, horizon.y == 0, abs(horizon.z - 0.25) < 0.001, horizon.w == 0 else {
                throw Failure(description: "Invalid water horizon visibility at night, dusk or zenith")
            }
        }
        let reference = try render(padded)
        let actual = try render(hits)
        for i in actual.indices {
            for c in 0..<4 where !actual[i][c].isFinite || actual[i][c] < 0
                    || actual[i][c].bitPattern != reference[i][c].bitPattern {
                throw Failure(description: "Water gather \(w)x\(h) at (\(i % w),\(i / w)) "
                              + "expected=\(reference[i]) actual=\(actual[i])")
            }
        }
        if w == 2 * rw && h == 2 * rh {
            // The second pixel in each 4x4 tile has phase (0.25, 0.25).
            // Verify the original coverage rule independently of both draws.
            let weights: [Float] = [9.0 / 16, 3.0 / 16, 3.0 / 16, 1.0 / 16]
            for block in 0..<2401 {
                var sum: Float = 0, total: Float = 0
                for tap in 0..<4 {
                    let coverage = Float(alpha[(block / factors[tap]) % alpha.count])
                    if coverage < 0 { continue }
                    sum += weights[tap] * coverage
                    total += weights[tap]
                }
                let expected = sum > 0.0001 ? sum / total : 0
                let i = (4 * (block / 49) + 1) * w + 4 * (block % 49) + 1
                guard abs(actual[i].w - expected) < 0.000001 else {
                    throw Failure(description: "Water gather pattern \(block) alpha \(actual[i].w) vs \(expected)")
                }
            }
        }
        compared += actual.count
    }
    print("Hybrid water gather passed (2401 coverage patterns, \(compared) exact RGBA pixels)")
}

private func validateFlameRadiance(device: MTLDevice, sourcePath: String) throws {
    let source = try String(contentsOfFile: sourcePath, encoding: .utf8) + """

    using namespace metal;
    using namespace metallum_terrain;
    kernel void flame_values(device float4* out [[buffer(0)]]) {
        const float3 hot(1.0f, 0.94f, 0.6f);
        out[0] = float4(terrainFlameRadiance(hot, false, 4.0f, 1.0f), 1);
        out[1] = float4(terrainFlameRadiance(hot, true, 4.0f, 1.0f), 1);
        out[2] = float4(terrainFlameRadiance(float3(0.6f, 0.06f, 0.0f), false, 4.0f, 1.0f), 1);
        out[3] = float4(terrainFlameRadiance(float3(0.1f, 0.9f, 1.0f), true, 4.0f, 1.0f), 1);
        out[4] = float4(terrainFlameRadiance(hot, false, 112.0f, 1.0f), 1);
        out[5] = float4(terrainFlameRadiance(hot, false, 4.0f, 0.5f), 1);
        out[6] = float4(terrainMaskRadiance(float3(8, 4, 2), 13, 1.0f), 1);
        out[7] = float4(terrainMaskRadiance(float3(6, 1, 0), 2, 1.0f), 1);
        out[8] = float4(terrainMaskRadiance(hot, 13, 1.0f), 1);
        out[9] = float4(terrainFlameRadiance(hot, false, 4.0f, 0.0f), 1);
        out[10] = float4(terrainFlameRadiance(hot, true, 112.0f, 0.0f), 1);
    }
    """
    let shader = try device.makeLibrary(source: source, options: nil)
    guard let kernel = shader.makeFunction(name: "flame_values"),
          let buffer = device.makeBuffer(length: 11 * MemoryLayout<SIMD4<Float>>.stride, options: .storageModeShared),
          let queue = device.makeCommandQueue(),
          let command = queue.makeCommandBuffer(),
          let encoder = command.makeComputeCommandEncoder() else {
        throw Failure(description: "Unable to create the flame radiance fixture")
    }
    encoder.setComputePipelineState(try device.makeComputePipelineState(function: kernel))
    encoder.setBuffer(buffer, offset: 0, index: 0)
    let one = MTLSize(width: 1, height: 1, depth: 1)
    encoder.dispatchThreads(one, threadsPerThreadgroup: one)
    encoder.endEncoding()
    command.commit()
    command.waitUntilCompleted()
    let p = buffer.contents().assumingMemoryBound(to: SIMD4<Float>.self)
    guard command.status == .completed, p[0].x > 3, p[0].x <= 4,
          p[1].x > 1, p[1].x < p[0].x, p[2].x < 1, p[2].x > 0.5, p[2].z == 0,
          p[3].z > 1, p[3].z > p[3].y, p[3].x < 0.3,
          p[6].x > 3.4, p[6].x < p[0].x, abs(p[6].x - 2 * p[6].y) < 0.001,
          p[7].x > 1, p[7].x < 1.55, p[8].x == 1,
          p[9] == SIMD4<Float>(1, 0.94, 0.6, 1), p[10] == p[9],
          abs(p[4].x - 1) < 0.001, abs(p[5].x * 2 - p[0].x) < 0.001 else {
        throw Failure(description: "Invalid flame HDR range, tint, extinction or style response")
    }
    print("Flame HDR validation passed: hot=\(p[0].x) soul=\(p[1].x) edge=\(p[2].x) distant=\(p[4].x)")
}

// Use the native pass and the shipped resolve shader. The L6 diagnostic color
// is a deterministic red contribution of 0.5 with an empty light list.
private func validateTileLighting(_ device: MTLDevice, library: UnsafeMutableRawPointer) throws {
    guard device.supportsFamily(.apple7) else { return }
    typealias Handle = UnsafeMutableRawPointer
    typealias Prepare = @convention(c) (Handle?) -> Handle?
    typealias Targets = @convention(c) (Handle?, Handle?, Handle?) -> Handle?
    typealias Formats = @convention(c) (Handle?) -> Int32
    typealias Begin = @convention(c) (Handle?, Handle?, Handle?, Handle?, Handle?, Int32,
                                     Float, Float, Float, Float, Int32, Int32, Double, Int32) -> Handle?
    typealias Resolve = @convention(c) (Handle?, Handle?) -> Int32
    typealias Release = @convention(c) (Handle?) -> Void
    func entry(_ name: String) throws -> Handle {
        guard let value = dlsym(library, name) else { throw Failure(description: "Missing \(name)") }
        return value
    }
    func handle(_ object: AnyObject) -> Handle { Unmanaged.passUnretained(object).toOpaque() }
    let prepare = unsafeBitCast(try entry("metallum_sparse_solid_tile_pipelines"), to: Prepare.self)
    let targets = unsafeBitCast(try entry("metallum_sparse_solid_tile_targets"), to: Targets.self)
    let formats = unsafeBitCast(try entry("metallum_sparse_solid_tile_formats"), to: Formats.self)
    let begin = unsafeBitCast(try entry("metallum_sparse_solid_tile_begin"), to: Begin.self)
    let resolve = unsafeBitCast(try entry("metallum_sparse_solid_tile_resolve"), to: Resolve.self)
    let release = unsafeBitCast(try entry("metallum_release_object"), to: Release.self)
    func texture(_ format: MTLPixelFormat, _ width: Int = 8, _ height: Int = 2) throws -> MTLTexture {
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: format, width: width, height: height, mipmapped: false)
        descriptor.usage = .renderTarget
        descriptor.storageMode = .private
        guard let t = device.makeTexture(descriptor: descriptor) else { throw Failure(description: "Tile test texture") }
        return t
    }
    let color = try texture(.rgba16Float)
    let depth = try texture(.depth32Float)
    let mask = try texture(.r8Unorm)
    guard let programs = prepare(handle(device)), let queue = device.makeCommandQueue(),
          let buffers = device.makeBuffer(length: 65536, options: .storageModeShared),
          let output = device.makeBuffer(length: 1536, options: .storageModeShared)
    else { throw Failure(description: "Tile lighting setup") }
    defer { release(programs) }
    guard targets(handle(color), handle(color), handle(depth)) == nil,
          targets(programs, handle(mask), handle(depth)) == nil,
          let state = targets(programs, handle(color), handle(depth)) else {
        throw Failure(description: "Tile lighting target validation")
    }
    defer { release(state) }
    let displayMask = try texture(.r8Unorm, 20, 5)
    guard let probe = queue.makeCommandBuffer() else { throw Failure(description: "Tile validation command") }
    for invalid in try [texture(.r8Unorm, 7, 5), texture(.r8Unorm, 20, 1), texture(.rgba8Unorm)] {
        guard begin(state, handle(probe), handle(color), handle(invalid), handle(depth),
                    1, 0, 0, 1, 1, 1, 1, 0.25, -1) == nil else {
            throw Failure(description: "Tile lighting accepted an incompatible reactive mask")
        }
    }
    let wideColor = try texture(.rgba16Float, 20, 5)
    let wideDepth = try texture(.depth32Float, 20, 5)
    guard begin(state, handle(probe), handle(wideColor), nil, handle(depth),
                1, 0, 0, 1, 1, 1, 1, 0.25, -1) == nil,
          begin(state, handle(probe), handle(color), nil, handle(wideDepth),
                1, 0, 0, 1, 1, 1, 1, 0.25, -1) == nil else {
        throw Failure(description: "Tile lighting accepted a mismatched scene or depth")
    }
    memset(buffers.contents(), 0, buffers.length)
    // MetallumLightingParamsV1 at 0, TerrainLocalShadow at 256.
    let u = buffers.contents().assumingMemoryBound(to: UInt32.self)
    u[(128 + 8) / 4] = 6
    u[(192 + 12) / 4] = 64
    u[(208 + 12) / 4] = 1
    u[(256 + 240 + 12) / 4] = 1
    let shader = try device.makeLibrary(source: """
    #include <metal_stdlib>
    using namespace metal;
    vertex float4 triangle(uint id [[vertex_id]]) {
        return float4(id == 1u ? 3.0 : -1.0, id == 2u ? 3.0 : -1.0, 0.5, 1);
    }
    constant bool withMask [[function_constant(0)]];
    struct Pixel {
        float4 color [[color(0)]];
        float reactive [[color(1), function_constant(withMask)]];
        float4 receiver [[color(2)]];
        float4 normal [[color(3)]];
        float4 albedo [[color(4)]];
        float depth [[depth(any)]];
    };
    fragment Pixel surface(float4 p [[position]], constant uint& layer [[buffer(0)]]) {
        uint x = uint(p.x);
        if (x >= 3u || (layer == 1u && x == 0u)) discard_fragment();
        Pixel out{};
        out.color = float4(0.125, layer == 1u ? 0.75 : 0.25, 0, 0.5);
        if (withMask) out.reactive = layer == 0u ? 0.2f : 0.8f;
        // The last layer is behind all previous fragments, including the
        // surface visible through the hole in the second layer.
        out.depth = layer == 0u ? 0.5f : (layer == 1u ? 0.75f : 0.125f);
        out.normal.z = 1;
        out.receiver.w = layer == 0u ? 1.0f : (x == 1u ? -0.5f : 0.0f);
        return out;
    }
    """, options: nil)
    let depthDescriptor = MTLDepthStencilDescriptor()
    depthDescriptor.isDepthWriteEnabled = true
    depthDescriptor.depthCompareFunction = .greater
    guard let depthState = device.makeDepthStencilState(descriptor: depthDescriptor) else {
        throw Failure(description: "Tile lighting depth state")
    }
    // No Temporal, fixed Temporal and dynamic Temporal at 40% resolution.
    for attachment in [nil, mask, displayMask] {
        let reactive = attachment != nil
        let d = MTLRenderPipelineDescriptor()
        let constants = MTLFunctionConstantValues()
        var withMask = reactive
        constants.setConstantValue(&withMask, type: .bool, index: 0)
        d.vertexFunction = shader.makeFunction(name: "triangle")
        d.fragmentFunction = try shader.makeFunction(name: "surface", constantValues: constants)
        d.colorAttachments[0].pixelFormat = .rgba16Float
        if reactive {
            d.colorAttachments[1].pixelFormat = .r8Unorm
        }
        d.depthAttachmentPixelFormat = .depth32Float
        guard formats(handle(d)) == 1, d.colorAttachments[5].pixelFormat == .invalid,
              let command = queue.makeCommandBuffer(),
              let raw = begin(state, handle(command), handle(color), attachment.map { handle($0) },
                              handle(depth), 1, 0, 0, 1, 1, 1, 1, 0.25, -1),
              let encoder = Unmanaged<AnyObject>.fromOpaque(raw).takeRetainedValue() as? MTLRenderCommandEncoder
        else { throw Failure(description: "Tile encoder creation") }
        encoder.setRenderPipelineState(try device.makeRenderPipelineState(descriptor: d))
        encoder.setDepthStencilState(depthState)
        for var layer in UInt32(0)...2 {
            encoder.setFragmentBytes(&layer, length: 4, index: 0)
            encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
        }
        for slot in [7, 13, 14, 15, 16, 26, 27, 28, 29, 30] {
            encoder.setFragmentBuffer(buffers, offset: slot == 16 ? 256 : 0, index: slot)
        }
        encoder.setScissorRect(MTLScissorRect(x: 3, y: 0, width: 1, height: 1))
        guard resolve(programs, raw) < 0, resolve(state, raw) == 1, resolve(state, raw) < 0 else {
            throw Failure(description: "Tile resolve accepted an unrelated or already resolved encoder")
        }
        encoder.endEncoding()
        guard let blit = command.makeBlitCommandEncoder() else { throw Failure(description: "Tile readback") }
        for (index, t) in [color, depth, attachment ?? mask].enumerated() where reactive || index < 2 {
            blit.copy(from: t, sourceSlice: 0, sourceLevel: 0, sourceOrigin: MTLOrigin(x: 0, y: 0, z: 0),
                      sourceSize: MTLSize(width: 8, height: 2, depth: 1), to: output, destinationOffset: index * 512,
                      destinationBytesPerRow: 256, destinationBytesPerImage: 512)
        }
        blit.endEncoding()
        command.commit()
        command.waitUntilCompleted()
        guard command.status == .completed else { throw Failure(description: "Tile GPU command failed") }
        for y in 0..<2 {
            let bytes = output.contents().advanced(by: y * 256)
            let pixel = bytes.assumingMemoryBound(to: SIMD4<Float16>.self)
            let z = bytes.advanced(by: 512).assumingMemoryBound(to: Float.self)
            let r = bytes.advanced(by: 1024).assumingMemoryBound(to: UInt8.self)
            let expected: [SIMD4<Float16>] = [
                SIMD4(0.625, 0.25, 0, 0.5), SIMD4(0.375, 0.75, 0, 0.5),
                SIMD4(0.125, 0.75, 0, 0.5), SIMD4(0, 0, 1, 1)
            ]
            for x in 0..<8 {
                let expectedDepth: Float = x == 0 ? 0.5 : (x < 3 ? 0.75 : 0.25)
                let expectedMask: UInt8 = x == 0 ? 51 : (x < 3 ? 204 : 0)
                guard pixel[x] == expected[min(x, 3)], z[x] == expectedDepth, !reactive || r[x] == expectedMask else {
                    throw Failure(description: "Tile lighting mismatch at \(x), \(y): \(pixel[x]) z=\(z[x])")
                }
            }
        }
    }
    print("Terrain tile lighting passed (discard, replacement, fog, empty pixel, depth, alpha, fixed and dynamic masks)")
}

@main
private enum TerrainVertexValidation {
    static func main() {
        do {
            guard CommandLine.arguments.count == 3 else {
                throw Failure(description: "Usage: TerrainVertexValidation <libmetallum.dylib> <emission header>")
            }
            guard let library = dlopen(CommandLine.arguments[1], RTLD_NOW | RTLD_LOCAL) else {
                throw Failure(description: dlerror().map { String(cString: $0) } ?? "Could not load native library")
            }
            defer { dlclose(library) }
            guard let device = MTLCreateSystemDefaultDevice(),
                  let symbol = dlsym(library, "metallum_create_terrain_shader_function_v1") else {
                throw Failure(description: "Metal device or terrain specialization symbol unavailable")
            }
            let create = unsafeBitCast(symbol, to: CreateFunction.self)
            try validateFlameRadiance(device: device, sourcePath: CommandLine.arguments[2])
            let translucent = URL(fileURLWithPath: CommandLine.arguments[2]).deletingLastPathComponent()
                .appendingPathComponent("MetallumTerrainTranslucent.h")
            try validateHybridWaterGather(device: device, header: translucent)
            try validateVertex(device: device, create: create)
            print("Terrain vertex validation passed (Sodium ABI, three vanilla layout variants, raster varyings, and specialized light sidecar and G6)")
            try validateRasterPipelines(device: device, create: create)
            try validateTileLighting(device, library: library)
            let directory = URL(fileURLWithPath: CommandLine.arguments[2]).deletingLastPathComponent()
            try validateLocalHighlights(device: device, directory: directory)
            try validateOpaqueMetalOptics(device: device, directory: directory)
            try validateFoliageAndWaterInputs(device: device, directory: directory)
            try validatePlantWind(device: device, directory: directory)
            try validateInteriorShadowFilter(device: device, directory: directory)
            try validatePartialLocalShadowReceivers(device: device, directory: directory)
            try validateSeabedShadows(device: device, directory: directory)
            try validateSolidEnclosureSky(device: device, directory: directory)
        } catch {
            fputs("Terrain vertex validation FAILED: \(error)\n", stderr)
            exit(EXIT_FAILURE)
        }
    }
}
