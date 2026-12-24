import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

struct MetallumCpuWaitWindowKey: Hashable {
    let generation: UInt64
    let reportIndex: Int
}

struct MetallumCpuWaitToken {
    let windowKey: MetallumCpuWaitWindowKey
}

final class MetallumCpuWaitAccumulator {
    var nanoseconds = Array(repeating: 0.0, count: MetallumCpuWaitKind.allCases.count)
    var maximumNanoseconds = Array(repeating: 0.0, count: MetallumCpuWaitKind.allCases.count)
    var counts = Array(repeating: 0, count: MetallumCpuWaitKind.allCases.count)

    func record(_ kind: MetallumCpuWaitKind, nanoseconds value: UInt64) {
        let value = Double(value)
        nanoseconds[kind.rawValue] += value
        maximumNanoseconds[kind.rawValue] = max(maximumNanoseconds[kind.rawValue], value)
        counts[kind.rawValue] += 1
    }
}

enum MetallumWorkloadEncoderKind {
    case render
    case compute
    case blit
}

enum MetallumWorkloadCopyKind {
    case sharedToPrivate
    case gpuToCpu
    case gpuInternal
    case unclassified
}

final class MetallumWorkloadAccumulator {
    var commandBuffers = 0
    var renderEncoders = 0
    var computeEncoders = 0
    var blitEncoders = 0
    var passBoundaries = 0

    // Direct CPU writes happen outside the four native blit wrappers. Java
    // reports only writes it actually performs; never infer them from shared
    // allocations because an allocation is not itself a write.
    var cpuToSharedBytes = 0
    var cpuToSharedCommands = 0
    var sharedToPrivateBytes = 0
    var sharedToPrivateCommands = 0
    var gpuToCpuBytes = 0
    var gpuToCpuCommands = 0
    var gpuInternalBytes = 0
    var gpuInternalCommands = 0
    var unclassifiedBytes = 0
    var unclassifiedCommands = 0
    var byteCountUnknownCommands = 0
    var directWriteObserved = false

    var bufferAllocationCount = 0
    var bufferAllocationBytes = 0
    var textureAllocationCount = 0
    var textureAllocationBytes = 0

    var cpuTransientRequestedHighWaterBytes = 0
    var cpuTransientReservedHighWaterBytes = 0
    var gpuSharedTransientRequestedHighWaterBytes = 0
    var gpuSharedTransientReservedHighWaterBytes = 0
    var cpuRenderSubmissionNanoseconds: [UInt64] = []

    func recordEncoder(_ kind: MetallumWorkloadEncoderKind) {
        switch kind {
        case .render:
            renderEncoders += 1
        case .compute:
            computeEncoders += 1
        case .blit:
            blitEncoders += 1
        }
        // A workload pass boundary is defined as one successful encoder
        // start, so it is exactly render + compute + blit for every report.
        passBoundaries += 1
    }

    func recordCopy(_ kind: MetallumWorkloadCopyKind, bytes: Int?) {
        switch kind {
        case .sharedToPrivate:
            sharedToPrivateCommands += 1
            if let bytes {
                sharedToPrivateBytes += bytes
            }
        case .gpuToCpu:
            gpuToCpuCommands += 1
            if let bytes {
                gpuToCpuBytes += bytes
            }
        case .gpuInternal:
            gpuInternalCommands += 1
            if let bytes {
                gpuInternalBytes += bytes
            }
        case .unclassified:
            unclassifiedCommands += 1
            if let bytes {
                unclassifiedBytes += bytes
            }
        }
        if bytes == nil {
            byteCountUnknownCommands += 1
        }
    }

    var report: [String: Any] {
        [
            "command_buffers": commandBuffers,
            "encoders": [
                "render": renderEncoders,
                "compute": computeEncoders,
                "blit": blitEncoders,
                "pass_boundaries": passBoundaries
            ],
            "copy_bytes": [
                "cpu_to_shared": cpuToSharedBytes,
                "shared_to_private": sharedToPrivateBytes,
                "gpu_to_cpu": gpuToCpuBytes,
                "gpu_internal": gpuInternalBytes,
                "unclassified": unclassifiedBytes,
                "cpu_to_shared_commands": cpuToSharedCommands,
                "shared_to_private_commands": sharedToPrivateCommands,
                "gpu_to_cpu_commands": gpuToCpuCommands,
                "gpu_internal_commands": gpuInternalCommands,
                "unclassified_commands": unclassifiedCommands,
                "byte_count_unknown_commands": byteCountUnknownCommands,
                "direct_write_observed": directWriteObserved
            ],
            "resource_allocations": [
                "buffers": [
                    "count": bufferAllocationCount,
                    "bytes": bufferAllocationBytes
                ],
                "textures": [
                    "count": textureAllocationCount,
                    "bytes": textureAllocationBytes
                ]
            ],
            "transient_memory": [
                "cpu": [
                    "requested_high_water_bytes": cpuTransientRequestedHighWaterBytes,
                    "reserved_high_water_bytes": cpuTransientReservedHighWaterBytes
                ],
                "gpu_shared": [
                    "requested_high_water_bytes": gpuSharedTransientRequestedHighWaterBytes,
                    "reserved_high_water_bytes": gpuSharedTransientReservedHighWaterBytes
                ]
            ]
        ]
    }
}
