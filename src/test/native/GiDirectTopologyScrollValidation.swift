import Foundation
import Metal

private let edge = 32
private let cellCount = edge * edge * edge

private struct ResetParams {
    let originCellAndChildWords: SIMD4<Int32>
    let deltaCellsAndPreserve: SIMD4<Int32>
}

private struct ValidationFailure: Error, CustomStringConvertible {
    let description: String
}

private func initialWord(at offset: Int) -> UInt32 {
    // Distinct nonzero values detect clearing or moving either the state or a child word.
    UInt32(offset + 1)
}

private func physicalIndex(x: Int, y: Int, z: Int) -> Int {
    func wrap(_ cell: Int) -> Int {
        let remainder = cell % edge
        return remainder < 0 ? remainder + edge : remainder
    }
    return (wrap(z) * edge + wrap(y)) * edge + wrap(x)
}

private func validateReset(
    device: MTLDevice,
    queue: MTLCommandQueue,
    pipeline: MTLComputePipelineState,
    childWords: Int,
    previousOrigin: SIMD3<Int32>,
    delta: SIMD3<Int32>,
    preserveOverlap: Bool
) throws {
    let cellStride = childWords + 1
    let wordCount = cellCount * cellStride
    guard let topology = device.makeBuffer(
        length: wordCount * MemoryLayout<UInt32>.stride,
        options: .storageModeShared
    ), let command = queue.makeCommandBuffer(),
       let encoder = command.makeComputeCommandEncoder() else {
        throw ValidationFailure(description: "Could not create G3 topology reset resources")
    }
    let words = topology.contents().bindMemory(to: UInt32.self, capacity: wordCount)
    for offset in 0..<wordCount {
        words[offset] = initialWord(at: offset)
    }

    let origin = previousOrigin &+ delta
    var params = ResetParams(
        originCellAndChildWords: SIMD4(origin.x, origin.y, origin.z, Int32(childWords)),
        deltaCellsAndPreserve: SIMD4(delta.x, delta.y, delta.z, preserveOverlap ? 1 : 0)
    )
    encoder.setComputePipelineState(pipeline)
    encoder.setBuffer(topology, offset: 0, index: 0)
    encoder.setBytes(&params, length: MemoryLayout<ResetParams>.stride, index: 1)
    encoder.dispatchThreads(
        MTLSize(width: cellCount, height: 1, depth: 1),
        threadsPerThreadgroup: MTLSize(width: pipeline.threadExecutionWidth, height: 1, depth: 1)
    )
    encoder.endEncoding()
    command.commit()
    command.waitUntilCompleted()
    guard command.status == .completed else {
        throw ValidationFailure(description: "G3 topology reset failed: \(String(describing: command.error))")
    }

    let previousMin = SIMD3<Int>(Int(previousOrigin.x), Int(previousOrigin.y), Int(previousOrigin.z))
    let previousMax = previousMin &+ SIMD3<Int>(repeating: edge)
    for z in Int(origin.z)..<(Int(origin.z) + edge) {
        for y in Int(origin.y)..<(Int(origin.y) + edge) {
            for x in Int(origin.x)..<(Int(origin.x) + edge) {
                let retained = preserveOverlap
                    && (previousMin.x..<previousMax.x).contains(x)
                    && (previousMin.y..<previousMax.y).contains(y)
                    && (previousMin.z..<previousMax.z).contains(z)
                let offset = physicalIndex(x: x, y: y, z: z) * cellStride
                for word in offset..<(offset + cellStride) {
                    let expected = retained ? initialWord(at: word) : 0
                    guard words[word] == expected else {
                        throw ValidationFailure(description:
                            "G3 topology mismatch with \(childWords) child words, delta \(delta),"
                            + " preserve \(preserveOverlap), cell (\(x), \(y), \(z)),"
                            + " word \(word - offset): expected \(expected), got \(words[word])")
                    }
                }
            }
        }
    }
}

@main
private struct GiDirectTopologyScrollValidation {
    static func main() throws {
        guard CommandLine.arguments.count == 2,
              let device = MTLCreateSystemDefaultDevice(),
              let queue = device.makeCommandQueue() else {
            throw ValidationFailure(description: "Expected a Metal device and a metallib path")
        }
        let path = URL(fileURLWithPath: CommandLine.arguments[1])
        let library = try device.makeLibrary(URL: path)
        guard let function = library.makeFunction(name: "metallum_gi_direct_topology_reset_v1") else {
            throw ValidationFailure(description: "G3 topology reset kernel is missing")
        }
        let pipeline = try device.makeComputePipelineState(function: function)
        for childWords in [2, 16] {
            for delta in [SIMD3<Int32>(8, 0, 0), SIMD3<Int32>(-8, 16, -24), .zero] {
                try validateReset(device: device, queue: queue, pipeline: pipeline,
                    childWords: childWords, previousOrigin: SIMD3(-40, 24, -56),
                    delta: delta, preserveOverlap: true)
            }
            try validateReset(device: device, queue: queue, pipeline: pipeline,
                childWords: childWords, previousOrigin: SIMD3(-40, 24, -56),
                delta: SIMD3(8, -8, 16), preserveOverlap: false)
        }
        print("G3 topology reset preserved overlap and cleared exposed records in C1 and C2")
    }
}
