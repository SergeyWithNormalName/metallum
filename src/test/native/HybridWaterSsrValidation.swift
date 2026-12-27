import Foundation
import Metal
import simd

enum ValidationFailure: Error {
    case message(String)
}

func require(_ condition: @autoclosure () -> Bool, _ message: String) throws {
    if !condition() { throw ValidationFailure.message(message) }
}

try require(CommandLine.arguments.count == 2, "Expected the production Metal shader path")
let shaderPath = URL(fileURLWithPath: CommandLine.arguments[1])
let glossyTracePath = shaderPath.deletingLastPathComponent().appendingPathComponent("MetallumGlossySceneTrace.h")
let glossyTrace = try String(contentsOf: glossyTracePath, encoding: .utf8)
let shader = try String(contentsOf: shaderPath, encoding: .utf8)
    .replacingOccurrences(of: "#include \"MetallumGlossySceneTrace.h\"", with: glossyTrace)
let testKernel = """
kernel void test_extra_reflection_fog(constant ReflectionView &view [[buffer(0)]],
        device float4 &result [[buffer(1)]]) {
    float3 origin(0.0f, 0.0f, -20.0f);
    result = float4(extraReflectionFog(view, origin, float3(0.0f, 0.0f, -21.0f)),
                    extraReflectionFog(view, origin, float3(0.0f, 0.0f, -160.0f)),
                    extraReflectionFog(view, origin, float3(0.0f, 0.0f, -240.0f)),
                    extraReflectionFog(view, origin, origin));
}

kernel void test_screen_ray(depth2d<float, access::read> depth [[texture(0)]],
        texture2d<float, access::read> pyramid [[texture(1)]],
        texture2d<half, access::read> scene [[texture(2)]],
        depth2d<float, access::read> lodDepth [[texture(3)]],
        texture2d<float> lodFog [[texture(4)]],
        constant ReflectionView &view [[buffer(0)]], device float4 *result [[buffer(1)]],
        constant float4 &source [[buffer(2)]], constant ReflectionLodProjection &lod [[buffer(3)]],
        constant uint &hasLod [[buffer(4)]]) {
    float distance;
    float2 normal = source.z == 1.0f ? float2(0, 1) : float2(512, 1023);
    result[0] = traceReflection(depth, pyramid, scene, view, float2(source.x, 0.450f),
        float4(normal, source.y, source.z * 32.0f), distance, lodDepth, lod, hasLod != 0u, lodFog);
    // Same wave slope at grazing incidence, close to the viewer and far away.
    float4 wave(0.05f, 0.95f, 2.0f, 32.0f);
    float grazing = makeRay(view, float2(0.5f, 0.45f), wave).direction.x;
    float nearby = makeRay(view, float2(0.5f, 0.1f), wave).direction.x;
    wave.z = 96.0f;
    float distant = makeRay(view, float2(0.5f, 0.1f), wave).direction.x;
    result[1] = float4(distance, grazing, nearby, distant);
}

kernel void test_ice_screen_rows(depth2d<float, access::read> depth [[texture(0)]],
        texture2d<float, access::read> pyramid [[texture(1)]],
        texture2d<half, access::read> scene [[texture(2)]],
        constant ReflectionView &view [[buffer(0)]], device float4 *result [[buffer(1)]],
        texture2d<float> noFog [[texture(3)]],
        constant ReflectionLodProjection &lod [[buffer(2)]]) {
    // Opaque ice receiver (kind=5 -> 160, normal=(0,1,0) -> oct=(512, 1023))
    float4 iceQuery(512.0f, 1023.0f, 20.0f, 160.0f);
    for (uint i = 0u; i < 6u; ++i) {
        float distance;
        float y = 0.42f + float(i) * 0.01f;
        result[i] = traceReflection(depth, pyramid, scene, view, float2(0.5f, y), iceQuery, distance,
                                    depth, lod, false, noFog);
    }
}

kernel void test_projected_world_hit(depth2d<float, access::read> depth [[texture(0)]],
        texture2d<half, access::read> scene [[texture(1)]],
        constant ReflectionView &view [[buffer(0)]], device float4 *result [[buffer(1)]]) {
    ReflectionRay ray = {float3(0.0f), float3(0.0f, 0.0f, -1.0f)};
    ray.origin.y = view.cameraInField.y;
    float confidence = 0.0f;
    result[0] = projectedWorldHit(view, ray, 40.0f, depth, scene, confidence);
    float occludedConfidence = 1.0f;
    float occluded = projectedWorldHit(view, ray, 41.0f, depth, scene, occludedConfidence).a;
    ray.origin.x = 50.0f;
    float offscreenConfidence = 1.0f;
    float offscreen = projectedWorldHit(view, ray, 40.0f, depth, scene, offscreenConfidence).a;
    result[1] = float4(occluded, offscreen, confidence, offscreenConfidence);
}

kernel void test_reflection_depth(depth2d<float, access::read> depth [[texture(0)]],
        depth2d<float, access::read> lodDepth [[texture(1)]], constant ReflectionView &view [[buffer(0)]],
        constant ReflectionLodProjection &lod [[buffer(1)]], constant uint &hasLod [[buffer(2)]],
        device float4 &result [[buffer(3)]]) {
    result = float4(reflectionDepth(depth, lodDepth, view, lod, hasLod != 0u, uint2(0u, 0u)),
                    reflectionDepth(depth, lodDepth, view, lod, hasLod != 0u, uint2(1u, 0u)),
                    reflectionDepth(depth, lodDepth, view, lod, hasLod != 0u, uint2(2u, 0u)),
                    reflectionDepth(depth, lodDepth, view, lod, false, uint2(0u, 0u)));
}

kernel void test_bank_footprint(constant ReflectionView &view [[buffer(0)]], device float4 *weights [[buffer(1)]]) {
    ReflectionRay ray = {float3(0.0f, 0.0f, -20.0f), float3(0.0f, 0.03f, -1.0f)};
    weights[0] = float4(bankRasterWeight(view, ray, 20.0f, uint2(100, 50)),
                     bankRasterWeight(view, ray, 20.0f, uint2(100, 200)),
                     bankRasterWeight(view, ray, 20.0f, uint2(100, 400)),
                     bankRasterWeight(view, ray, 20.0f, uint2(400, 200)));
    // Looking straight along an already fogged path must preserve even
    // the darkest raster values. Compare axial and diagonal handoffs.
    float3 source(0.04f, 0.08f, 0.12f);
    float3 color = waterRasterColor(view, source, ray.origin, float3(0, 0, -140));
    weights[1] = float4(color - source, waterScreenHandoff(float2(56, 0), 64)
                         - waterScreenHandoff(float2(0.6f, 0.8f) * 56.0f, 64));
}

kernel void test_water_handoff(device float4 *weights [[buffer(0)]], uint i [[thread_position_in_grid]]) {
    float distance = float(i) * 0.125f;
    weights[i] = float4(waterScreenHandoff(float2(distance, 0), 64.0f),
                        waterScreenHandoff(float2(-distance, 0), 64.0f),
                        waterScreenHandoff(float2(0, distance), 64.0f),
                        waterScreenHandoff(float2(0, -distance), 64.0f));
}

kernel void test_water_reconstruction(texture2d<float, access::read> receivers [[texture(0)]],
        texture2d<half, access::read> distances [[texture(1)]],
        texture2d<half, access::read> radiance [[texture(2)]],
        device float4 &result [[buffer(0)]]) {
    uint2 center(2u, 2u);
    float distance;
    result = filterWaterScreen(receivers, distances, radiance, center, receivers.read(center), distance);
}

kernel void test_page_cutout(texture2d<half> atlas [[texture(0)]],
        device const float4 *arena [[buffer(0)]], device float4 &result [[buffer(1)]],
        constant int2 &pageInfo [[buffer(2)]]) {
    WorldHit hit = {96.0f, float2(0.0f), float3(0.0f), nullptr, false, nullptr};
    queryPage(arena + pageInfo.x, float3(0.0f), float3(0.0f, 0.0f, 1.0f),
              inverseRayDirection(float3(0.0f, 0.0f, 1.0f)), pageInfo.y, false,
              atlas, atlas, false, false, terrainReflectionMinDistance, hit);
    float3 emission = reflectionOverlayEmission(hit, barycentricWeights(hit.bary), atlas);
    result = float4(hit.distance, hit.material != nullptr ? 1.0f : 0.0f, emission.g, 0.0f);
}

kernel void test_model_occlusion(texture2d<half> atlas [[texture(0)]],
        texture2d_array<half> skins [[texture(1)]],
        depth2d<float> shadow [[texture(2)]],
        constant ReflectionView &view [[buffer(0)]], device float4 *result [[buffer(1)]],
        device const float4 *directory [[buffer(2)]], device const float4 *models [[buffer(3)]],
        constant ReflectionEnvironment &environment [[buffer(4)]]) {
    constexpr sampler skinSampler(coord::normalized, address::repeat, filter::nearest);
    constexpr sampler shadowSampler(coord::normalized, address::clamp_to_edge, filter::linear,
                                    compare_func::greater_equal);
    ReflectionRay ray = {float3(0.0f), float3(0.0f, 0.0f, 1.0f)};
    ReflectionSurface surface = queryWorld(ray, view, directory, directory, atlas, atlas, models, skins, skinSampler,
                                           true, 0.0f, false);
    result[0] = shadeWorldReflection(view, environment, ray, surface, shadow, shadow, shadow, shadowSampler);
    result[1] = float4(surface.distance, float(surface.model), 0.0f, 0.0f);
}
"""
guard let device = MTLCreateSystemDefaultDevice(), let queue = device.makeCommandQueue() else {
    throw ValidationFailure.message("Metal device or command queue unavailable")
}
let library = try device.makeLibrary(source: shader + "\n" + testKernel, options: nil)
func pipeline(_ name: String) throws -> MTLComputePipelineState {
    guard let function = library.makeFunction(name: name) else {
        throw ValidationFailure.message("Missing Metal function: " + name)
    }
    return try device.makeComputePipelineState(function: function)
}
func texture(_ format: MTLPixelFormat, _ w: Int, _ h: Int, _ levels: Int = 1) -> MTLTexture {
    let descriptor = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: format, width: w, height: h, mipmapped: levels > 1)
    descriptor.mipmapLevelCount = levels
    descriptor.storageMode = .shared
    descriptor.usage = [.shaderRead, .shaderWrite, .pixelFormatView]
    return device.makeTexture(descriptor: descriptor)!
}
func upload<T>(_ texture: MTLTexture, _ data: [T]) {
    data.withUnsafeBytes {
        texture.replace(region: MTLRegionMake2D(0, 0, texture.width, texture.height),
            mipmapLevel: 0, withBytes: $0.baseAddress!, bytesPerRow: texture.width * MemoryLayout<T>.stride)
    }
}

struct LodFixture {
    let depth: MTLTexture
    let projection: [Float]
}

let inactiveLodProjection = [Float](repeating: 0, count: 22)
func bindLod(_ encoder: MTLComputeCommandEncoder, fixture: LodFixture? = nil,
             fallback: MTLTexture, textureIndex: Int, bufferIndex: Int) {
    encoder.setTexture(fixture?.depth ?? fallback, index: textureIndex)
    let packet = fixture?.projection ?? inactiveLodProjection
    packet.withUnsafeBytes { encoder.setBytes($0.baseAddress!, length: $0.count, index: bufferIndex) }
    var hasLod: UInt32 = fixture == nil ? 0 : 1
    encoder.setBytes(&hasLod, length: MemoryLayout<UInt32>.stride, index: bufferIndex + 1)
}

// Odd dimensions exercise the same mip overlap and receiver rounding as DRS.
let width = 257
let height = 145
let levels = 6
let scene = texture(.rgba16Float, width, height)
let depth = texture(.depth32Float, width, height)
let pyramid = texture(.rg32Float, (width + 1) / 2, (height + 1) / 2, levels)
let views = (0..<levels).map {
    pyramid.makeTextureView(pixelFormat: .rg32Float, textureType: .type2D, levels: $0..<($0 + 1), slices: 0..<1)!
}
let base = try pipeline("metallum_reflection_depth_range")
let reduce = try pipeline("metallum_reflection_depth_range_reduce")
let trace = try pipeline("test_screen_ray")
let buffer = device.makeBuffer(length: 32, options: .storageModeShared)!
let rows = (0..<height).flatMap { row in Array(repeating: row, count: width) }
let projection = simd_float4x4(columns: (SIMD4(1, 0, 0, 0), SIMD4(0, 1, 0, 0),
    SIMD4(0, 0, 0, -1), SIMD4(0, 0, 0.05, 0)))
func columns(_ m: simd_float4x4) -> [SIMD4<Float>] { [m[0],m[1],m[2],m[3]] }
// ReflectionView carries the projection and its inverse in the first eight vectors.
var view = columns(projection) + columns(projection.inverse)
view += Array(repeating: SIMD4<Float>.zero, count: 8)
view[8] = SIMD4(0, 1, 0, 0)
view[10] = SIMD4(180, 220, 190, 230)

// The water upsampler excludes occluded taps from its interpolation denominator.
// Admitted taps with no hit still contribute zero coverage and can fade to sky.
let classify = try pipeline("metallum_reflection_classify")
let classificationWidth = 6
let classificationReceivers = texture(.rgba32Float, classificationWidth, 1)
let classificationOutput = texture(.rgba16Float, classificationWidth, 1)
let classificationDistance = texture(.r16Float, classificationWidth, 1)
let classificationTiles = device.makeBuffer(length: MemoryLayout<SIMD2<UInt32>>.stride, options: .storageModeShared)!
let classificationTileCount = device.makeBuffer(length: MemoryLayout<UInt32>.stride, options: .storageModeShared)!
let water = SIMD4<Float>(0, 1, 12, 32)
let opaque = SIMD4<Float>(0, 1, 12, 64)
let roughWater = SIMD4<Float>(0, 1, 12, 63)
upload(classificationReceivers, [water, water, opaque, opaque, .zero, roughWater])
let classificationSamples: [Float] = [0.05 / 2, 0.05 / 30, 0.05 / 2, 0.05 / 12, 0, 0.05 / 2]
for scale in [1, 2] {
    let classificationDepth = texture(.depth32Float, classificationWidth * scale, scale)
    classificationTileCount.contents().storeBytes(of: UInt32(0), as: UInt32.self)
    var samples = classificationSamples.flatMap { Array(repeating: $0, count: scale) }
    if scale == 2 {
        samples += samples
        // The first water receiver and an opaque control both have grass at
        // the center and exactly one uncovered pixel in the 2x2 footprint.
        samples[0] = 0.05 / 30
        samples[4] = 0.05 / 12
    }
    upload(classificationDepth, samples)
    let classificationCommands = queue.makeCommandBuffer()!
    let classificationEncoder = classificationCommands.makeComputeCommandEncoder()!
    classificationEncoder.setComputePipelineState(classify)
    for (index, input) in [classificationReceivers, classificationDepth, classificationOutput, classificationDistance].enumerated() {
        classificationEncoder.setTexture(input, index: index)
    }
    view.withUnsafeBytes { classificationEncoder.setBytes($0.baseAddress!, length: $0.count, index: 0) }
    classificationEncoder.setBuffer(classificationTileCount, offset: 0, index: 1)
    classificationEncoder.setBuffer(classificationTiles, offset: 0, index: 2)
    classificationEncoder.dispatchThreadgroups(.init(width: 1, height: 1, depth: 1),
        threadsPerThreadgroup: .init(width: 8, height: 8, depth: 1))
    classificationEncoder.endEncoding(); classificationCommands.commit(); classificationCommands.waitUntilCompleted()
    try require(classificationCommands.status == .completed, String(describing: classificationCommands.error))
    let classificationRegion = MTLRegionMake2D(0, 0, classificationWidth, 1)
    var classifiedHits = [SIMD4<Float16>](repeating: .zero, count: classificationWidth)
    classifiedHits.withUnsafeMutableBytes {
        classificationOutput.getBytes($0.baseAddress!, bytesPerRow: $0.count, from: classificationRegion, mipmapLevel: 0)
    }
    var classifiedDistances = [Float16](repeating: 0, count: classificationWidth)
    classifiedDistances.withUnsafeMutableBytes {
        classificationDistance.getBytes($0.baseAddress!, bytesPerRow: $0.count, from: classificationRegion, mipmapLevel: 0)
    }
    try require(classifiedHits.map(\.w) == [scale == 2 ? 0 : -2, 0, 0, 0, 0, 0]
        && classifiedDistances == [scale == 2 ? 0 : -1, 0, -1, 0, -1, -1],
        "Unexpected water classification alpha \(classifiedHits.map(\.w)), distance \(classifiedDistances)")
}
print("Occluded water taps are distinct from traced misses; opaque and rough-material rejection is preserved")

// The first segment is fogged by the main water shader. Only the remaining
// reflected segment may be fogged here, and near/zero paths must stay clear.
let fogTest = try pipeline("test_extra_reflection_fog")
var fogView = view
fogView[9] = SIMD4(0.5, 0.6, 0.7, 1)
fogView[10] = SIMD4(80, 200, 80, 200)
let fogCommands = queue.makeCommandBuffer()!
let fogEncoder = fogCommands.makeComputeCommandEncoder()!
fogEncoder.setComputePipelineState(fogTest)
fogView.withUnsafeBytes { fogEncoder.setBytes($0.baseAddress!, length: $0.count, index: 0) }
fogEncoder.setBuffer(buffer, offset: 0, index: 1)
fogEncoder.dispatchThreads(.init(width: 1, height: 1, depth: 1), threadsPerThreadgroup: .init(width: 1, height: 1, depth: 1))
fogEncoder.endEncoding(); fogCommands.commit(); fogCommands.waitUntilCompleted()
try require(fogCommands.status == .completed, String(describing: fogCommands.error))
let fogValues = buffer.contents().load(as: SIMD4<Float>.self)
try require(fogValues.x == 0 && fogValues.w == 0 && fogValues.y > 0 && fogValues.y < fogValues.z && fogValues.z <= 1
    && [fogValues.x, fogValues.y, fogValues.z, fogValues.w].allSatisfy(\.isFinite),
    "Reflected fog near/far/finite contract failed: \(fogValues)")
print("Reflection fog preserves near paths and attenuates the distant reflected segment")

let bankPipeline = try pipeline("test_bank_footprint")
let bankCommands = queue.makeCommandBuffer()!
let bankEncoder = bankCommands.makeComputeCommandEncoder()!
bankEncoder.setComputePipelineState(bankPipeline)
fogView.withUnsafeBytes { bankEncoder.setBytes($0.baseAddress!, length: $0.count, index: 0) }
bankEncoder.setBuffer(buffer, offset: 0, index: 1)
let bankGrid = MTLSize(width: 1, height: 1, depth: 1)
bankEncoder.dispatchThreads(bankGrid, threadsPerThreadgroup: bankGrid)
bankEncoder.endEncoding()
bankCommands.commit()
bankCommands.waitUntilCompleted()
let bankWeights = buffer.contents().load(as: SIMD4<Float>.self)
let pathError = buffer.contents().assumingMemoryBound(to: SIMD4<Float>.self)[1]
try require(simd_length(pathError) < 0.0001, "Water fog or diagonal handoff mismatch: \(pathError)")
try require(bankCommands.status == .completed && bankWeights.x == 0 && abs(bankWeights.y - 0.5) < 0.001
    && bankWeights.z == 1 && bankWeights.w == bankWeights.y, "Waterline footprint: \(bankWeights)")

let projectedTest = try pipeline("test_projected_world_hit")
let projectedColor = SIMD4<Float>(0.125, 0.25, 0.5, 1)
upload(scene, [SIMD4<Float16>](repeating: SIMD4<Float16>(projectedColor), count: width * height))
func projectedWorldTest(depthResidual: Float, occludeRow: Bool = false) throws
    -> (radiance: SIMD4<Float>, status: SIMD4<Float>) {
    // This projection maps view z=-40 to device depth 0.05/40. The test's
    // residual therefore controls the exact frontmost-depth mismatch in view units.
    var depths = [Float](repeating: 0.05 / (40 + depthResidual), count: width * height)
    if occludeRow { depths[(height / 2 + 1) * width + width / 2] = 0.05 / 10 }
    upload(depth, depths)
    let commands = queue.makeCommandBuffer()!
    let encoder = commands.makeComputeCommandEncoder()!
    encoder.setComputePipelineState(projectedTest)
    encoder.setTexture(depth, index: 0)
    encoder.setTexture(scene, index: 1)
    view.withUnsafeBytes { encoder.setBytes($0.baseAddress!, length: $0.count, index: 0) }
    encoder.setBuffer(buffer, offset: 0, index: 1)
    let one = MTLSize(width: 1, height: 1, depth: 1)
    encoder.dispatchThreads(one, threadsPerThreadgroup: one)
    encoder.endEncoding()
    commands.commit()
    commands.waitUntilCompleted()
    try require(commands.status == .completed, String(describing: commands.error))
    let values = buffer.contents().assumingMemoryBound(to: SIMD4<Float>.self)
    return (values[0], values[1])
}

let projectedExact = try projectedWorldTest(depthResidual: 0)
try require(projectedExact.radiance == projectedColor && projectedExact.status.x == 0
    && projectedExact.status.y == 0 && projectedExact.status.z > 0.999
    && projectedExact.status.w == 0,
    "Exact world-hit reprojection lost scene radiance, confidence, or occlusion rejection: \(projectedExact)")
let projectedPartial = try projectedWorldTest(depthResidual: 0.725 * 0.14)
try require(projectedPartial.radiance == projectedColor && abs(projectedPartial.status.z - 0.5) < 0.02,
    "Depth-band reprojection did not produce partial scene confidence: \(projectedPartial)")
let projectedAtTolerance = try projectedWorldTest(depthResidual: 0.999 * 0.14)
try require(projectedAtTolerance.radiance.w > 0 && projectedAtTolerance.status.z >= 0
    && projectedAtTolerance.status.z < 0.001,
    "Depth-band reprojection did not fade confidence to zero at its tolerance edge: \(projectedAtTolerance)")
let projectedOutsideTolerance = try projectedWorldTest(depthResidual: 1.01 * 0.14)
try require(projectedOutsideTolerance.radiance == .zero && projectedOutsideTolerance.status.z == 0,
    "World-hit reprojection accepted a surface outside its depth tolerance: \(projectedOutsideTolerance)")
print("World-hit reprojection confidence passed exact, partial, zero-edge, occluded, and offscreen cases")

// Pan a one-texel bank across a pixel center. Even at the midpoint, the
// irradiance must change continuously and an occluder must not bleed through.
var bankColors = [SIMD4<Float16>](repeating: SIMD4(0, 0, 0, 1), count: width * height)
bankColors[(height / 2 + 1) * width + width / 2] = SIMD4(1, 1, 1, 1)
upload(scene, bankColors)
for i in 0...16 {
    let phase = Float(i) / 16
    view[15].y = phase * 80 / Float(height)
    let bank = try projectedWorldTest(depthResidual: 0)
    try require(abs(bank.radiance.x - phase) < 0.001 && bank.status.z > 0.999,
                "Shoreline radiance jumped at phase \(phase): \(bank)")
    let hidden = try projectedWorldTest(depthResidual: 0, occludeRow: true)
    try require(hidden.radiance.x == 0 && abs(hidden.status.z - (1 - phase)) < 0.001,
                "Foreground color leaked into projected water at phase \(phase): \(hidden)")
}
view[15].y = 0
print("Water reprojection preserves subpixel bank radiance and rejects occluders")

let noFog = texture(.rgba16Float, 1, 1)
func traceScene(_ z: [Float], _ colors: [SIMD4<Float16>], sourceX: Float = 0.5,
                receiverDepth: Float = 56, kind: Float = 1, lod: LodFixture? = nil, fog: MTLTexture? = nil) throws
    -> (radiance: SIMD4<Float>, distance: Float) {
    upload(depth, z)
    upload(scene, colors)
    let commands = queue.makeCommandBuffer()!
    let encoder = commands.makeComputeCommandEncoder()!
    for (index, target) in views.enumerated() {
        encoder.setComputePipelineState(index == 0 ? base : reduce)
        encoder.setTexture(index == 0 ? depth : views[index - 1], index: 0)
        encoder.setTexture(target, index: 1)
        if index == 0 {
            view.withUnsafeBytes { encoder.setBytes($0.baseAddress!, length: $0.count, index: 0) }
            bindLod(encoder, fixture: lod, fallback: depth, textureIndex: 2, bufferIndex: 1)
        }
        encoder.dispatchThreads(.init(width: target.width, height: target.height, depth: 1),
            threadsPerThreadgroup: .init(width: 8, height: 8, depth: 1))
        encoder.memoryBarrier(scope: .textures)
    }
    encoder.setComputePipelineState(trace)
    encoder.setTexture(fog ?? noFog, index: 4)
    encoder.setTexture(depth, index: 0)
    encoder.setTexture(pyramid, index: 1)
    encoder.setTexture(scene, index: 2)
    bindLod(encoder, fixture: lod, fallback: depth, textureIndex: 3, bufferIndex: 3)
    view.withUnsafeBytes { encoder.setBytes($0.baseAddress!, length: $0.count, index: 0) }
    encoder.setBuffer(buffer, offset: 0, index: 1)
    var source = SIMD4(sourceX, receiverDepth, kind, 0)
    encoder.setBytes(&source, length: MemoryLayout<SIMD4<Float>>.stride, index: 2)
    let one = MTLSize(width: 1, height: 1, depth: 1)
    encoder.dispatchThreads(one, threadsPerThreadgroup: one)
    encoder.endEncoding()
    commands.commit()
    commands.waitUntilCompleted()
    try require(commands.status == .completed, String(describing: commands.error))
    let values = buffer.contents().assumingMemoryBound(to: SIMD4<Float>.self)
    return (values[0], values[1].x)
}

let green = SIMD4<Float16>(0.11, 0.61, 0.20, 1)
let red = SIMD4<Float16>(0.88, 0.08, 0.12, 1)
// The receiver is 56 blocks away. An unrelated near depth band covers part
// of the ray's screen projection, with the real reflected surface behind it.
let distantDepth = rows.map { $0 < 71 ? Float(0.05 / 28.0) : Float(0.05 / 176.0) }
let distantColor = rows.map { $0 < 71 ? red : green }
let distant = try traceScene(distantDepth, distantColor)
let waveResponse = buffer.contents().assumingMemoryBound(to: SIMD4<Float>.self)[1]
try require(abs(waveResponse.y) < 0.001 && waveResponse.z > 0.05 && abs(waveResponse.w) < 0.003,
            "Water ray should retain local waves without folding the reflected bank: \(waveResponse)")
try require(distant.distance > 110 && distant.distance < 130 && distant.radiance.y > 0.55
    && distant.radiance.x < 0.14 && distant.radiance.w > 0.7, "Distant SSR: \(distant)")
print("Distant water SSR passed: 56-block receiver, \(distant.distance)-block reflected ray")

// A water ray can hit the bank before leaving its first screen texel.
let bankContact = try traceScene(Array(repeating: 0.05 / 56.20, count: rows.count),
                                 Array(repeating: green, count: rows.count))
try require(bankContact.distance > 0 && bankContact.distance < 0.25 && bankContact.radiance.w > 0.99
    && bankContact.radiance.y > 0.6, "Lost waterline contact: \(bankContact)")

let edgeHits = try [Float(0.03), 0.06, 0.09].map {
    try traceScene(distantDepth, distantColor, sourceX: $0).radiance
}
try require(edgeHits.allSatisfy { $0.y > 0.55 && $0.x < 0.14 }
    && edgeHits[0].w > 0 && edgeHits[0].w < 0.25 && edgeHits[1].w > edgeHits[0].w
    && edgeHits[2].w > edgeHits[1].w && edgeHits[2].w < distant.radiance.w,
    "Water SSR did not fade coverage smoothly at the source edge: \(edgeHits)")
print("Water SSR fades coverage toward the screen edge while retaining hit color")

// An oblique surface changes by several blocks of view depth between texels.
// The continuous intersection lies between rows 74 and 75, whose material
// colors should both contribute even though their view depths differ.
let slope: Float = 0.000006
let faceDepth = rows.map { row -> Float in
    if row < 71 { return 0.05 / 28.0 }
    return 0.05 / 176.0 + Float(row - 75) * slope
}
let oblique = try traceScene(faceDepth, rows.map { $0 < 75 ? red : green })
try require(abs(oblique.distance - 121.77) < 0.2
    && abs(oblique.radiance.x - 0.358) < 0.025 && abs(oblique.radiance.y - 0.439) < 0.025
    && oblique.radiance.w > 0.99, "Oblique water SSR: \(oblique)")
print("Oblique water SSR reconstructs the surface between source depth samples")

var foliageDepth = [Float](repeating: 0.0, count: width * height)
var foliageColor = [SIMD4<Float16>](repeating: red, count: width * height)
// One occupied raster texel against clear sky should keep its own color
// with reduced coverage. The arbitrary sky color must never enter the hit.
let leafAddress = 75 * width + 128
foliageDepth[leafAddress] = 0.05 / 176.0
foliageColor[leafAddress] = green
let leaf = try traceScene(foliageDepth, foliageColor)
try require(leaf.distance > 110 && leaf.radiance.y > 0.55 && leaf.radiance.x < 0.14
    && leaf.radiance.w > 0.20 && leaf.radiance.w < distant.radiance.w, "Thin foliage SSR: \(leaf)")
print("Thin foliage SSR passed: confidence \(leaf.radiance.w) with no sky color leak")
// The same isolated blade in front of terrain must keep its color and
// cover the entire footprint. A depth edge is not an opening to the sky.
var bankDepth = [Float](repeating: 0.05 / 210.0, count: width * height)
bankDepth[leafAddress] = foliageDepth[leafAddress]
let blade = try traceScene(bankDepth, foliageColor)
try require(abs(blade.distance - leaf.distance) < 0.05 && blade.radiance.y > 0.55
    && blade.radiance.x < 0.14 && blade.radiance.w > 0.99, "Sky behind a reflected blade: \(blade)")
let miss = try traceScene(Array(repeating: 0, count: width * height), foliageColor)
try require(miss.radiance == .zero && miss.distance == 0, "Clear-depth SSR: \(miss)")
print("Clear-depth SSR correctly returned a miss")

let occluder = try traceScene(Array(repeating: 0.05 / 28, count: rows.count), distantColor)
try require(occluder.radiance == .zero && occluder.distance == 0,
            "Geometry in front of the receiver contaminated a miss: \(occluder)")

let clearFog = view[9]
let clearRange = view[10]
view[9] = SIMD4(0.4, 0.6, 0.7, 1)
view[10] = SIMD4(80, 108, 80, 108)
let fogMiss = try traceScene(distantDepth, distantColor)
try require(fogMiss.radiance == .zero && fogMiss.distance == 0,
            "Screen continuation bypassed opaque fog: \(fogMiss)")
view[9] = clearFog
view[10] = clearRange

let reconstruction = try pipeline("test_water_reconstruction")
let receiverGrid = texture(.rgba32Float, 5, 5)
let hitDistances = texture(.r16Float, 5, 5)
let hitRadiance = texture(.rgba16Float, 5, 5)
upload(receiverGrid, Array(repeating: SIMD4<Float>(0, 1, 56, 32), count: 25))

func reconstruct(_ samples: [Int: (Float16, SIMD4<Float16>)]) throws -> SIMD4<Float> {
    var distances = [Float16](repeating: 0, count: 25)
    var radiance = [SIMD4<Float16>](repeating: .zero, count: 25)
    for (index, (distance, color)) in samples {
        distances[index] = distance
        radiance[index] = color
    }
    upload(hitDistances, distances)
    upload(hitRadiance, radiance)
    let commands = queue.makeCommandBuffer()!
    let encoder = commands.makeComputeCommandEncoder()!
    encoder.setComputePipelineState(reconstruction)
    encoder.setTexture(receiverGrid, index: 0)
    encoder.setTexture(hitDistances, index: 1)
    encoder.setTexture(hitRadiance, index: 2)
    encoder.setBuffer(buffer, offset: 0, index: 0)
    let one = MTLSize(width: 1, height: 1, depth: 1)
    encoder.dispatchThreads(one, threadsPerThreadgroup: one)
    encoder.endEncoding()
    commands.commit()
    commands.waitUntilCompleted()
    try require(commands.status == .completed, String(describing: commands.error))
    return buffer.contents().load(as: SIMD4<Float>.self)
}

let sharp = try reconstruct([11: (110, red), 12: (110, green), 13: (110, red), 17: (110, red)])
try require(sharp.x < 0.14 && sharp.y > 0.60 && sharp.w > 0.99, "Coherent center color was blurred: \(sharp)")
let isolated = try reconstruct([11: (145, red), 12: (110, green), 13: (145, red)])
try require(isolated == sharp, "Water resolve exposed sky at a covered depth edge: \(isolated)")
let silhouette = try reconstruct([11: (110, green)])
try require(silhouette == .zero, "A reflection spread beyond its silhouette: \(silhouette)")
let gap = try reconstruct([11: (110, green), 13: (111, green)])
try require(gap.y > 0.60 && gap.w > 0.65, "A coherent single-pixel gap was lost: \(gap)")
let depthEdge = try reconstruct([11: (110, green), 13: (145, red)])
try require(depthEdge == .zero, "Incompatible depths bridged a gap: \(depthEdge)")
print("Water reconstruction preserves the center color and fills only depth-consistent gaps")

// A differently scaled DH projection must produce the same view depth
// and screen hit in either Z convention, including across an oblique face.
let lodDepth = texture(.depth32Float, width, height)
let depthTest = try pipeline("test_reflection_depth")
let foregroundDepth = rows.map { $0 < 71 ? Float(0.05 / 28) : 0 }
for reverse in [true, false] {
    // Homogeneous inverse scaled by 3. Forward Z uses clip depth [-1, 1].
    var packet = inactiveLodProjection
    packet[0] = 3
    packet[5] = 3
    packet[14] = -3
    packet[11] = reverse ? 0.75 : -0.375
    packet[15] = reverse ? 0 : 0.375
    packet[19] = Float(bitPattern: reverse ? 1 : 0)
    packet[20] = Float(bitPattern: reverse ? 1 : 0)
    let fixture = LodFixture(depth: lodDepth, projection: packet)
    let clear: Float = reverse ? 0 : 1
    let far: Float = reverse ? 4 / 176 : 1 - 4 / 176

    var mainSamples = [Float](repeating: 0, count: width * height)
    mainSamples[1] = 0.05 / 28
    upload(depth, mainSamples)
    var lodSamples = [Float](repeating: clear, count: width * height)
    lodSamples[0] = far
    lodSamples[1] = far
    upload(lodDepth, lodSamples)

    let commands = queue.makeCommandBuffer()!
    let encoder = commands.makeComputeCommandEncoder()!
    encoder.setComputePipelineState(depthTest)
    encoder.setTexture(depth, index: 0)
    view.withUnsafeBytes { encoder.setBytes($0.baseAddress!, length: $0.count, index: 0) }
    bindLod(encoder, fixture: fixture, fallback: depth, textureIndex: 1, bufferIndex: 1)
    encoder.setBuffer(buffer, offset: 0, index: 3)
    let one = MTLSize(width: 1, height: 1, depth: 1)
    encoder.dispatchThreads(one, threadsPerThreadgroup: one)
    encoder.endEncoding()
    commands.commit()
    commands.waitUntilCompleted()
    try require(commands.status == .completed, String(describing: commands.error))

    let combined = buffer.contents().load(as: SIMD4<Float>.self)
    try require(abs(combined.x - 0.05 / 176) < 1.0e-7 && combined.y == mainSamples[1]
        && combined.z == 0 && combined.w == 0,
        "DH depth (reverse Z \(reverse)) lost distant geometry, foreground, clear sky or disabled LOD: \(combined)")

    // The water receiver lies at (v=0.45, depth=56), hence y=-5.6.
    // A shifted DH raster of that very same plane must never count as a bank.
    let emptyMain = Array(repeating: Float(0), count: rows.count)
    for jitter: Float in [-0.375, 0.375, 0.125, -0.625, 0.625, -0.125, -0.875, 0.875] {
        let planeDepths: [Float] = (0..<height).map { row in
            let y = (2 * Float(row) + 1 - jitter) / Float(height) - 1
            let z = 4 * -y / 5.6
            return z > 0 ? (reverse ? z : 1 - z) : clear
        }
        upload(lodDepth, rows.map { planeDepths[$0] })
        let selfHit = try traceScene(emptyMain, distantColor, lod: fixture)
        try require(selfHit.radiance == .zero && selfHit.distance == 0,
                    "DH water reflected itself at phase \(jitter), reverse Z \(reverse): \(selfHit)")
    }

    // A jittered DH silhouette can have valid depth but already carry sky
    // color. Full-detail foliage at the same pixel must still reflect.
    var edgeDepth = Array(repeating: clear, count: rows.count)
    edgeDepth[leafAddress] = far
    upload(lodDepth, edgeDepth)
    let edge = try traceScene(emptyMain, foliageColor, lod: fixture)
    try require(edge.radiance == .zero && edge.distance == 0,
                "Unsupported DH edge leaked into water, reverse Z \(reverse): \(edge)")
    let foregroundLeaf = try traceScene(foliageDepth, foliageColor, lod: fixture)
    try require(simd_distance(foregroundLeaf.radiance, leaf.radiance) < 0.001,
                "DH silhouette suppressed full-detail foliage: \(foregroundLeaf)")

    upload(lodDepth, rows.map { $0 < 71 ? clear : far })
    let dhHit = try traceScene(foregroundDepth, distantColor, lod: fixture)
    let coverage = texture(.rgba16Float, width, height)
    upload(coverage, Array(repeating: SIMD4<Float16>(0, 0, 0, 0.5), count: width * height))
    let hazy = try traceScene(foregroundDepth, distantColor, lod: fixture, fog: coverage)
    upload(coverage, Array(repeating: SIMD4<Float16>(0, 0, 0, 1), count: width * height))
    let hidden = try traceScene(foregroundDepth, distantColor, lod: fixture, fog: coverage)
    try require(abs(hazy.radiance.w - 0.5 * dhHit.radiance.w) < 0.01 && hidden.radiance.w == 0
            && abs(hazy.radiance.y - dhHit.radiance.y) < 0.01, "DH atmospheric reflection coverage: \(dhHit), \(hazy), \(hidden)")
    // The same source must be visible from opaque specular terrain and ice,
    // beyond their normal 128-block screen tracing range from the camera.
    for kind: Float in [2, 5] {
        let hit = try traceScene(foregroundDepth, distantColor, kind: kind, lod: fixture)
        try require(abs(hit.distance - dhHit.distance) < 1 && hit.radiance.y > 0.55 && hit.radiance.w > 0.65,
            "DH was lost for receiver kind \(kind) (reverse Z \(reverse)): \(hit)")
    }
    let lowerReceiver = try traceScene(foregroundDepth, distantColor, receiverDepth: 68, lod: fixture)
    try require(abs(dhHit.distance - distant.distance) < 0.2
        && simd_distance(dhHit.radiance, distant.radiance) < 0.025
        && lowerReceiver.distance > 100 && lowerReceiver.distance < dhHit.distance - 8
        && lowerReceiver.radiance.y > 0.55 && lowerReceiver.radiance.w > 0.7,
        "DH trace (reverse Z \(reverse)) lost one of the two water levels: \(dhHit), \(lowerReceiver)")

    upload(lodDepth, zip(rows, faceDepth).map { row, depth -> Float in
        if row < 71 { return clear }
        let dh = depth * (4 / 0.05)
        return reverse ? dh : 1 - dh
    })
    let obliqueLod = try traceScene(foregroundDepth, rows.map { $0 < 75 ? red : green }, lod: fixture)
    try require(abs(obliqueLod.distance - oblique.distance) < 0.2
        && simd_distance(obliqueLod.radiance, oblique.radiance) < 0.04,
        "DH trace (reverse Z \(reverse)) failed oblique depth interpolation: \(obliqueLod)")
}
print("Water SSR reads DH depth in both Z conventions, honors foreground and traces two water levels")

// A transparent outer skin triangle must leave the deeper, padded body visible.
// Magenta padding would make incorrect full-array UV normalization visible.
// One transparent cutout triangle precedes an opaque cutout triangle.
// Both are in the same page and no model competes for the ray.
let cutoutTest = try pipeline("test_page_cutout")
let cutoutAtlas = texture(.rgba16Float, 2, 1)
upload(cutoutAtlas, [SIMD4<Float16>(0, 0, 0, 0), SIMD4<Float16>(0, 1, 0, 1)])
var page = [Float](repeating: 0, count: 20 + 18 + 54)
page[4] = 1; page[5] = 5; page[6] = 2
page.replaceSubrange(8..<20, with: [-1, -1, 2, 1, 1, 1, 5, 0, 2, 0, 0, 0])
page.replaceSubrange(20..<38, with: [-1,-1,3, 1,-1,3, 0,1,3, -1,-1,4, 1,-1,4, 0,1,4])
for triangle in 0..<2 {
    let base = 38 + triangle * 27
    page[base] = 0.5
    for vertex in 0..<3 {
        page[base + 3 + vertex * 4] = triangle == 0 ? 0.25 : 0.75
        page[base + 4 + vertex * 4] = 0.5
    }
}
func checkCutoutPage(_ page: [Float], emission: Float = 0, pageWord: Int = 0, headerWords: Int = 2) throws {
    let pageBuffer = page.withUnsafeBytes { device.makeBuffer(bytes: $0.baseAddress!, length: $0.count)! }
    let cutoutCommands = queue.makeCommandBuffer()!
    let cutoutEncoder = cutoutCommands.makeComputeCommandEncoder()!
    cutoutEncoder.setComputePipelineState(cutoutTest)
    cutoutEncoder.setTexture(cutoutAtlas, index: 0)
    cutoutEncoder.setBuffer(pageBuffer, offset: 0, index: 0)
    cutoutEncoder.setBuffer(buffer, offset: 0, index: 1)
    var pageInfo = SIMD2<Int32>(Int32(pageWord), Int32(headerWords))
    cutoutEncoder.setBytes(&pageInfo, length: MemoryLayout<SIMD2<Int32>>.stride, index: 2)
    cutoutEncoder.dispatchThreads(.init(width: 1, height: 1, depth: 1), threadsPerThreadgroup: .init(width: 1, height: 1, depth: 1))
    cutoutEncoder.endEncoding()
    cutoutCommands.commit()
    cutoutCommands.waitUntilCompleted()
    try require(cutoutCommands.status == .completed, String(describing: cutoutCommands.error))
    let cutoutResult = buffer.contents().load(as: SIMD4<Float>.self)
    try require(abs(cutoutResult.x - 4) < 0.001 && cutoutResult.y == 1 && abs(cutoutResult.z - emission) < 0.001,
                "Unexpected depth, coverage or emissive mask on a cutout page: \(cutoutResult)")
}
try checkCutoutPage(page)
// Fragmented material records use signed float4 offsets relative to the page.
// The transparent foreground and opaque base share a chunk. The matching
// emissive mask occupies a partial second chunk on the other side of the BVH.
for (first, second) in [(-16, 24), (24, -16)] {
    let origin = 16 * 4
    let base = origin + first * 4
    let mask = origin + second * 4
    var arena = [Float](repeating: 0, count: origin + 24 * 4 + 56)
    // Three header words, one leaf, then three contiguous position records.
    // A shift of one places two material records in each full chunk.
    arena.replaceSubrange((origin + 4)..<(origin + 10), with: [1, 6, -1, 0, Float(first), Float(second)])
    arena.replaceSubrange((origin + 12)..<(origin + 42), with: page[8..<38])
    arena[origin + 20] = 3
    arena.replaceSubrange((origin + 42)..<(origin + 51), with: page[29..<38])
    arena.replaceSubrange(base..<(base + 54), with: page[38..<92])
    arena.replaceSubrange(mask..<(mask + 27), with: page[65..<92])
    arena[mask + 1] = 1
    arena[mask + 26] = 1
    try checkCutoutPage(arena, emission: 4, pageWord: origin / 4, headerWords: 3)
    for vertex in 0..<3 { arena[mask + 3 + vertex * 4] = 0.25 }
    try checkCutoutPage(arena, pageWord: origin / 4, headerWords: 3)
}
// An emissive sidecar sorted first must not hide the next accepted surface.
page[38] = 0
page[38 + 26] = 1
try checkCutoutPage(page)
// A matching mask may shade the base in either order. Transparent
// pixels and unrelated coplanar triangles must supply no emission.
for i in 0..<9 { page[20 + i] = page[29 + i] }
page[38] = 0.5
page[39] = 1
try checkCutoutPage(page)
for vertex in 0..<3 { page[38 + 3 + vertex * 4] = 0.75 }
try checkCutoutPage(page, emission: 4)
for i in 0..<27 { page.swapAt(38 + i, 65 + i) }
try checkCutoutPage(page, emission: 4)
page[29] = -0.75
try checkCutoutPage(page)
print("Transparent terrain cutout, masked emission and coplanar face validation passed")

let modelTest = try pipeline("test_model_occlusion")
let skinDescriptor = MTLTextureDescriptor.texture2DDescriptor(
    pixelFormat: .rgba8Unorm, width: 4, height: 4, mipmapped: false)
skinDescriptor.textureType = .type2DArray
skinDescriptor.arrayLength = 2
skinDescriptor.storageMode = .shared
skinDescriptor.usage = .shaderRead
let skins = device.makeTexture(descriptor: skinDescriptor)!
let clear = [SIMD4<UInt8>](repeating: .zero, count: 16)
var body = [SIMD4<UInt8>](repeating: SIMD4(255, 0, 255, 255), count: 16)
body[5] = SIMD4(0, 255, 0, 255)
for (layer, pixels) in [clear, body].enumerated() {
    pixels.withUnsafeBytes {
        skins.replace(region: MTLRegionMake2D(0, 0, 4, 4), mipmapLevel: 0, slice: layer,
                      withBytes: $0.baseAddress!, bytesPerRow: 16, bytesPerImage: 64)
    }
}

typealias Word = SIMD4<Float>
let modelHeader = 19 // Three fixed metadata words, then the 16 possible texture extents.
let triangleBase = modelHeader + 3
func triangle(_ distance: Float, _ layer: Int) -> [Word] {
    let uv = Word(0.75, 0.75, 0, 240.0 / 256.0)
    let flags = Float(512 | (layer << 10) | 4096 | 8192)
    return [Word(-1, -1, distance, 0.1), Word(1, -1, distance, 0), Word(0, 1, distance, 0),
            uv, uv, uv, Word(1, 1, 1, 0), Word(1, 1, 1, 0), Word(1, 1, 1, flags)]
}
var models = [Word](repeating: .zero, count: modelHeader)
models[0].w = 1
models[1] = Word(1, Float(triangleBase), 2, 0)
models[2].x = 3
models[4] = Word(2, 2, 0, 0)
models += [Word(-1, -1, 3, 1), Word(1, 1, 4, 0), Word(2, 0, 0, 0)]
models += triangle(3, 0) + triangle(4, 1)
let modelBuffer = models.withUnsafeBytes { device.makeBuffer(bytes: $0.baseAddress!, length: $0.count)! }
var modelView = view
modelView.replaceSubrange(11...14, with: columns(matrix_identity_float4x4))
modelView[15] = Word(0, 0, 0, Float(modelHeader))
let modelShadow = texture(.depth32Float, 1, 1)

func testModel(unknownDistance: Float, shadowDepth: Float? = nil) throws -> (Word, Word) {
    var directory = [Word](repeating: .zero, count: modelHeader)
    directory[0].w = 1
    directory[1].x = 1
    directory += [
        Word(-1, -1, unknownDistance, 1),
        Word(1, 1, unknownDistance + 1, 0),
        Word(0, 0, 0, 3)
    ]
    // Full EnvironmentShadowBindingAbi. A lit receiver at reverse depth 0.5
    // passes the comparison against 0.1 and is occluded by a caster at 0.9.
    var environment = [Word](repeating: .zero, count: 40)
    environment[15] = Word(.pi, .pi, .pi, 0)
    if shadowDepth != nil {
        environment[3] = Word(0, 0, 0.5, 1)
        environment[12] = Word(0, 0, -1, 1)
        environment[13] = environment[15]
        environment[15] *= 0.125
        environment[16] = Word(10, 20, 0, 20)
        environment[19] = Word(Float(bitPattern: 1), Float(bitPattern: 2), 0, Float(bitPattern: 1))
    }
    upload(modelShadow, [shadowDepth ?? 0])
    let commands = queue.makeCommandBuffer()!
    let encoder = commands.makeComputeCommandEncoder()!
    encoder.setComputePipelineState(modelTest)
    encoder.setTexture(scene, index: 0)
    encoder.setTexture(skins, index: 1)
    encoder.setTexture(modelShadow, index: 2)
    modelView.withUnsafeBytes { encoder.setBytes($0.baseAddress!, length: $0.count, index: 0) }
    encoder.setBuffer(buffer, offset: 0, index: 1)
    directory.withUnsafeBytes { encoder.setBytes($0.baseAddress!, length: $0.count, index: 2) }
    encoder.setBuffer(modelBuffer, offset: 0, index: 3)
    environment.withUnsafeBytes { encoder.setBytes($0.baseAddress!, length: $0.count, index: 4) }
    let one = MTLSize(width: 1, height: 1, depth: 1)
    encoder.dispatchThreads(one, threadsPerThreadgroup: one)
    encoder.endEncoding()
    commands.commit()
    commands.waitUntilCompleted()
    try require(commands.status == .completed, String(describing: commands.error))
    let values = buffer.contents().assumingMemoryBound(to: Word.self)
    return (values[0], values[1])
}

let modelInFront = try testModel(unknownDistance: 6)
try require(simd_distance(modelInFront.0, Word(0, 1, 0, 1)) < 0.001 && modelInFront.1 == Word(4, 1, 0, 0),
            "Transparent skin shell or padding hid the model: \(modelInFront)")
let modelBehind = try testModel(unknownDistance: 3.5)
try require(modelBehind.0 == .zero && modelBehind.1 == .zero,
            "An unknown section in front did not suppress the model: \(modelBehind)")
let litModel = try testModel(unknownDistance: 6, shadowDepth: 0.1)
let shadedModel = try testModel(unknownDistance: 6, shadowDepth: 0.9)
try require(abs(litModel.0.y - 1.125) < 0.001 && abs(shadedModel.0.y - 0.125) < 0.001
    && litModel.0.w == 1 && shadedModel.0.w == 1 && litModel.1 == shadedModel.1,
    "World reflection must suppress direct sunlight on the same hit in shadow: \(litModel) vs \(shadedModel)")
print("World reflection uses terrain shadow visibility at the reflected model hit")
print("Hybrid models preserve cutout and padded skin sampling, and honor nearer unknown sections")

// Sweep to and past the field edge. Pick a partial weight from the actual
// curve so the scroll test below does not depend on a particular ramp width.
let handoffTest = try pipeline("test_water_handoff")
let handoffCount = 72 * 8 + 1
let handoffSamples = device.makeBuffer(length: handoffCount * MemoryLayout<Word>.stride, options: .storageModeShared)!
let handoffCommands = queue.makeCommandBuffer()!
let handoffEncoder = handoffCommands.makeComputeCommandEncoder()!
handoffEncoder.setComputePipelineState(handoffTest)
handoffEncoder.setBuffer(handoffSamples, offset: 0, index: 0)
handoffEncoder.dispatchThreads(.init(width: handoffCount, height: 1, depth: 1),
                               threadsPerThreadgroup: .init(width: 32, height: 1, depth: 1))
handoffEncoder.endEncoding()
handoffCommands.commit()
handoffCommands.waitUntilCompleted()
try require(handoffCommands.status == .completed, String(describing: handoffCommands.error))
let handoffWeights = handoffSamples.contents().assumingMemoryBound(to: Word.self)
var handoffMid = 0
for index in 0..<handoffCount {
    let weights = handoffWeights[index]
    let previous = index == 0 ? 0 : handoffWeights[index - 1].x
    try require(weights == Word(repeating: weights.x) && weights.x >= previous && weights.x - previous < 0.125,
                "Asymmetric or abrupt water handoff at sample \(index): \(weights) after \(previous)")
    if abs(weights.x - 0.5) < abs(handoffWeights[handoffMid].x - 0.5) { handoffMid = index }
}
try require(handoffWeights[0].x == 0 && handoffWeights[64 * 8].x == 1 && handoffWeights[handoffCount - 1].x == 1
            && abs(handoffWeights[handoffMid].x - 0.5) < 0.1, "Water handoff did not span the field boundary")

// A full-weight BVH result survives the screen pass, including the last
// column of an odd-sized receiver raster. With world input disabled the
// same zero-depth scene must clear that result to an SSR miss.
let waterTrace = try pipeline("metallum_reflection_trace")
let oddWidth = 7
let oddHeight = 5
let oddReceivers = texture(.rgba32Float, oddWidth, oddHeight)
let oddOutput = texture(.rgba16Float, oddWidth, oddHeight)
let oddDistance = texture(.r16Float, oddWidth, oddHeight)
let oddScreen = texture(.rgba16Float, oddWidth, oddHeight)
let oddDepth = texture(.depth32Float, oddWidth, oddHeight)
let oddPyramid = texture(.rg32Float, (oddWidth + 1) / 2, (oddHeight + 1) / 2)
let oddScene = texture(.rgba16Float, oddWidth, oddHeight)
let waterQuery = SIMD4<Float>(0, 1, 4, 32)
let oddCount = oddWidth * oddHeight
upload(oddReceivers, [SIMD4<Float>](repeating: waterQuery, count: oddCount))
upload(oddDepth, [Float](repeating: 0, count: oddCount))
upload(oddDistance, [Float16](repeating: 0, count: oddCount))
upload(oddPyramid, [SIMD2<Float>](repeating: SIMD2(0, 1), count: oddPyramid.width * oddPyramid.height))
upload(oddScene, [SIMD4<Float16>](repeating: .zero, count: oddCount))
let outputHit = SIMD4<Float16>(0, 1, 0, 1)
func traceOddWater(worldFlag: UInt32, hitBeforeTrace: SIMD4<Float16> = outputHit,
                   marker: Float16 = 0, wall: Bool = false, column: Int = oddWidth / 2) throws -> SIMD4<Float16> {
    upload(oddOutput, [SIMD4<Float16>](repeating: hitBeforeTrace, count: oddCount))
    upload(oddDistance, [Float16](repeating: marker, count: oddCount))
    let commands = queue.makeCommandBuffer()!
    let encoder = commands.makeComputeCommandEncoder()!
    encoder.setComputePipelineState(waterTrace)
    encoder.setTexture(noFog, index: 8)
    let inputs = [oddReceivers, wall ? depth : oddDepth, wall ? pyramid : oddPyramid,
                  wall ? scene : oddScene, oddOutput, oddDistance, oddScreen]
    for (index, input) in inputs.enumerated() {
        encoder.setTexture(input, index: index)
    }
    view.withUnsafeBytes { encoder.setBytes($0.baseAddress!, length: $0.count, index: 0) }
    var tile = SIMD2<UInt32>.zero
    var world = worldFlag
    encoder.setBytes(&tile, length: MemoryLayout<SIMD2<UInt32>>.stride, index: 1)
    encoder.setBytes(&world, length: MemoryLayout<UInt32>.stride, index: 2)
    bindLod(encoder, fallback: oddDepth, textureIndex: 7, bufferIndex: 3)
    encoder.dispatchThreadgroups(.init(width: 1, height: 1, depth: 1),
                                 threadsPerThreadgroup: .init(width: 8, height: 8, depth: 1))
    encoder.endEncoding()
    commands.commit()
    commands.waitUntilCompleted()
    try require(commands.status == .completed, String(describing: commands.error))
    let probe = wall ? MTLRegionMake2D(column, 1, 1, 1) : MTLRegionMake2D(oddWidth - 1, oddHeight - 1, 1, 1)
    var hit = SIMD4<Float16>.zero
    oddOutput.getBytes(&hit, bytesPerRow: MemoryLayout<SIMD4<Float16>>.stride, from: probe, mipmapLevel: 0)
    var distance: Float16 = 0
    oddDistance.getBytes(&distance, bytesPerRow: MemoryLayout<Float16>.stride, from: probe, mipmapLevel: 0)
    try require(wall ? distance > 1 : distance == 0, "Unexpected SSR distance after handoff \(marker): \(distance)")
    return hit
}
let protectedWorld = try traceOddWater(worldFlag: 1)
let partialHit = SIMD4<Float16>(0, 1, 0, 0.375)
let offscreenWorld = try traceOddWater(worldFlag: 1, hitBeforeTrace: partialHit)
try require(offscreenWorld == partialHit, "SSR miss discarded offscreen world coverage")
let noWorld = try traceOddWater(worldFlag: 0)
try require(protectedWorld == outputHit && noWorld == .zero, "Odd receiver SSR overwrote a certified BVH hit")
for worldHit in [outputHit, partialHit] {
    let retained = try traceOddWater(worldFlag: 1, hitBeforeTrace: worldHit, marker: 1)
    try require(retained == worldHit, "Marked SSR miss changed geometric coverage or color: \(retained)")
}
// A red wall actually intersects the screen ray. Its color should gradually
// replace the green world hit without introducing any sky between the two.
_ = try traceScene([Float](repeating: 0.05 / 68, count: rows.count), [SIMD4<Float16>](repeating: red, count: rows.count))
let wallScreen = try traceOddWater(worldFlag: 0, wall: true)
let mixedWall = try traceOddWater(worldFlag: 1, marker: 0.5, wall: true)
let outerWall = try traceOddWater(worldFlag: 1, marker: 1, wall: true)
try require(wallScreen.x > 0.8 && outerWall == wallScreen && mixedWall.w > 0.99
            && mixedWall.x > outputHit.x && mixedWall.x < outerWall.x
            && mixedWall.y < outputHit.y && mixedWall.y > outerWall.y,
            "Water handoff lost the wall or exposed sky: \(wallScreen), \(mixedWall), \(outerWall)")
let weakWall = try traceOddWater(worldFlag: 0, wall: true, column: 0)
let coveredEdge = try traceOddWater(worldFlag: 1, marker: 1, wall: true, column: 0)
try require(weakWall.w > 0 && weakWall.w < 0.95 && coveredEdge.w == 1 && coveredEdge.y > weakWall.y,
            "A partial screen hit weakened world coverage at the edge: \(weakWall), \(coveredEdge)")
print("Screen dispatch preserves certified world hits at odd receiver extents")

let compact = try pipeline("metallum_reflection_compact")
let iceQuery = SIMD4<Float>(512, 512, 4, Float(5 << 5))
let metalQuery = SIMD4<Float>(0, 1, 4, Float(2 << 5))
let centerIndex = (oddHeight / 2) * oddWidth + oddWidth / 2
// Run the production fallback on a partial tile. An ice hit has a distance
// but no current water radiance, so it must never bridge a water gap.
let screenResolve = try pipeline("metallum_reflection_water_screen_resolve")
func resolveWaterGap(right: SIMD4<Float>) throws -> [SIMD4<Float16>] {
    var receivers = [SIMD4<Float>](repeating: waterQuery, count: oddCount)
    receivers[centerIndex + 1] = right
    var distances = [Float16](repeating: 0, count: oddCount)
    distances[centerIndex - 1] = 110
    distances[centerIndex + 1] = 111
    distances[0] = -1
    var output = [SIMD4<Float16>](repeating: .zero, count: oddCount)
    output[0].w = -2
    output[centerIndex + 1] = red
    upload(oddOutput, output)
    upload(oddReceivers, receivers)
    upload(oddDistance, distances)
    upload(oddScreen, [SIMD4<Float16>](repeating: green, count: oddCount))
    let commands = queue.makeCommandBuffer()!
    let encoder = commands.makeComputeCommandEncoder()!
    encoder.setComputePipelineState(screenResolve)
    for (index, input) in [oddReceivers, oddDistance, oddScreen, oddOutput].enumerated() {
        encoder.setTexture(input, index: index)
    }
    var tile = SIMD2<UInt32>.zero
    encoder.setBytes(&tile, length: MemoryLayout<SIMD2<UInt32>>.stride, index: 0)
    encoder.dispatchThreadgroups(.init(width: 1, height: 1, depth: 1),
                                 threadsPerThreadgroup: .init(width: 8, height: 8, depth: 1))
    encoder.endEncoding()
    commands.commit()
    commands.waitUntilCompleted()
    try require(commands.status == .completed, String(describing: commands.error))
    output.withUnsafeMutableBytes {
        oddOutput.getBytes($0.baseAddress!, bytesPerRow: oddWidth * MemoryLayout<SIMD4<Float16>>.stride,
                           from: MTLRegionMake2D(0, 0, oddWidth, oddHeight), mipmapLevel: 0)
    }
    return output
}
let resolvedWater = try resolveWaterGap(right: waterQuery)
try require(resolvedWater[centerIndex].y > 0.6 && resolvedWater[centerIndex].w > 0.65
            && resolvedWater[0].w == -2 && resolvedWater[centerIndex + 1] == red, "Water fallback lost coverage or overwrote occlusion")
let resolvedIce = try resolveWaterGap(right: iceQuery)
try require(resolvedIce[centerIndex] == .zero && resolvedIce[centerIndex + 1] == red,
            "Water fallback borrowed stale radiance from ice or replaced an ice hit")
print("Screen-only water resolves positive coverage and preserves ice and occlusion")

var compactReceivers = [SIMD4<Float>](repeating: .zero, count: oddCount)
compactReceivers[1] = waterQuery
compactReceivers[2] = metalQuery
compactReceivers[3] = iceQuery
compactReceivers[centerIndex] = iceQuery
var compactResults = [SIMD4<Float16>](repeating: .zero, count: oddCount)
compactResults[3] = SIMD4(0.2, 0.3, 0.4, 0.5)
upload(oddReceivers, compactReceivers)
upload(oddOutput, compactResults)
var compactDistances = [Float16](repeating: -1, count: oddCount)
for index in [1, 2, 3, centerIndex] {
    compactDistances[index] = 0
}
upload(oddDistance, compactDistances)
let misses = device.makeBuffer(length: oddCount * MemoryLayout<UInt32>.stride, options: .storageModeShared)!
let missCount = device.makeBuffer(length: MemoryLayout<UInt32>.stride, options: .storageModeShared)!
let disabledModels = device.makeBuffer(length: MemoryLayout<SIMD4<Float>>.stride, options: .storageModeShared)!
disabledModels.contents().storeBytes(of: SIMD4<Float>.zero, as: SIMD4<Float>.self)
let missReset = try pipeline("metallum_reflection_miss_reset")
let missArgs = try pipeline("metallum_reflection_miss_args")
let worldArguments = device.makeBuffer(length: 3 * MemoryLayout<UInt32>.stride, options: .storageModeShared)!
var compactMetrics: UInt32 = 0
func compactFixture() throws -> [UInt32] {
    let compactCommands = queue.makeCommandBuffer()!
    let compactEncoder = compactCommands.makeComputeCommandEncoder()!
    compactEncoder.setComputePipelineState(missReset)
    let one = MTLSize(width: 1, height: 1, depth: 1)
    compactEncoder.setBuffer(missCount, offset: 0, index: 0)
    compactEncoder.dispatchThreadgroups(one, threadsPerThreadgroup: one)
    compactEncoder.memoryBarrier(scope: .buffers)
    compactEncoder.setComputePipelineState(compact)
    compactEncoder.setTexture(oddReceivers, index: 0)
    compactEncoder.setTexture(oddOutput, index: 2)
    compactEncoder.setTexture(oddDistance, index: 3)
    view.withUnsafeBytes { compactEncoder.setBytes($0.baseAddress!, length: $0.count, index: 0) }
    var compactTile = SIMD2<UInt32>.zero
    compactEncoder.setBytes(&compactTile, length: MemoryLayout<SIMD2<UInt32>>.stride, index: 1)
    compactEncoder.setBuffer(missCount, offset: 0, index: 2)
    compactEncoder.setBuffer(misses, offset: 0, index: 3)
    compactEncoder.setBuffer(missCount, offset: 0, index: 4)
    compactEncoder.setBytes(&compactMetrics, length: MemoryLayout<UInt32>.stride, index: 5)
    compactEncoder.setBuffer(disabledModels, offset: 0, index: 6)
    compactEncoder.dispatchThreadgroups(.init(width: 1, height: 1, depth: 1),
                                        threadsPerThreadgroup: .init(width: 8, height: 8, depth: 1))
    compactEncoder.memoryBarrier(scope: .buffers)
    compactEncoder.setComputePipelineState(missArgs)
    compactEncoder.setBuffer(missCount, offset: 0, index: 0)
    compactEncoder.setBuffer(worldArguments, offset: 0, index: 1)
    compactEncoder.setBuffer(missCount, offset: 0, index: 2)
    compactEncoder.setBytes(&compactMetrics, length: MemoryLayout<UInt32>.stride, index: 3)
    compactEncoder.dispatchThreadgroups(one, threadsPerThreadgroup: one)
    compactEncoder.endEncoding()
    compactCommands.commit()
    compactCommands.waitUntilCompleted()
    try require(compactCommands.status == .completed, String(describing: compactCommands.error))
    let words = worldArguments.contents().assumingMemoryBound(to: UInt32.self)
    return Array(UnsafeBufferPointer(start: words, count: 3))
}
let mixedArgs = try compactFixture()
let compactCount = Int(missCount.contents().load(as: UInt32.self))
try require(compactCount == 4, "Expected ice, water and metal misses, got \(compactCount) world queries")
let compactPixels = misses.contents().assumingMemoryBound(to: UInt32.self)
try require(Set(UnsafeBufferPointer(start: compactPixels, count: compactCount)) == Set([1, 2, 3, UInt32(centerIndex)]),
            "Ice SSR misses and partial hits must reach world tracing")
try require(mixedArgs == [1, 1, 1], "Four world misses must dispatch one world-ray group: \(mixedArgs)")

func requireOpaqueMisses(_ args: [UInt32], _ message: String) throws {
    let count = Int(missCount.contents().load(as: UInt32.self))
    try require(args == [1, 1, 1] && count == 3
        && Set(UnsafeBufferPointer(start: compactPixels, count: count)) == Set([2, 3, UInt32(centerIndex)]), message)
}
compactDistances[1] = 100
compactResults[1].w = 0.5
upload(oddOutput, compactResults)
upload(oddDistance, compactDistances)
try requireOpaqueMisses(compactFixture(), "A directly blended water hit was queued a second time")
compactDistances[1] = -1
upload(oddDistance, compactDistances)
try requireOpaqueMisses(compactFixture(), "Occluded water must stay out of the world miss queue")
compactDistances[1] = 0
upload(oddDistance, compactDistances)
compactResults[1].w = 1
upload(oddOutput, compactResults)
try requireOpaqueMisses(compactFixture(), "Certified water must stay out of the world miss queue")

// Render through the common resolve into a real, normalized SDR attachment.
let sdrSize = 8
let sdrPixels = sdrSize * sdrSize
let sdrReceiver = texture(.rgba32Float, sdrSize, sdrSize)
let sdrDepth = texture(.depth32Float, sdrSize, sdrSize)
let sdrHits = texture(.rgba16Float, sdrSize, sdrSize)
let sdrDescriptor = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: .rgba8Unorm,
    width: sdrSize, height: sdrSize, mipmapped: false)
sdrDescriptor.storageMode = .shared
sdrDescriptor.usage = .renderTarget
let sdrColor = device.makeTexture(descriptor: sdrDescriptor)!
let sdrPipelineDescriptor = MTLRenderPipelineDescriptor()
sdrPipelineDescriptor.vertexFunction = library.makeFunction(name: "metallum_reflection_tile_vertex")
sdrPipelineDescriptor.fragmentFunction = library.makeFunction(name: "metallum_reflection_opaque_resolve")
let sdrAttachment = sdrPipelineDescriptor.colorAttachments[0]!
sdrAttachment.pixelFormat = .rgba8Unorm
sdrAttachment.isBlendingEnabled = true
sdrAttachment.sourceRGBBlendFactor = .one
sdrAttachment.destinationRGBBlendFactor = .one
sdrAttachment.sourceAlphaBlendFactor = .zero
sdrAttachment.destinationAlphaBlendFactor = .one
let sdrPipeline = try device.makeRenderPipelineState(descriptor: sdrPipelineDescriptor)
let baseSdr = SIMD4<UInt8>(16, 32, 48, 128)
upload(sdrDepth, Array(repeating: Float(0.05 / 4.0), count: sdrPixels))
upload(sdrHits, Array(repeating: SIMD4<Float16>(0.24, 0.16, 0.08, 1), count: sdrPixels))
func resolveSdr(_ kind: Int) throws -> SIMD4<UInt8> {
    let normalAndResponse = Float(512 | (255 << 10))
    let receiver = SIMD4(normalAndResponse, normalAndResponse, 4, Float((255 << 8) | (kind << 5)))
    upload(sdrReceiver, Array(repeating: receiver, count: sdrPixels))
    let pass = MTLRenderPassDescriptor()
    pass.colorAttachments[0].texture = sdrColor
    pass.colorAttachments[0].loadAction = .clear
    pass.colorAttachments[0].storeAction = .store
    pass.colorAttachments[0].clearColor = MTLClearColorMake(
        Double(baseSdr.x) / 255, Double(baseSdr.y) / 255, Double(baseSdr.z) / 255, Double(baseSdr.w) / 255)
    let commands = queue.makeCommandBuffer()!
    let encoder = commands.makeRenderCommandEncoder(descriptor: pass)!
    encoder.setRenderPipelineState(sdrPipeline)
    var tile = SIMD2<UInt32>.zero
    var extent = SIMD2<UInt32>(UInt32(sdrSize), UInt32(sdrSize))
    encoder.setVertexBytes(&tile, length: MemoryLayout<SIMD2<UInt32>>.stride, index: 0)
    encoder.setVertexBytes(&extent, length: MemoryLayout<SIMD2<UInt32>>.stride, index: 1)
    encoder.setFragmentTexture(sdrReceiver, index: 0)
    encoder.setFragmentTexture(sdrDepth, index: 1)
    encoder.setFragmentTexture(sdrHits, index: 2)
    view.withUnsafeBytes { encoder.setFragmentBytes($0.baseAddress!, length: $0.count, index: 0) }
    encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 6)
    encoder.endEncoding()
    commands.commit()
    commands.waitUntilCompleted()
    try require(commands.status == .completed, String(describing: commands.error))
    var color = SIMD4<UInt8>.zero
    sdrColor.getBytes(&color, bytesPerRow: MemoryLayout<SIMD4<UInt8>>.stride,
        from: MTLRegionMake2D(sdrSize / 2, sdrSize / 2, 1, 1), mipmapLevel: 0)
    return color
}

for kind in [2, 3, 4, 5] {
    let color = try resolveSdr(kind)
    try require(abs(Int(color.x) - 77) <= 1 && abs(Int(color.y) - 73) <= 1
                && abs(Int(color.z) - 68) <= 1 && color.w == baseSdr.w,
                "SDR opaque receiver \(kind) failed resolved RGB or alpha: \(color)")
}
let glassSdr = try resolveSdr(7)
try require(glassSdr == baseSdr, "SDR opaque resolve must preserve the translucent glass path")
print("SDR opaque resolve covers metal, wet terrain and ice while preserving color alpha")

let worldFallback = try pipeline("metallum_reflection_world_fallback")
let directWorld = try pipeline("metallum_reflection_water_world")
let offscreenAtlas = texture(.rgba16Float, 1, 1)
upload(offscreenAtlas, [SIMD4<Float16>(1, 0, 0, 1)])
var skyEnvironment = [Word](repeating: .zero, count: 40)
skyEnvironment[15] = Word(.pi, .pi, .pi, 0)
let geometrySamplerDescriptor = MTLSamplerDescriptor()
geometrySamplerDescriptor.normalizedCoordinates = true
let geometrySampler = device.makeSamplerState(descriptor: geometrySamplerDescriptor)!
geometrySamplerDescriptor.compareFunction = .greaterEqual
let compareSampler = device.makeSamplerState(descriptor: geometrySamplerDescriptor)!
func traceWorld(contactDepth: Float? = nil, kind: Int = 5, target: Float = 4,
                signedRange: Float = 0, fieldShift: Float = 0, onScreen: Bool = false,
                expectedHandoff: Float = 0) throws -> SIMD4<Float16> {
    // The ice sits 4 blocks in front of the camera. A red triangle behind the
    // camera is visible in its reflection. An optional dark face just off the
    // receiver must intercept the reflected ray before it reaches the red one.
    let depths: [Float] = contactDepth.map { [$0, target] } ?? [target]
    let firstDepth = depths[0]
    let lastDepth = depths[depths.count - 1]
    var directory = [Word](repeating: .zero, count: modelHeader)
    directory[0].w = 1
    directory[1] = Word(1, 1, 64, 0)
    directory += [Word(-1, -1, firstDepth + fieldShift, 1), Word(1, 1, lastDepth + fieldShift, 0),
                  Word(0, 0, fieldShift, 1)]
    let directoryBuffer = directory.withUnsafeBytes {
        device.makeBuffer(bytes: $0.baseAddress!, length: $0.count)!
    }
    let primitiveStart = (modelHeader + 3) * 4
    let materialStart = primitiveStart + depths.count * 9
    var page = [Float](repeating: 0, count: materialStart + depths.count * 27)
    page[4] = 1
    page[5] = Float(modelHeader + 3)
    page[6] = Float(depths.count)
    page.replaceSubrange((modelHeader * 4)..<primitiveStart,
                         with: [-1, -1, firstDepth, 1, 1, 1, lastDepth, 0, Float(depths.count), 0, 0, 0])
    for (index, depth) in depths.enumerated() {
        let primitive = primitiveStart + index * 9
        page.replaceSubrange(primitive..<(primitive + 9), with: [-1, -1, depth, 1, -1, depth, 0, 1, depth])
        let material = materialStart + index * 27
        for vertex in 0..<3 {
            page[material + 3 + vertex * 4] = 0.5
            page[material + 4 + vertex * 4] = 0.5
            if depth == target {
                for color in 0..<3 { page[material + 15 + vertex * 4 + color] = 1 }
            }
        }
    }
    let terrainBuffer = page.withUnsafeBytes { device.makeBuffer(bytes: $0.baseAddress!, length: $0.count)! }
    var params = modelView
    params[15].z = fieldShift
    // Byte offset 140 is viewUp.w. Aim the water normal toward the eye for the same test ray.
    params[8] = kind == 1 ? Word(0, 0, 1, signedRange) : Word(0, 1, 0, signedRange)
    let normal = kind == 1 ? Float(0) : Float(512 | (512 << 10))
    var receivers = [Word](repeating: .zero, count: oddCount)
    receivers[centerIndex] = Word(normal, normal, 4, Float(kind << 5))
    if onScreen {
        // Turn toward the wall. A grazing water ray travels along world +Z
        // and rises by 0.02 blocks per block after the receiver at depth four.
        params[8] = Word(0, 1, 0, signedRange)
        params[11].x = -1
        params[13].z = -1
        params[15].y = -0.02 * (target - 4)
        receivers[centerIndex] = waterQuery
    }
    var distances = [Float16](repeating: -1, count: oddCount)
    distances[centerIndex] = 0
    upload(oddReceivers, receivers)
    upload(oddDistance, distances)
    upload(oddOutput, [SIMD4<Float16>](repeating: .zero, count: oddCount))
    missCount.contents().storeBytes(of: UInt32(1), as: UInt32.self)
    compactPixels[0] = UInt32(centerIndex)
    let commands = queue.makeCommandBuffer()!
    let encoder = commands.makeComputeCommandEncoder()!
    let one = MTLSize(width: 1, height: 1, depth: 1)
    let direct = signedRange < 0 || kind == 1
    encoder.setComputePipelineState(direct ? directWorld : worldFallback)
    if direct {
        let inputs = [oddReceivers, oddDistance, oddOutput, offscreenAtlas, offscreenAtlas, skins, oddDepth, oddScene]
        for (index, input) in inputs.enumerated() { encoder.setTexture(input, index: index) }
        var tile = SIMD2<UInt32>.zero
        encoder.setBytes(&tile, length: MemoryLayout<SIMD2<UInt32>>.stride, index: 1)
        encoder.setBuffer(directoryBuffer, offset: 0, index: 2)
        encoder.setBuffer(terrainBuffer, offset: 0, index: 3)
        encoder.setBuffer(disabledModels, offset: 0, index: 4)
    } else {
        let inputs = [oddReceivers, oddOutput, offscreenAtlas, offscreenAtlas, oddDistance, oddScreen,
                      oddScene, oddDepth, skins]
        for (index, input) in inputs.enumerated() { encoder.setTexture(input, index: index) }
        for (index, buffer) in [missCount, misses, directoryBuffer, terrainBuffer, missCount].enumerated() {
            encoder.setBuffer(buffer, offset: 0, index: index + 1)
        }
        encoder.setBytes(&compactMetrics, length: MemoryLayout<UInt32>.stride, index: 6)
        encoder.setBuffer(disabledModels, offset: 0, index: 8)
    }
    for index in 9...11 { encoder.setTexture(modelShadow, index: index) }
    encoder.setSamplerState(geometrySampler, index: 0)
    encoder.setSamplerState(compareSampler, index: 1)
    params.withUnsafeBytes { encoder.setBytes($0.baseAddress!, length: $0.count, index: 0) }
    skyEnvironment.withUnsafeBytes { encoder.setBytes($0.baseAddress!, length: $0.count, index: 9) }
    let tileSize = MTLSize(width: 8, height: 8, depth: 1)
    encoder.dispatchThreadgroups(one, threadsPerThreadgroup: direct ? tileSize : one)
    encoder.endEncoding()
    commands.commit()
    commands.waitUntilCompleted()
    try require(commands.status == .completed, String(describing: commands.error))

    var hit = SIMD4<Float16>.zero
    let probe = MTLRegionMake2D(oddWidth / 2, oddHeight / 2, 1, 1)
    oddOutput.getBytes(&hit, bytesPerRow: MemoryLayout<SIMD4<Float16>>.stride, from: probe, mipmapLevel: 0)
    var marker: Float16 = 0
    oddDistance.getBytes(&marker, bytesPerRow: MemoryLayout<Float16>.stride, from: probe, mipmapLevel: 0)
    try require(abs(Float(marker) - expectedHandoff) < 0.001,
                "Unexpected water handoff for kind \(kind), range \(signedRange), shift \(fieldShift): \(marker)")
    return hit
}

let offscreenIce = try traceWorld()
try require(offscreenIce == SIMD4<Float16>(1, 0, 0, 1),
            "Packed ice did not reflect the red terrain behind the camera: \(offscreenIce)")
let occludedIce = try traceWorld(contactDepth: -3.96)
try require(occludedIce == SIMD4<Float16>(0, 0, 0, 1),
            "Packed-ice ray skipped its near-contact occluder: \(occludedIce)")
print("Opaque ice reflects terrain behind the camera and honors near-contact occlusion")

for kind in 1...7 {
    let direct = try traceWorld(kind: kind, target: 36, signedRange: -64)
    let outside = try traceWorld(kind: kind, target: 36, signedRange: -32)
    let fading = try traceWorld(kind: kind, target: 24, signedRange: -32)
    try require(direct == offscreenIce && outside == .zero && abs(Float(fading.w) - 0.5) < 0.02,
                "Geometry ray range or receiver admission failed for kind \(kind): \(direct), \(outside), \(fading)")
}
let shortHybrid = try traceWorld(target: 68, signedRange: 64)
let fullHybrid = try traceWorld(target: 68, signedRange: 96)
try require(shortHybrid == .zero && fullHybrid == offscreenIce, "Hybrid world ray did not obey its range")
// Rebase the same page and eye by a full section. The reflected object's
// camera-relative position is unchanged, even within the transition.
for shift: Float in [0, 16] {
    let near = try traceWorld(kind: 1, target: 16, signedRange: 96, fieldShift: shift, onScreen: true)
    let middle = try traceWorld(kind: 1, target: Float(handoffMid) / 8, signedRange: 96,
                                fieldShift: shift, onScreen: true, expectedHandoff: handoffWeights[handoffMid].x)
    let far = try traceWorld(kind: 1, target: 68, signedRange: 96, fieldShift: shift, onScreen: true, expectedHandoff: 1)
    let behind = try traceWorld(kind: 1, target: 68, signedRange: 96, fieldShift: shift)
    let geometry = try traceWorld(kind: 1, target: 68, signedRange: -96, fieldShift: shift, onScreen: true)
    try require([near, middle, far, behind, geometry].allSatisfy { $0 == offscreenIce },
                "Directory scroll changed the world hit at shift \(shift): \(near), \(middle), \(far), \(geometry)")
}
print("Water handoff follows the eye across section scrolls and preserves geometry on screen misses")
print("Geometry-only traces all seven receiver kinds and shares the Hybrid range and fade")

// Consecutive rows on ice reflecting a sloped wall behind a foreground band must not stripe.
let iceRowsKernel = try pipeline("test_ice_screen_rows")
let iceSlopeDepth = rows.map { row -> Float in
    if row < 71 { return 0.05 / 10.0 }
    return 0.05 / 40.0 + Float(row - 75) * 0.000018
}
let iceSlopeColor = rows.map { $0 < 71 ? red : green }
_ = try traceScene(iceSlopeDepth, iceSlopeColor)
let iceRowResults = device.makeBuffer(length: 6 * MemoryLayout<SIMD4<Float>>.stride, options: .storageModeShared)!
let iceCommands = queue.makeCommandBuffer()!
let iceEncoder = iceCommands.makeComputeCommandEncoder()!
iceEncoder.setComputePipelineState(iceRowsKernel)
iceEncoder.setTexture(noFog, index: 3)
iceEncoder.setTexture(depth, index: 0)
iceEncoder.setTexture(pyramid, index: 1)
iceEncoder.setTexture(scene, index: 2)
view.withUnsafeBytes { iceEncoder.setBytes($0.baseAddress!, length: $0.count, index: 0) }
iceEncoder.setBuffer(iceRowResults, offset: 0, index: 1)
inactiveLodProjection.withUnsafeBytes { iceEncoder.setBytes($0.baseAddress!, length: $0.count, index: 2) }
let oneThread = MTLSize(width: 1, height: 1, depth: 1)
iceEncoder.dispatchThreads(oneThread, threadsPerThreadgroup: oneThread)
iceEncoder.endEncoding()
iceCommands.commit()
iceCommands.waitUntilCompleted()
try require(iceCommands.status == .completed, String(describing: iceCommands.error))
let rowHits = Array(UnsafeBufferPointer(
    start: iceRowResults.contents().assumingMemoryBound(to: SIMD4<Float>.self), count: 6))
try require(rowHits.allSatisfy { $0.w > 0.7 && $0.y > 0.55 && $0.x < 0.14 },
            "Ice SSR dropped or striped consecutive rows: \(rowHits)")
print("Ice SSR traces consecutive sloped-wall rows smoothly without striping")
