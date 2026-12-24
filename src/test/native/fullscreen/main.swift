import AppKit
import QuartzCore
final class MetallumExtendedProMotionSchedulerRegistry {
    static let shared = MetallumExtendedProMotionSchedulerRegistry()
    func update(window: NSWindow) {}
}
func metallumInvalidateFrameInterpolationForLayerMutation(_ layer: CAMetalLayer) {}
final class OriginalDelegate: NSObject, NSWindowDelegate {
    var enterFailures = 0
    var exitFailures = 0
    func windowDidFailToEnterFullScreen(_ window: NSWindow) { enterFailures += 1 }
    func windowDidFailToExitFullScreen(_ window: NSWindow) { exitFailures += 1 }
    func windowShouldClose(_ sender: NSWindow) -> Bool { false }
}
_ = NSApplication.shared
let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 200, height: 120), styleMask: [.titled, .resizable], backing: .buffered, defer: false)
let original = OriginalDelegate()
window.delegate = original
let layer = CAMetalLayer()
var coordinator: MetallumFullscreenCoordinator? = MetallumFullscreenCoordinator(window: window, layer: layer)
func expect(_ condition: @autoclosure () -> Bool, _ message: String) {
    if !condition() { fputs("FAIL: \(message)\n", stderr); exit(1) }
}
expect(window.delegate?.windowShouldClose?(window) == false, "forward original delegate selector")
let before = coordinator!.encodedSnapshot()
NotificationCenter.default.post(name: NSWindow.willEnterFullScreenNotification, object: window)
expect(coordinator!.encodedSnapshot() & 0x2f == 0x21, "enter transition started")
window.delegate?.windowDidFailToEnterFullScreen?(window)
let recovered = coordinator!.encodedSnapshot()
expect(recovered & 0x2f == 0, "failed enter returns to actual window state")
expect(recovered >> 8 > before >> 8, "generation advanced")
expect(original.enterFailures == 1, "forward failure to original delegate")
NotificationCenter.default.post(name: NSWindow.didEnterFullScreenNotification, object: window)
expect(coordinator!.encodedSnapshot() == recovered, "ignore late duplicate completion")
NotificationCenter.default.post(name: NSWindow.willExitFullScreenNotification, object: window)
expect(coordinator!.encodedSnapshot() & 0x2f == 0x23, "exit transition started")
window.delegate?.windowDidFailToExitFullScreen?(window)
expect(coordinator!.encodedSnapshot() & 0x2f == 0, "failed exit returns to actual window state")
expect(original.exitFailures == 1, "forward exit failure")
coordinator = nil
expect(window.delegate === original, "restore original delegate")
print("Fullscreen AppKit transition failure validation passed")
