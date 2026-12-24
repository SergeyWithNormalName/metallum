import Foundation
import Metal
import MetalFX
import QuartzCore

/**
 * The Java renderer retains the coordinator, but the legacy real-only
 * presenter receives only a CAMetalLayer.  This narrow registry lets that
 * presenter drain a live FI pair instead of overtaking it on a second command
 * queue.  Entries are weak so it cannot extend a renderer generation.
 */
final class MetallumFrameInterpolationPresentationRegistry {
    static let shared = MetallumFrameInterpolationPresentationRegistry()

    private final class Entry {
        weak var coordinator: MetallumFrameInterpolationCoordinator?

        init(_ coordinator: MetallumFrameInterpolationCoordinator) {
            self.coordinator = coordinator
        }
    }

    let lock = NSLock()
    private var entries: [ObjectIdentifier: Entry] = [:]

    func install(_ coordinator: MetallumFrameInterpolationCoordinator, layer: CAMetalLayer) {
        lock.lock()
        entries[ObjectIdentifier(layer)] = Entry(coordinator)
        lock.unlock()
    }

    func remove(_ coordinator: MetallumFrameInterpolationCoordinator, layer: CAMetalLayer) {
        lock.lock()
        let key = ObjectIdentifier(layer)
        if entries[key]?.coordinator === coordinator {
            entries.removeValue(forKey: key)
        }
        lock.unlock()
    }

    func coordinator(for layer: CAMetalLayer) -> MetallumFrameInterpolationCoordinator? {
        lock.lock()
        defer { lock.unlock() }
        let key = ObjectIdentifier(layer)
        guard let entry = entries[key] else { return nil }
        guard let coordinator = entry.coordinator else {
            entries.removeValue(forKey: key)
            return nil
        }
        return coordinator
    }
}

enum MetallumFiRealAudit {
    static let enabled = ProcessInfo.processInfo.environment["METALLUM_FI_REAL_AUDIT"] == "1"

    static func record(
        _ event: String, frame: MetallumRendererFrameStateSnapshot?, time: Double = 0
    ) {
        guard enabled, let frame, frame.worldIdentity != 0 else { return }
        NSLog("FI_REAL_AUDIT event=%@ generation=%llu submit=%llu frame=%llu shown=%.9f",
              event, frame.rendererGenerationId, frame.submitIndex, frame.frameId, time)
    }
}

/**
 * Called by the legacy GLFW presentation ABI before acquiring a drawable.
 * Returning false means the pair is still active, so the caller must drop
 * this fallback frame rather than display N+1 before the mandatory real
 * member of N. The render thread never waits for the pair to drain.
 */
func metallumCanPresentUnmanagedFrame(_ layer: CAMetalLayer
) -> Bool {
    MetallumFrameInterpolationPresentationRegistry.shared.coordinator(for: layer)?
        .canPresentUnmanagedFrame() ?? true
}

/** Called by layer mutation paths to stop new FI admission and re-prime safely. */
func metallumInvalidateFrameInterpolationForLayerMutation(_ layer: CAMetalLayer) {
    MetallumFrameInterpolationPresentationRegistry.shared.coordinator(for: layer)?
        .invalidateForLayerMutation()
}
