// CPU-only tests; scripts/run_temporal_raster_math_validation.py prepends the
// production helper extracted from MetallumNative.swift. No Metal imports/work.
import Foundation
import simd

let extent = SIMD2<Float>(1512, 949)
let p = simd_float4x4(columns: (
    SIMD4<Float>(1, 0, 0, 0), SIMD4<Float>(0, 1, 0, 0),
    SIMD4<Float>(0, 0, 0, -1), SIMD4<Float>(0, 0, 0.05, 0)
))
func translation(_ x: Float, _ y: Float, _ z: Float = 0) -> simd_float4x4 {
    var result = matrix_identity_float4x4
    result.columns.3 = SIMD4(x, y, z, 1)
    return result
}
func rotationZ(_ radians: Float) -> simd_float4x4 {
    let c = cos(radians), s = sin(radians)
    return simd_float4x4(columns: (
        SIMD4(c, s, 0, 0), SIMD4(-s, c, 0, 0),
        SIMD4(0, 0, 1, 0), SIMD4(0, 0, 0, 1)
    ))
}
func jittered(_ b: simd_float4x4, _ jitter: SIMD2<Float>) -> simd_float4x4 {
    var pj = p
    pj.columns.2.x += 2 * jitter.x / extent.x
    pj.columns.2.y -= 2 * jitter.y / extent.y
    return pj * b
}
func ndc(_ clip: SIMD4<Float>) -> SIMD2<Float> { SIMD2(clip.x, clip.y) / clip.w }
func flipY(_ v: SIMD2<Float>) -> SIMD2<Float> { SIMD2(v.x, -v.y) }
func pixels(_ delta: SIMD2<Float>) -> SIMD2<Float> {
    SIMD2(delta.x * extent.x * 0.5, -delta.y * extent.y * 0.5)
}
func matrixError(_ a: simd_float4x4, _ b: simd_float4x4) -> Float {
    (0..<4).map { simd_length(a[$0] - b[$0]) }.max()!
}
let identity = matrix_identity_float4x4
var caseCount = 0
func probe(
    _ label: String,
    previousB: simd_float4x4 = matrix_identity_float4x4,
    currentB: simd_float4x4 = matrix_identity_float4x4,
    previousView: simd_float4x4 = matrix_identity_float4x4,
    currentView: simd_float4x4 = matrix_identity_float4x4,
    cameraDelta: SIMD3<Float> = .zero,
    previousJitter: SIMD2<Float> = SIMD2(-0.4, 0.3),
    currentJitter: SIMD2<Float> = SIMD2(0.25, -0.125),
    expectStationary: Bool = false
) {
    let previousProjection = jittered(previousB, previousJitter)
    let currentProjection = jittered(currentB, currentJitter)
    let restored = metallumTemporalUnjitteredRasterProjection(
        previousProjection, jitter: previousJitter, renderExtent: extent
    )
    precondition(matrixError(restored, p * previousB) < 0.000001, "\(label): previous P*B not restored")
    for distance: Float in [0.5, 3, 10, 100] {
        let relative = SIMD4<Float>(0.2, -0.1, -distance, 1)
        let clip = currentProjection * currentView * relative
        let raster = flipY(ndc(clip))
        let unjittered = raster + SIMD2(2 * currentJitter.x / extent.x, 2 * currentJitter.y / extent.y)
        // Mirror production depth reconstruction and camera-relative reprojection.
        let localH = currentProjection.inverse * SIMD4(raster.x, -raster.y, clip.z / clip.w, 1)
        let world = currentView.inverse * (localH / localH.w)
        let previousRelative = world + SIMD4(cameraDelta.x, cameraDelta.y, cameraDelta.z, 0)
        let actual = pixels(flipY(ndc(restored * previousView * previousRelative)) - unjittered)
        // Oracle uses complete, unjittered raster transforms of the known point.
        let previousPoint = relative + SIMD4(cameraDelta.x, cameraDelta.y, cameraDelta.z, 0)
        let oracle = pixels(flipY(ndc(p * previousB * previousView * previousPoint))
            - flipY(ndc(p * currentB * currentView * relative)))
        precondition(simd_length(actual - oracle) < 0.002, "\(label): motion differs from raster oracle: \(actual) vs \(oracle)")
        if expectStationary { precondition(simd_length(actual) < 0.002, "\(label): nonzero stationary motion") }
        caseCount += 1
    }
    print("PASS \(label)")
}
func halton(_ index: Int, _ base: Int) -> Float {
    var i = index, factor: Float = 1, value: Float = 0
    while i > 0 { factor /= Float(base); value += factor * Float(i % base); i /= base }
    return value - 0.5
}
for phase in 1...32 {
    let previous = phase == 1 ? 32 : phase - 1
    probe("Halton phase \(phase)", previousJitter: SIMD2(halton(previous, 2), halton(previous, 3)),
          currentJitter: SIMD2(halton(phase, 2), halton(phase, 3)), expectStationary: true)
}
probe("static camera, alternating jitter", expectStationary: true)
probe("camera translation", cameraDelta: SIMD3(0.03, -0.02, 0.01))
probe("camera rotation", currentView: rotationZ(0.02))
let bob = translation(0.1, 0.05) * rotationZ(0.03)
probe("constant bob, alternating jitter", previousB: bob, currentB: bob, expectStationary: true)
probe("changing bob", previousB: bob, currentB: translation(0.12, 0.06) * rotationZ(0.04))
var portal = identity
portal.columns.0.x = 0.96
portal.columns.1.y = 1.05
probe("portal scale and rotation", previousB: portal * rotationZ(0.01), currentB: portal * rotationZ(0.03))
probe("bob plus camera translation and rotation", previousB: bob, currentB: translation(0.12, 0.06), currentView: rotationZ(0.02), cameraDelta: SIMD3(0.03, -0.02, 0))
probe("zero jitter, constant bob", previousB: bob, currentB: bob, previousJitter: .zero, currentJitter: .zero, expectStationary: true)
print("PASS \(caseCount) depth/motion comparisons using extracted production helper; CPU proof only")
