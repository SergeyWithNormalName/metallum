import Darwin
import Foundation
import Metal

private enum ValidationFailure: Error, CustomStringConvertible {
    case message(String)

    var description: String {
        switch self {
        case let .message(message): return message
        }
    }
}

private typealias NativeApplyFunction = @convention(c) (
    UnsafeMutableRawPointer?,
    UnsafeRawPointer?,
    UInt64
) -> Int32

private typealias NativeCreateBuffer = @convention(c) (
    UnsafeMutableRawPointer?,
    Int,
    UInt
) -> UnsafeMutableRawPointer?

private typealias CreateTextureView = @convention(c) (
    UnsafeMutableRawPointer?, UInt64, UInt64
) -> UnsafeMutableRawPointer?
private typealias CreateTexture2D = @convention(c) (
    UnsafeMutableRawPointer?, UInt, UInt64, UInt64, UInt64, UInt64, UInt64, UInt, UInt, Int32, UnsafePointer<CChar>?
) -> UnsafeMutableRawPointer?
private typealias CreateBufferTextureView = @convention(c) (
    UnsafeMutableRawPointer?, UInt, UInt64, UInt64, UInt64, UInt64
) -> UnsafeMutableRawPointer?
private typealias CreateSampler = @convention(c) (
    UnsafeRawPointer?, UInt, UInt, UInt, UInt, UInt, UInt, Int32, Double, Double
) -> UnsafeMutableRawPointer?

private typealias NativeReleaseObject = @convention(c) (
    UnsafeMutableRawPointer?
) -> Void

private typealias BeginArchive = @convention(c) (
    UnsafeMutableRawPointer, UnsafePointer<CChar>, UnsafePointer<CChar>
) -> Void
private typealias EndArchive = @convention(c) (UnsafeMutableRawPointer) -> Void
private typealias MakePipeline = @convention(c) (
    UnsafeMutableRawPointer, UnsafeMutableRawPointer
) -> UnsafeMutableRawPointer?

private typealias NativeBufferHandleIsLive = @convention(c) (
    UnsafeMutableRawPointer?
) -> Int32

private typealias NativeIndexedFan = @convention(c) (
    UnsafeMutableRawPointer?, UnsafeMutableRawPointer?, UnsafeMutableRawPointer?,
    Int, Int, Int, Int, Int, Int, Int
) -> Void

private typealias NativeIndirect = @convention(c) (
    UnsafeMutableRawPointer?, UInt, UnsafeMutableRawPointer?, UInt64, Int, UInt64
) -> Void

private typealias NativeIndexedIndirect = @convention(c) (
    UnsafeMutableRawPointer?, UInt, UInt, UnsafeMutableRawPointer?, UnsafeMutableRawPointer?, UInt64, Int, UInt64
) -> Void

private let headerBytes = 32
private let recordBytes = 48

private func require(_ condition: @autoclosure () -> Bool, _ message: String) throws {
    guard condition() else { throw ValidationFailure.message(message) }
}

private func writeUInt32(_ value: UInt32, at offset: Int, into bytes: inout [UInt8]) {
    var native = value.littleEndian
    withUnsafeBytes(of: &native) { bytes.replaceSubrange(offset..<(offset + 4), with: $0) }
}

private func writeUInt64(_ value: UInt64, at offset: Int, into bytes: inout [UInt8]) {
    var native = value.littleEndian
    withUnsafeBytes(of: &native) { bytes.replaceSubrange(offset..<(offset + 8), with: $0) }
}

private func objectAddress(_ object: AnyObject) -> UInt64 {
    UInt64(UInt(bitPattern: Unmanaged.passUnretained(object).toOpaque()))
}

private func writeRecord(
    type: UInt32,
    stage: UInt32,
    index: UInt32,
    primary: UInt64,
    secondary: UInt64 = 0,
    offset: UInt64 = 0,
    length: UInt64 = 0,
    recordIndex: Int,
    into bytes: inout [UInt8]
) {
    let record = headerBytes + recordIndex * recordBytes
    writeUInt32(type, at: record, into: &bytes)
    writeUInt32(stage, at: record + 4, into: &bytes)
    writeUInt32(index, at: record + 8, into: &bytes)
    writeUInt32(0, at: record + 12, into: &bytes)
    writeUInt64(primary, at: record + 16, into: &bytes)
    writeUInt64(secondary, at: record + 24, into: &bytes)
    writeUInt64(offset, at: record + 32, into: &bytes)
    writeUInt64(length, at: record + 40, into: &bytes)
}

private func validPacket(buffer: MTLBuffer, texture: MTLTexture, sampler: MTLSamplerState) -> [UInt8] {
    let count = 3
    var bytes = [UInt8](repeating: 0, count: headerBytes + count * recordBytes)
    writeUInt32(1, at: 0, into: &bytes)
    writeUInt32(UInt32(bytes.count), at: 4, into: &bytes)
    writeUInt64(7, at: 8, into: &bytes)
    writeUInt32(UInt32(count), at: 16, into: &bytes)
    writeUInt32(UInt32(recordBytes), at: 20, into: &bytes)
    writeUInt32(64, at: 24, into: &bytes)
    writeUInt32(0, at: 28, into: &bytes)
    writeRecord(
        type: 1, stage: 1, index: 0,
        primary: objectAddress(buffer), offset: 16, length: 16,
        recordIndex: 0, into: &bytes
    )
    writeRecord(
        type: 2, stage: 2, index: 1,
        primary: objectAddress(texture), secondary: objectAddress(sampler),
        recordIndex: 1, into: &bytes
    )
    writeRecord(
        type: 3, stage: 3, index: 2,
        primary: objectAddress(texture),
        recordIndex: 2, into: &bytes
    )
    return bytes
}

private func apply(
    _ function: NativeApplyFunction,
    encoder: MTLRenderCommandEncoder?,
    bytes: [UInt8]
) -> Int32 {
    let encoderPointer = encoder.map { Unmanaged.passUnretained($0 as AnyObject).toOpaque() }
    return bytes.withUnsafeBytes { raw in
        function(encoderPointer, raw.baseAddress, UInt64(raw.count))
    }
}

// Reproduce a resource reload that requests new PSOs under an existing key.
// Validation uses the shipped bridge and real disk archives on the current GPU.
private func validateArchiveReload(_ device: MTLDevice, _ library: UnsafeMutableRawPointer,
                                   _ release: NativeReleaseObject) throws {
    guard let beginSymbol = dlsym(library, "metallum_preflight_binary_archive_begin_v1"),
          let endSymbol = dlsym(library, "metallum_preflight_binary_archive_end_v1"),
          let createSymbol = dlsym(library, "metallum_MTLDevice_makeRenderPipelineState") else {
        throw ValidationFailure.message("Missing native pipeline archive functions")
    }
    let begin = unsafeBitCast(beginSymbol, to: BeginArchive.self)
    let end = unsafeBitCast(endSymbol, to: EndArchive.self)
    let create = unsafeBitCast(createSymbol, to: MakePipeline.self)
    let manager = FileManager.default
    let directory = manager.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
    try manager.createDirectory(at: directory, withIntermediateDirectories: false)
    defer { try? manager.removeItem(at: directory) }
    let shaders = try device.makeLibrary(source: """
        #include <metal_stdlib>
        using namespace metal;
        vertex float4 positionOnly() { return float4(0, 0, 0, 1); }
        fragment float4 red() { return float4(1, 0, 0, 1); }
        fragment float4 green() { return float4(0, 1, 0, 1); }
        fragment float4 blue() { return float4(0, 0, 1, 1); }
        fragment float4 white() { return float4(1); }
        """, options: nil)
    let pointer = Unmanaged.passUnretained(device as AnyObject).toOpaque()
    func compile(_ names: [String], expectedReaders: Int? = nil) throws {
        begin(pointer, directory.path, String(repeating: "a", count: 64))
        defer { end(pointer) }
        for name in names {
            let descriptor = MTLRenderPipelineDescriptor()
            descriptor.vertexFunction = shaders.makeFunction(name: "positionOnly")
            descriptor.fragmentFunction = shaders.makeFunction(name: name)
            descriptor.colorAttachments[0].pixelFormat = .rgba8Unorm
            guard let pso = create(pointer, Unmanaged.passUnretained(descriptor).toOpaque()) else {
                throw ValidationFailure.message("Archive reload failed to create \(name) pipeline")
            }
            release(pso)
            if let expectedReaders {
                try require(descriptor.binaryArchives?.count == expectedReaders, "Miss on warm pipeline \(name)")
            }
        }
    }
    func files() throws -> [URL: Data] {
        var contents: [URL: Data] = [:]
        for url in try manager.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil) {
            try require(url.pathExtension == "metallib", "Unpublished temporary archive left on disk")
            contents[url] = try Data(contentsOf: url)
        }
        return contents
    }
    try compile(["red"])
    let initial = try files()
    try require(initial.count == 1, "Cold preflight must publish one archive")
    try compile(["red", "green"])
    let second = try files()
    try require(second.count == 2, "Preflight appended to a loaded archive instead of publishing new functions")
    try compile(["green", "blue"])
    let third = try files()
    try require(third.count == 3, "Missing additional PSOs after the next reload")
    try compile(["red", "green", "blue"], expectedReaders: 3)
    let warm = try files()
    try require(warm == third, "A warm preflight changed its archives")
    try compile(["white"])
    try compile(["red", "white"], expectedReaders: 3)
    let rotated = try files()
    try require(rotated.count == 3 && rotated != warm, "Failed to rotate the bounded preflight cache")
    for (url, bytes) in initial {
        try require(second[url] == bytes && warm[url] == bytes && rotated[url] == bytes,
                    "A reload replaced the cold-start archive")
    }
    print("PASS: preflight archive reuse, read-only hits and bounded supplemental writes")
}

@main
private enum ResourceBindingAbiValidationMain {
    static func main() {
        do {
            let arguments = CommandLine.arguments
            let archiveOnly = arguments.count == 3 && arguments[2] == "--preflight-archive"
            try require(arguments.count == 2 || archiveOnly,
                        "Usage: ResourceBindingAbiValidation <libmetallum.dylib> [--preflight-archive]")
            guard let library = dlopen(arguments[1], RTLD_NOW | RTLD_LOCAL) else {
                let detail = dlerror().map { String(cString: $0) } ?? "unknown dlopen error"
                throw ValidationFailure.message("Could not load native library: \(detail)")
            }
            defer { dlclose(library) }
            guard let symbol = dlsym(library, "metallum_MTLRenderCommandEncoder_applyResourceBindings_v1") else {
                throw ValidationFailure.message("Native resource binding ABI symbol is missing")
            }
            let nativeApply = unsafeBitCast(symbol, to: NativeApplyFunction.self)
            guard let createBufferSymbol = dlsym(library, "metallum_create_buffer"),
                  let releaseObjectSymbol = dlsym(library, "metallum_release_object"),
                  let bufferHandleIsLiveSymbol = dlsym(
                      library,
                      "metallum_buffer_handle_is_live"
                  ) else {
                throw ValidationFailure.message("Native buffer lifecycle ABI symbols are missing")
            }
            try require(
                dlsym(library, "metallum_MTLRenderCommandEncoder_drawIndexedPrimitivesCpuCommands") == nil,
                "Retired CPU indexed-command replay ABI is still exported"
            )
            let nativeCreateBuffer = unsafeBitCast(createBufferSymbol, to: NativeCreateBuffer.self)
            let nativeReleaseObject = unsafeBitCast(releaseObjectSymbol, to: NativeReleaseObject.self)
            let nativeBufferHandleIsLive = unsafeBitCast(
                bufferHandleIsLiveSymbol,
                to: NativeBufferHandleIsLive.self
            )

            guard let device = MTLCreateSystemDefaultDevice() else {
                throw ValidationFailure.message("Could not create Metal device")
            }
            if archiveOnly {
                try validateArchiveReload(device, library, nativeReleaseObject)
                return
            }
            guard let queue = device.makeCommandQueue(),
                  let commandBuffer = queue.makeCommandBuffer() else {
                throw ValidationFailure.message("Could not create Metal validation resources")
            }
            let devicePointer = Unmanaged.passUnretained(device as AnyObject).toOpaque()
            try require(nativeCreateBuffer(devicePointer, -1, 0) == nil
                            && nativeCreateBuffer(devicePointer, Int.max, 0) == nil,
                        "Invalid buffer size reached Metal")
            guard let lifecycleProbe = nativeCreateBuffer(
                devicePointer,
                64,
                MTLResourceOptions.storageModeShared.rawValue
            ) else {
                throw ValidationFailure.message("Native ABI could not create a lifecycle probe")
            }
            let lifecycleProbeObject = Unmanaged<AnyObject>.fromOpaque(
                lifecycleProbe
            ).takeUnretainedValue()
            try require(
                lifecycleProbeObject is MTLBuffer,
                "General native lifecycle probe was not an MTLBuffer"
            )
            try require(
                nativeBufferHandleIsLive(lifecycleProbe) == 1,
                "General native buffer handle was not registered"
            )
            nativeReleaseObject(lifecycleProbe)
            try require(
                nativeBufferHandleIsLive(lifecycleProbe) == 0,
                "Generally released buffer handle remained eligible for GPU encoding"
            )

            guard let bufferHandle = nativeCreateBuffer(
                devicePointer,
                64,
                MTLResourceOptions.storageModeShared.rawValue
            ) else {
                throw ValidationFailure.message("Native ABI could not create a validation buffer")
            }
            defer { nativeReleaseObject(bufferHandle) }
            let bufferObject = Unmanaged<AnyObject>.fromOpaque(bufferHandle).takeUnretainedValue()
            guard let buffer = bufferObject as? MTLBuffer else {
                throw ValidationFailure.message("Native buffer ABI returned a non-MTLBuffer object")
            }
            let textureDescriptor = MTLTextureDescriptor.texture2DDescriptor(
                pixelFormat: .rgba8Unorm,
                width: 4,
                height: 4,
                mipmapped: false
            )
            textureDescriptor.usage = [.renderTarget, .shaderRead]
            guard let texture = device.makeTexture(descriptor: textureDescriptor) else {
                throw ValidationFailure.message("Could not create Metal validation texture")
            }
            guard let viewSymbol = dlsym(library, "metallum_create_texture_view"),
                  let textureSymbol = dlsym(library, "metallum_create_texture_2d"),
                  let bufferViewSymbol = dlsym(library, "metallum_create_buffer_texture_view"),
                  let samplerSymbol = dlsym(library, "metallum_create_sampler") else {
                throw ValidationFailure.message("Missing binding constructors")
            }
            let createView = unsafeBitCast(viewSymbol, to: CreateTextureView.self)
            let create2D = unsafeBitCast(textureSymbol, to: CreateTexture2D.self)
            let createBufferView = unsafeBitCast(bufferViewSymbol, to: CreateBufferTextureView.self)
            let format = MTLPixelFormat.rgba8Unorm.rawValue
            func makeTexture(_ width: UInt64, _ height: UInt64, _ layers: UInt64,
                             _ mips: UInt64, _ cube: UInt64 = 0) -> UnsafeMutableRawPointer? {
                create2D(devicePointer, format, width, height, layers, mips, cube,
                         MTLTextureUsage.shaderRead.rawValue, MTLStorageMode.private.rawValue, 1, nil)
            }
            try require(makeTexture(.max, 4, 1, 1) == nil && makeTexture(4, 0, 1, 1) == nil
                            && makeTexture(4, 4, .max, 1) == nil && makeTexture(4, 4, 1, .max) == nil
                            && makeTexture(4, 4, 1, 4) == nil && makeTexture(4, 4, 5, 1, 1) == nil,
                        "Invalid texture descriptor reached Metal")
            guard let mipTexture = makeTexture(5, 4, 1, 3),
                  let lastMip = createView(mipTexture, 2, 1) else {
                throw ValidationFailure.message("Last valid mip of an odd-sized texture was rejected")
            }
            try require(createView(mipTexture, 0, .max) == nil && createView(mipTexture, .max, 1) == nil
                            && createView(mipTexture, 2, UInt64(Int.max)) == nil && createView(mipTexture, 2, 2) == nil,
                        "Invalid texture mip range reached Metal")
            nativeReleaseObject(lastMip)
            nativeReleaseObject(mipTexture)
            try require(createBufferView(bufferHandle, format, .max, 1, 1, 4) == nil
                            && createBufferView(bufferHandle, format, 0, .max, 1, 4) == nil
                            && createBufferView(bufferHandle, format, 0, 1, 1, .max) == nil
                            && createBufferView(bufferHandle, format, 60, 2, 1, 8) == nil,
                        "Invalid buffer texture range reached Metal")
            print("PASS buffer and texture ranges, overflow and last valid mip")
            let createSampler = unsafeBitCast(samplerSymbol, to: CreateSampler.self)
            guard let viewHandle = createView(Unmanaged.passUnretained(texture as AnyObject).toOpaque(), 0, 1),
                  let samplerHandle = createSampler(devicePointer, 0, 0, 0, 0, 0, 0, 1, 16, 0),
                  let view = Unmanaged<AnyObject>.fromOpaque(viewHandle).takeUnretainedValue() as? MTLTexture,
                  let sampler = Unmanaged<AnyObject>.fromOpaque(samplerHandle).takeUnretainedValue() as? MTLSamplerState else {
                throw ValidationFailure.message("Could not create exported validation bindings")
            }
            let pass = MTLRenderPassDescriptor()
            pass.colorAttachments[0].texture = texture
            pass.colorAttachments[0].loadAction = .dontCare
            pass.colorAttachments[0].storeAction = .store
            guard let encoder = commandBuffer.makeRenderCommandEncoder(descriptor: pass) else {
                throw ValidationFailure.message("Could not create Metal validation encoder")
            }

            // No pipeline is installed. Invalid fan inputs must be rejected before
            // touching either the CPU pointers or the Metal draw encoder.
            guard let fanSymbol = dlsym(library, "metallum_MTLRenderCommandEncoder_drawIndexedPrimitivesTriangleFan"),
                  let privateHandle = nativeCreateBuffer(devicePointer, 64, MTLResourceOptions.storageModePrivate.rawValue)
            else { throw ValidationFailure.message("Indexed fan validation unavailable") }
            defer { nativeReleaseObject(privateHandle) }
            let fan = unsafeBitCast(fanSymbol, to: NativeIndexedFan.self)
            let enc = Unmanaged.passUnretained(encoder as AnyObject).toOpaque()
            buffer.contents().initializeMemory(as: UInt8.self, repeating: 0x55, count: 64)
            fan(enc, privateHandle, bufferHandle, 0, 0, 0, 3, 0, 1, 0)
            fan(enc, bufferHandle, privateHandle, 0, 0, 0, 3, 0, 1, 0)
            fan(enc, bufferHandle, bufferHandle, 0, 1, 56, 3, 0, 1, 0)
            fan(enc, bufferHandle, bufferHandle, 0, 0, Int.max - 1, 3, 0, 1, 0)
            fan(enc, bufferHandle, bufferHandle, 0, 0, 17, 3, 0, 1, 0)
            fan(enc, bufferHandle, bufferHandle, 0, 2, 16, 3, 0, 1, 0)
            fan(enc, bufferHandle, bufferHandle, 0, 0, 4, 3, 0, 1, 0)
            try require(UnsafeRawBufferPointer(start: buffer.contents(), count: 64).allSatisfy { $0 == 0x55 },
                        "Rejected indexed fan mutated the source or destination")
            print("PASS indexed fan rejects private, short, overflow, misaligned, invalid and overlapping inputs")

            // These calls must finish before touching the encoder, even when the first
            // command alone would fit. No pipeline has been installed on this encoder.
            guard let indirectSymbol = dlsym(library, "metallum_MTLRenderCommandEncoder_drawPrimitivesIndirect"),
                  let indexedSymbol = dlsym(library, "metallum_MTLRenderCommandEncoder_drawIndexedPrimitivesIndirect")
            else { throw ValidationFailure.message("Indirect draw validation unavailable") }
            let indirect = unsafeBitCast(indirectSymbol, to: NativeIndirect.self)
            let indexed = unsafeBitCast(indexedSymbol, to: NativeIndexedIndirect.self)
            let invalidCommands: [(UInt64, Int, UInt64)] = [
                (0, -1, 20), (0, 0, 20), (0, 4, 20), (2, 1, 20), (0, 1, 0),
                (0, 2, 22), (52, 1, 20), (.max, 1, 20), (0, 1, .max), (0, .max, 20)
            ]
            for (offset, count, stride) in invalidCommands {
                indirect(enc, MTLPrimitiveType.triangle.rawValue, bufferHandle, offset, count, stride)
                indexed(enc, MTLPrimitiveType.triangle.rawValue, MTLIndexType.uint16.rawValue,
                        privateHandle, bufferHandle, offset, count, stride)
            }
            print("PASS indirect draws reject incomplete batches, misalignment and integer overflow")

            let valid = validPacket(buffer: buffer, texture: view, sampler: sampler)
            try require(apply(nativeApply, encoder: nil, bytes: valid) == -1,
                        "Null encoder was not rejected")
            let nullPacketResult = nativeApply(
                Unmanaged.passUnretained(encoder as AnyObject).toOpaque(), nil, UInt64(valid.count)
            )
            try require(nullPacketResult == -1, "Null packet was not rejected")
            let shortCapacity = valid.withUnsafeBytes { raw in
                nativeApply(Unmanaged.passUnretained(encoder as AnyObject).toOpaque(), raw.baseAddress, 31)
            }
            try require(shortCapacity == -2, "Short packet capacity was not rejected")
            let truncatedRecords = valid.withUnsafeBytes { raw in
                nativeApply(
                    Unmanaged.passUnretained(encoder as AnyObject).toOpaque(),
                    raw.baseAddress,
                    UInt64(valid.count - 1)
                )
            }
            try require(truncatedRecords == -4,
                        "Header byte size exceeding packet capacity was not rejected")

            var invalidVersion = valid
            writeUInt32(2, at: 0, into: &invalidVersion)
            try require(apply(nativeApply, encoder: encoder, bytes: invalidVersion) == -3,
                        "Version mismatch was not rejected")
            var invalidSize = valid
            writeUInt32(UInt32(valid.count - 1), at: 4, into: &invalidSize)
            try require(apply(nativeApply, encoder: encoder, bytes: invalidSize) == -4,
                        "Byte-size mismatch was not rejected")
            var invalidCapabilities = valid
            writeUInt64(8, at: 8, into: &invalidCapabilities)
            try require(apply(nativeApply, encoder: encoder, bytes: invalidCapabilities) == -5,
                        "Unsupported capability was not rejected")
            var missingCapability = valid
            writeUInt64(6, at: 8, into: &missingCapability)
            try require(apply(nativeApply, encoder: encoder, bytes: missingCapability) == -5,
                        "Record missing its declared capability was not rejected")
            var invalidCount = valid
            writeUInt32(65, at: 16, into: &invalidCount)
            try require(apply(nativeApply, encoder: encoder, bytes: invalidCount) == -6,
                        "Out-of-range record count was not rejected")
            var invalidLayout = valid
            writeUInt32(40, at: 20, into: &invalidLayout)
            try require(apply(nativeApply, encoder: encoder, bytes: invalidLayout) == -7,
                        "Record stride mismatch was not rejected")
            var invalidType = valid
            writeUInt32(99, at: headerBytes, into: &invalidType)
            try require(apply(nativeApply, encoder: encoder, bytes: invalidType) == -8,
                        "Unknown record type was not rejected")
            var invalidStage = valid
            writeUInt32(4, at: headerBytes + 4, into: &invalidStage)
            try require(apply(nativeApply, encoder: encoder, bytes: invalidStage) == -9,
                        "Invalid stage mask was not rejected")
            var invalidIndex = valid
            writeUInt32(31, at: headerBytes + 8, into: &invalidIndex)
            try require(apply(nativeApply, encoder: encoder, bytes: invalidIndex) == -10,
                        "Out-of-range buffer binding was not rejected")
            var nullHandle = valid
            writeUInt64(0, at: headerBytes + 16, into: &nullHandle)
            try require(apply(nativeApply, encoder: encoder, bytes: nullHandle) == -11,
                        "Null resource handle was not rejected")
            var invalidRange = valid
            writeUInt64(0, at: headerBytes + 40, into: &invalidRange)
            try require(apply(nativeApply, encoder: encoder, bytes: invalidRange) == -12,
                        "Empty uniform range was not rejected")
            var duplicateIndex = valid
            writeUInt32(0, at: headerBytes + 2 * recordBytes + 8, into: &duplicateIndex)
            try require(apply(nativeApply, encoder: encoder, bytes: duplicateIndex) == -13,
                        "Duplicate binding index was not rejected")
            var invalidObjectType = valid
            writeUInt64(objectAddress(texture), at: headerBytes + 16, into: &invalidObjectType)
            try require(apply(nativeApply, encoder: encoder, bytes: invalidObjectType) == -11,
                        "Unregistered uniform-buffer handle was not rejected")
            var outOfBounds = valid
            writeUInt64(60, at: headerBytes + 32, into: &outOfBounds)
            writeUInt64(16, at: headerBytes + 40, into: &outOfBounds)
            try require(apply(nativeApply, encoder: encoder, bytes: outOfBounds) == -15,
                        "Out-of-bounds native buffer range was not rejected")
            var intOverflow = valid
            writeUInt64(UInt64(Int.max) + 1, at: headerBytes + 32, into: &intOverflow)
            try require(apply(nativeApply, encoder: encoder, bytes: intOverflow) == -12,
                        "Uniform offset exceeding Int.max was not rejected")

            try require(apply(nativeApply, encoder: encoder, bytes: valid) == 1,
                        "Valid resource binding packet was rejected")
            var wrongKind = valid
            writeUInt64(objectAddress(sampler), at: headerBytes + 2 * recordBytes + 16, into: &wrongKind)
            try require(apply(nativeApply, encoder: encoder, bytes: wrongKind) == -14,
                        "Sampler accepted as texel texture")
            var badAddress = valid
            writeUInt64(1, at: headerBytes + 2 * recordBytes + 16, into: &badAddress)
            try require(apply(nativeApply, encoder: encoder, bytes: badAddress) == -11,
                        "Unknown texture address was dereferenced")
            nativeReleaseObject(samplerHandle)
            try require(apply(nativeApply, encoder: encoder, bytes: valid) == -11,
                        "Released sampler remained eligible")
            var textureOnly = valid
            writeRecord(type: 3, stage: 2, index: 1, primary: objectAddress(view),
                        recordIndex: 1, into: &textureOnly)
            try require(apply(nativeApply, encoder: encoder, bytes: textureOnly) == 1,
                        "Releasing a sampler invalidated a live view")
            nativeReleaseObject(viewHandle)
            try require(apply(nativeApply, encoder: encoder, bytes: textureOnly) == -11,
                        "Released texture remained eligible")
            encoder.endEncoding()
            commandBuffer.commit()
            commandBuffer.waitUntilCompleted()
            try require(commandBuffer.status == .completed,
                        "Command buffer failed after applying valid resource bindings")
            print("Native resource binding ABI validation passed (including invalid and released resource handles)")
        } catch {
            fputs("Native resource binding ABI validation FAILED: \(error)\n", stderr)
            exit(EXIT_FAILURE)
        }
    }
}
