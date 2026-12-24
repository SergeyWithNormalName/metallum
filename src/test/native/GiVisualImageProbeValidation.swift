import Darwin
import Foundation
import Metal

private enum Failure: Error, CustomStringConvertible {
    case message(String)
    var description: String { switch self { case .message(let value): return value } }
}

private func require(_ condition: @autoclosure () -> Bool, _ detail: String) throws {
    if !condition() { throw Failure.message(detail) }
}

private typealias CopyFunction = @convention(c) (
    UnsafeMutableRawPointer?, UnsafeMutableRawPointer?, UnsafeMutableRawPointer?,
    UnsafeMutableRawPointer?, UInt64, UInt64, UInt64, UInt64, UInt64
) -> Int32
private typealias CommitFunction = @convention(c) (
    UnsafeMutableRawPointer?, UnsafeMutableRawPointer?
) -> Void

private func pointer(_ object: AnyObject) -> UnsafeMutableRawPointer {
    Unmanaged.passUnretained(object).toOpaque()
}

private final class Harness {
    private let device: MTLDevice
    private let queue: MTLCommandQueue
    private let copy: CopyFunction
    private let commit: CommitFunction
    private let library: UnsafeMutableRawPointer
    private let source: MTLTexture
    private let upload: MTLBuffer
    private let destination: MTLBuffer
    private let sentinel: UInt8 = 0xcd
    private let stagingBytes = 131_328
    private let statusOffset = 131_072
    // Independent binary16 patterns: negative, HDR >1, zero, subnormal, alpha and finite max.
    private let values: [UInt16] = [
        0xb800, 0x4000, 0x3400, 0x3c00,
        0x3800, 0x0000, 0x7bff, 0x3800,
        0x0001, 0x8000, 0x4200, 0x3c00,
        0x3c00, 0x3555, 0x3000, 0x3c00
    ]

    init(path: String) throws {
        guard let library = dlopen(path, RTLD_NOW | RTLD_LOCAL) else {
            throw Failure.message("dlopen failed: \(dlerror().map { String(cString: $0) } ?? "unknown")")
        }
        guard let copySymbol = dlsym(library, "metallum_gi_visual_image_copy_v1"),
              let commitSymbol = dlsym(library, "metallum_MTLCommandBuffer_commitWithSignal") else {
            dlclose(library)
            throw Failure.message("Raw image copy/commit symbol missing")
        }
        self.library = library
        self.copy = unsafeBitCast(copySymbol, to: CopyFunction.self)
        self.commit = unsafeBitCast(commitSymbol, to: CommitFunction.self)
        guard let device = MTLCreateSystemDefaultDevice(), let queue = device.makeCommandQueue() else {
            throw Failure.message("Metal device/queue unavailable")
        }
        self.device = device; self.queue = queue
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: .rgba16Float, width: 2, height: 2, mipmapped: false)
        descriptor.storageMode = .private
        descriptor.usage = [.shaderRead, .renderTarget]
        guard let source = device.makeTexture(descriptor: descriptor),
              let upload = device.makeBuffer(length: 512, options: .storageModeShared),
              let destination = device.makeBuffer(length: stagingBytes, options: .storageModeShared) else {
            throw Failure.message("Fixed validation resources unavailable")
        }
        self.source = source; self.upload = upload; self.destination = destination
        memset(upload.contents(), 0, upload.length)
        for row in 0..<2 { for component in 0..<8 {
            upload.contents().storeBytes(of: values[row * 8 + component].littleEndian,
                                        toByteOffset: row * 256 + component * 2, as: UInt16.self)
        } }
        print("Metal device: \(device.name)")
    }

    deinit { dlclose(library) }

    private func encoder() throws -> (MTLCommandBuffer, MTLBlitCommandEncoder) {
        guard let command = queue.makeCommandBuffer(), let blit = command.makeBlitCommandEncoder() else {
            throw Failure.message("Validation command/blit creation failed")
        }
        return (command, blit)
    }

    private func invoke(
        command: MTLCommandBuffer, blit: MTLBlitCommandEncoder,
        source: AnyObject? = nil, destination: MTLBuffer? = nil,
        x: UInt64 = 0, y: UInt64 = 0, width: UInt64 = 2, height: UInt64 = 2,
        rowBytes: UInt64 = 256
    ) -> Int32 {
        copy(pointer(command as AnyObject), pointer(blit as AnyObject),
             pointer(source ?? self.source as AnyObject),
             pointer((destination ?? self.destination) as AnyObject), x, y, width, height, rowBytes)
    }

    func rejectContracts() throws {
        let (command, blit) = try encoder()
        defer { blit.endEncoding() }
        memset(destination.contents(), Int32(sentinel), destination.length)
        func rejected(_ status: Int32, _ name: String) throws {
            try require(status == -1, "\(name): invalid request returned \(status)")
            try require(destination.contents().load(fromByteOffset: statusOffset, as: UInt32.self)
                            == 0xcdcdcdcd, "\(name): rejected request mutated completion state")
        }
        unsetenv("METALLUM_BENCHMARK")
        setenv("METALLUM_GI_VISUAL_IMAGE_PROBE", "1", 1)
        try rejected(invoke(command: command, blit: blit), "missing benchmark flag")
        setenv("METALLUM_BENCHMARK", "1", 1)
        unsetenv("METALLUM_GI_VISUAL_IMAGE_PROBE")
        try rejected(invoke(command: command, blit: blit), "missing image probe flag")
        setenv("METALLUM_GI_VISUAL_IMAGE_PROBE", "1", 1)
        try rejected(copy(nil, nil, nil, nil, 0, 0, 2, 2, 256), "nil handles")
        try rejected(invoke(command: command, blit: blit, source: upload as AnyObject), "wrong handle type")
        try rejected(invoke(command: command, blit: blit, x: 1), "crop outside source")
        try rejected(invoke(command: command, blit: blit, x: UInt64.max), "overflowing crop origin")
        try rejected(invoke(command: command, blit: blit, width: 0), "empty crop")
        try rejected(invoke(command: command, blit: blit, width: 129), "width beyond fixed capacity")
        try rejected(invoke(command: command, blit: blit, rowBytes: 16), "unaligned row")
        try rejected(invoke(command: command, blit: blit, rowBytes: 1280), "row beyond fixed capacity")
        guard let short = device.makeBuffer(length: 512, options: .storageModeShared),
              let privateBuffer = device.makeBuffer(length: stagingBytes, options: .storageModePrivate) else {
            throw Failure.message("Negative-case buffer creation failed")
        }
        try rejected(invoke(command: command, blit: blit, destination: short), "missing status tail capacity")
        try rejected(invoke(command: command, blit: blit, destination: privateBuffer), "non-shared destination")
        let wrong = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: .rgba8Unorm, width: 2, height: 2, mipmapped: false)
        guard let wrongTexture = device.makeTexture(descriptor: wrong) else {
            throw Failure.message("Wrong-format texture creation failed")
        }
        try rejected(invoke(command: command, blit: blit, source: wrongTexture as AnyObject), "actual native non-FP16 format")
        let otherDevices = MTLCopyAllDevices().filter { $0.registryID != device.registryID }
        if let otherDevice = otherDevices.first,
           let otherBuffer = otherDevice.makeBuffer(length: stagingBytes, options: .storageModeShared) {
            try rejected(invoke(command: command, blit: blit, destination: otherBuffer), "wrong device")
        } else { print("SKIP wrong-device case: only one Metal device") }
        print("PASS diagnostic isolation, checked handle types, format, bounds, alignment and shared capacity")
    }

    func roundtripAndOrdering(iterations: Int) throws {
        setenv("METALLUM_BENCHMARK", "1", 1)
        setenv("METALLUM_GI_VISUAL_IMAGE_PROBE", "1", 1)
        for iteration in 0..<iterations {
            let (command, blit) = try encoder()
            memset(destination.contents(), Int32(sentinel), destination.length)
            blit.copy(from: upload, sourceOffset: 0, sourceBytesPerRow: 256, sourceBytesPerImage: 512,
                      sourceSize: MTLSize(width: 2, height: 2, depth: 1),
                      to: source, destinationSlice: 0, destinationLevel: 0,
                      destinationOrigin: MTLOrigin(x: 0, y: 0, z: 0))
            let status = invoke(command: command, blit: blit)
            try require(status == 1, "Valid 2x2 copy rejected: \(status)")
            try require(destination.contents().load(fromByteOffset: statusOffset, as: Int32.self) == 0,
                        "Success published before GPU submission")
            blit.endEncoding()
            let semaphore = DispatchSemaphore(value: 0)
            commit(pointer(command as AnyObject), pointer(semaphore as AnyObject))
            try require(semaphore.wait(timeout: .now() + 5) == .success, "Completion timeout")
            // Deliberately inspect before waitUntilCompleted: this is the game's signal boundary.
            let tailAtSignal = destination.contents().load(fromByteOffset: statusOffset, as: Int32.self)
            command.waitUntilCompleted() // validation-only cleanup; never production readback
            try require(command.status == .completed, "GPU failed: \(String(describing: command.error))")
            try require(tailAtSignal == 1,
                        "Probe status was \(tailAtSignal) at generic semaphore boundary, iteration \(iteration)")
            for row in 0..<2 { for component in 0..<8 {
                let actual = destination.contents().load(fromByteOffset: row * 256 + component * 2,
                                                         as: UInt16.self).littleEndian
                try require(actual == values[row * 8 + component],
                            "Raw FP16 changed: row=\(row) channel=\(component) expected=\(values[row * 8 + component]) actual=\(actual)")
            } }
        }
        print("PASS \(iterations) exact private RGBA16F GPU roundtrips, HDR/negative/subnormal bits and semaphore completion ordering")

        let (command, blit) = try encoder()
        memset(destination.contents(), Int32(sentinel), destination.length)
        try require(invoke(command: command, blit: blit, x: 1, y: 1, width: 1, height: 1) == 1,
                    "Valid offset crop rejected")
        blit.endEncoding(); command.commit(); command.waitUntilCompleted()
        try require(command.status == .completed, "Offset crop GPU failed")
        for component in 0..<4 {
            let actual = destination.contents().load(fromByteOffset: component * 2, as: UInt16.self).littleEndian
            try require(actual == values[12 + component], "Offset crop selected wrong pixel")
        }
        print("PASS offset 1x1 crop selects exact requested source pixel")
    }
}

@main private enum Main {
    static func main() {
        do {
            try require(CommandLine.arguments.count >= 2,
                        "Usage: GiVisualImageProbeValidation <libmetallum.dylib> [iterations=64]")
            let iterations = CommandLine.arguments.count > 2 ? Int(CommandLine.arguments[2]) ?? 0 : 64
            try require(iterations > 0 && iterations <= 1024, "Invalid bounded iteration count")
            let harness = try Harness(path: CommandLine.arguments[1])
            try harness.rejectContracts()
            try harness.roundtripAndOrdering(iterations: iterations)
            print("GI raw HDR image GPU validation PASSED")
        } catch {
            fputs("GI raw HDR image GPU validation FAILED: \(error)\n", stderr)
            exit(EXIT_FAILURE)
        }
    }
}
