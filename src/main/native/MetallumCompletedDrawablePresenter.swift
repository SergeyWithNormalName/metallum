import Foundation
import Metal
import QuartzCore

/** Opt-in completed-buffer transport for Spatial real-only drawables. */
final class MetallumCompletedDrawablePresenter: @unchecked Sendable {
    static let shared = MetallumCompletedDrawablePresenter()
    private let environmentOverride = ProcessInfo.processInfo.environment["METALLUM_PRESENT_COMPLETED_DRAWABLE"]
        .map { $0 == "1" }
    // Keep epoch lock participation immutable across an acquire/release pair.
    private var serializesEpochs: Bool { environmentOverride != false }
    var followsGeometryMode: Bool { environmentOverride == nil }

    func admits(stableGeometry: Bool) -> Bool {
        environmentOverride ?? stableGeometry
    }

    // Writers take this gate before the frame-state or scheduler lock.
    // No scheduler lock is held when requesting presentation, so its
    // drawable callbacks can take that lock independently.
    private let ordering = NSRecursiveLock()
    private var layers: [ObjectIdentifier: LayerQueue] = [:]

    struct Epoch: Equatable {
        let world: UInt64
        let renderer: UInt64
        let output: UInt64
        let display: UInt64
        let geometryPolicy: UInt64
    }

    private struct Request {
        let drawable: CAMetalDrawable
        let scheduler: MetallumExtendedProMotionScheduler
        let plan: MetallumExtendedProMotionScheduler.Plan
        let sourceStillCurrent: () -> Bool
    }

    private final class LayerQueue {
        weak var layer: CAMetalLayer?
        let epoch: Epoch
        var order = MetallumCompletedDrawableOrder<Request>()

        init(layer: CAMetalLayer, epoch: Epoch) {
            self.layer = layer
            self.epoch = epoch
        }
    }

    func beginEpochWrite() { if serializesEpochs { ordering.lock() } }
    func endEpochWrite() { if serializesEpochs { ordering.unlock() } }

    func invalidate(layer: CAMetalLayer) {
        guard serializesEpochs else { return }
        ordering.lock()
        defer { ordering.unlock() }
        layers.removeValue(forKey: ObjectIdentifier(layer))?.order.reset()
    }

    func enqueue(
        layer: CAMetalLayer, commandBuffer: MTLCommandBuffer, drawable: CAMetalDrawable,
        submit: UInt64, epoch: Epoch, scheduler: MetallumExtendedProMotionScheduler,
        plan: MetallumExtendedProMotionScheduler.Plan, sourceStillCurrent: @escaping () -> Bool
    ) {
        ordering.lock()
        defer { ordering.unlock() }

        let key = ObjectIdentifier(layer)
        let queue: LayerQueue
        if let existing = layers[key], existing.layer === layer, existing.epoch == epoch {
            queue = existing
        } else {
            layers[key]?.order.reset()
            queue = LayerQueue(layer: layer, epoch: epoch)
            layers[key] = queue
        }
        let request = Request(drawable: drawable, scheduler: scheduler, plan: plan,
                              sourceStillCurrent: sourceStillCurrent)
        let token = queue.order.enqueue(submit: submit, payload: request)
        commandBuffer.addCompletedHandler { [weak self, weak queue] completed in
            // Invalidation can discard the request before this CB finishes
            // writing. Keep its drawable owned until GPU execution ends.
            withExtendedLifetime(drawable) {
                guard let self, let queue, let token else { return }
                self.finish(key: key, queue: queue, token: token,
                            succeeded: completed.status == .completed && completed.error == nil)
            }
        }
    }

    private func finish(key: ObjectIdentifier, queue: LayerQueue, token: UInt64, succeeded: Bool) {
        ordering.lock()
        defer { ordering.unlock() }
        guard layers[key] === queue, queue.layer != nil else { return }
        queue.order.markCompleted(token: token, succeeded: succeeded)
        while let ready = queue.order.takeReady() {
            let item = ready.payload
            guard ready.succeeded, item.sourceStillCurrent(), item.scheduler.isCurrent(item.plan) else { continue }
            item.scheduler.countCompletedDrawableRequest()
            // Relative to the previous drawable's real visible time, not to its request.
            item.drawable.present(afterMinimumDuration: item.plan.presentationIntervalSeconds)
        }
    }
}
