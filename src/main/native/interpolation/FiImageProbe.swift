import Foundation
import Metal
import MetalFX
import QuartzCore

/**
 * Opt-in, bounded real-pipeline pixel probe.  It only records the first six
 * production tickets when a benchmark or runtime diagnostic and an output
 * directory are explicitly supplied. Copies are GPU-side blits to shared buffers; CPU
 * file I/O happens in command-buffer completion callbacks, never by waiting
 * for a texture readback in the render loop.
 */
final class MetallumFiRuntimeImageProbe: @unchecked Sendable {
    private static let cropEdge = 128
    private static let defaultMaximumTickets = 6
    private static let maximumFullFrameTickets = 6
    private static let processBudgetLock = NSLock()
    private static var processSelectedTicketCount = 0
    private let captureFullFrame: Bool
    private let maximumTickets: Int
    private let minimumFrameID: UInt64

    private let directory: URL?
    let lock = NSLock()
    var isEnabled: Bool { directory != nil }
    private var selectedTickets: Set<UInt64> = []
    private var recentRealPresented: [(frame: UInt64, epoch: UInt64, time: Double)] = []
    private var requestedPriorFrames: [UInt64: UInt64] = [:]

    func noteRealFeedback(frame: UInt64, epoch: UInt64, time: Double, valid: Bool) {
        guard isEnabled, valid, time > 0 else { return }
        lock.lock()
        recentRealPresented.append((frame, epoch, time))
        if recentRealPresented.count > 16 {
            recentRealPresented.removeFirst()
        }
        let selectedTicket = requestedPriorFrames.removeValue(forKey: frame)
        lock.unlock()
        if let selectedTicket {
            logPreviousReal(ticket: selectedTicket, frame: frame, epoch: epoch, time: time)
        }
    }

    func notePreviousFrame(ticket: UInt64, frame: UInt64) {
        lock.lock()
        if let existing = recentRealPresented.last(where: { $0.frame == frame }) {
            lock.unlock()
            logPreviousReal(ticket: ticket, frame: frame, epoch: existing.epoch, time: existing.time)
        } else {
            requestedPriorFrames[frame] = ticket
            lock.unlock()
        }
    }

    private func logPreviousReal(ticket: UInt64, frame: UInt64, epoch: UInt64, time: Double) {
        NSLog("[metallum] FI_IMAGE_PROBE_PREVIOUS_REAL ticket=%llu frame_id=%llu epoch=%llu presented_time_seconds=%.9f",
              ticket, frame, epoch, time)
    }

    init() {
        captureFullFrame = ProcessInfo.processInfo.environment[
            "METALLUM_FI_IMAGE_PROBE_FULL_FRAME"
        ] == "1"
        let configuredMaximumTickets = Int(
            ProcessInfo.processInfo.environment["METALLUM_FI_IMAGE_PROBE_MAX_TICKETS"] ?? ""
        ) ?? Self.defaultMaximumTickets
        maximumTickets = min(
            max(configuredMaximumTickets, 1),
            captureFullFrame ? Self.maximumFullFrameTickets : Self.defaultMaximumTickets
        )
        minimumFrameID = UInt64(
            ProcessInfo.processInfo.environment["METALLUM_FI_IMAGE_PROBE_MIN_FRAME_ID"] ?? ""
        ) ?? 0
        let environment = ProcessInfo.processInfo.environment
        guard environment["METALLUM_BENCHMARK"] == "1"
                || environment["METALLUM_FI_IMAGE_PROBE_RUNTIME"] == "1",
              let rawPath = environment["METALLUM_FI_IMAGE_PROBE_DIR"],
              !rawPath.isEmpty else {
            directory = nil
            return
        }
        let output = URL(fileURLWithPath: rawPath, isDirectory: true)
        do {
            try FileManager.default.createDirectory(
                at: output, withIntermediateDirectories: true
            )
            directory = output
            NSLog("[metallum] FI_IMAGE_PROBE enabled path=%@ max_tickets=%d full_frame=%d min_frame_id=%llu",
                  output.path, maximumTickets, captureFullFrame ? 1 : 0, minimumFrameID)
        } catch {
            directory = nil
            NSLog("[metallum] FI_IMAGE_PROBE disabled directory_error=%@", error.localizedDescription)
        }
    }

    func begin(ticket: UInt64, frameID: UInt64) -> Bool {
        guard directory != nil, frameID >= minimumFrameID else { return false }
        lock.lock()
        defer { lock.unlock() }
        if selectedTickets.contains(ticket) { return true }
        guard selectedTickets.count < maximumTickets else { return false }
        Self.processBudgetLock.lock()
        defer { Self.processBudgetLock.unlock() }
        guard Self.processSelectedTicketCount < maximumTickets else { return false }
        Self.processSelectedTicketCount += 1
        selectedTickets.insert(ticket)
        return true
    }

    func contains(ticket: UInt64) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return selectedTickets.contains(ticket)
    }

    func encode(
        texture: MTLTexture,
        using blit: MTLBlitCommandEncoder,
        commandBuffer: MTLCommandBuffer,
        ticket: UInt64,
        frameID: UInt64,
        stage: String,
        kind: String,
        sourceEncoding: Int32,
        outputMode: Int32,
        headroom: Float,
        sourceDeltaSeconds: Double,
        pairMetadata: [String: Any]?
    ) {
        guard contains(ticket: ticket), let directory,
              let bytesPerPixel = Self.bytesPerPixel(texture.pixelFormat) else { return }
        let nativeCapture = ProcessInfo.processInfo.environment["METALLUM_FI_OPTICS_NATIVE_PROBE"] == "1"
        let maximumWidth = nativeCapture ? 3024 : 1920
        let maximumHeight = nativeCapture ? 1898 : 1200
        if captureFullFrame && (texture.width > maximumWidth || texture.height > maximumHeight) {
            NSLog("[metallum] FI_IMAGE_PROBE full_frame_rejected ticket=%llu stage=%@ texture=%dx%d maximum=%dx%d",
                  ticket, stage, texture.width, texture.height, maximumWidth, maximumHeight)
            return
        }
        let cropWidth = captureFullFrame ? texture.width : min(Self.cropEdge, texture.width)
        let cropHeight = captureFullFrame ? texture.height : min(Self.cropEdge, texture.height)
        guard cropWidth > 0, cropHeight > 0 else { return }
        let cropX = captureFullFrame ? 0 : (texture.width - cropWidth) / 2
        let cropY = captureFullFrame ? 0 : (texture.height - cropHeight) / 2
        let rowBytesUnaligned = cropWidth * bytesPerPixel
        let bytesPerRow = (rowBytesUnaligned + 255) & ~255
        let byteCount = bytesPerRow * cropHeight
        guard let buffer = texture.device.makeBuffer(
            length: byteCount, options: .storageModeShared
        ) else {
            NSLog("[metallum] FI_IMAGE_PROBE allocation_failed ticket=%llu stage=%@",
                  ticket, stage)
            return
        }
        let safeStage = String(stage.map { $0.isLetter || $0.isNumber || $0 == "-" || $0 == "_" ? $0 : "_" })
        let stem = String(format: "ticket-%06llu-frame-%06llu-%@-%@",
                          ticket, frameID, safeStage, kind)
        let rawURL = directory.appendingPathComponent(stem + ".raw")
        let metadataURL = directory.appendingPathComponent(stem + ".json")
        blit.copy(
            from: texture,
            sourceSlice: 0,
            sourceLevel: 0,
            sourceOrigin: MTLOrigin(x: cropX, y: cropY, z: 0),
            sourceSize: MTLSize(width: cropWidth, height: cropHeight, depth: 1),
            to: buffer,
            destinationOffset: 0,
            destinationBytesPerRow: bytesPerRow,
            destinationBytesPerImage: byteCount
        )
        var metadata: [String: Any] = [
            "ticket": String(ticket),
            "frame_id": String(frameID),
            "stage": stage,
            "kind": kind,
            "texture_width": texture.width,
            "texture_height": texture.height,
            "pixel_format": String(describing: texture.pixelFormat),
            "bytes_per_pixel": bytesPerPixel,
            "bytes_per_row": bytesPerRow,
            "crop_x": cropX,
            "crop_y": cropY,
            "crop_width": cropWidth,
            "crop_height": cropHeight,
            "capture_mode": captureFullFrame ? "full-frame" : "center-crop",
            "source_encoding": sourceEncoding,
            "output_mode": outputMode,
            "headroom": Double(headroom),
            "source_delta_seconds": sourceDeltaSeconds,
            "raw_file": rawURL.lastPathComponent
        ]
        if let pairMetadata {
            metadata.merge(pairMetadata) { _, pairValue in pairValue }
        }
        commandBuffer.addCompletedHandler { completed in
            var result = metadata
            result["gpu_start_time_seconds"] = completed.gpuStartTime
            result["gpu_end_time_seconds"] = completed.gpuEndTime
            result["command_buffer_status"] = String(describing: completed.status)
            if let error = completed.error {
                result["command_buffer_error"] = error.localizedDescription
            }
            do {
                if completed.status == .completed, completed.error == nil {
                    let bytes = Data(bytes: buffer.contents(), count: byteCount)
                    try bytes.write(to: rawURL, options: .atomic)
                }
                let sidecar = try JSONSerialization.data(
                    withJSONObject: result, options: [.prettyPrinted, .sortedKeys]
                )
                try sidecar.write(to: metadataURL, options: .atomic)
            } catch {
                NSLog("[metallum] FI_IMAGE_PROBE write_failed ticket=%llu stage=%@ error=%@",
                      ticket, stage, error.localizedDescription)
            }
        }
    }

    func capture(
        texture: MTLTexture,
        commandBuffer: MTLCommandBuffer,
        ticket: UInt64,
        frameID: UInt64,
        stage: String,
        kind: String,
        sourceEncoding: Int32,
        outputMode: Int32,
        headroom: Float,
        sourceDeltaSeconds: Double,
        pairMetadata: [String: Any]? = nil
    ) {
        guard contains(ticket: ticket), let blit = commandBuffer.makeBlitCommandEncoder() else { return }
        encode(
            texture: texture, using: blit, commandBuffer: commandBuffer,
            ticket: ticket, frameID: frameID, stage: stage, kind: kind,
            sourceEncoding: sourceEncoding, outputMode: outputMode,
            headroom: headroom, sourceDeltaSeconds: sourceDeltaSeconds,
            pairMetadata: pairMetadata
        )
        blit.endEncoding()
    }

    private static func bytesPerPixel(_ format: MTLPixelFormat) -> Int? {
        switch format {
        case .rgba16Float: return 8
        case .rg16Float, .depth32Float: return 4
        case .r8Unorm: return 1
        case .rgba32Float: return 16
        case .rgba8Unorm, .bgra8Unorm, .bgra10_xr: return 4
        default: return nil
        }
    }
}
