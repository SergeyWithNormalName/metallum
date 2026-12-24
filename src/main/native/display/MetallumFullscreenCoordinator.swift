import AppKit
import QuartzCore

// GLFW owns the window delegate. Forward every selector and intercept only
// AppKit's two failure callbacks, which have no matching notifications.
private final class MetallumFullscreenDelegateProxy: NSObject, NSWindowDelegate {
    weak var owner: MetallumFullscreenCoordinator?
    let forwardedDelegate: NSWindowDelegate?

    init(owner: MetallumFullscreenCoordinator, forwardedDelegate: NSWindowDelegate?) {
        self.owner = owner
        self.forwardedDelegate = forwardedDelegate
        super.init()
    }

    override func responds(to selector: Selector?) -> Bool {
        super.responds(to: selector) || forwardedDelegate?.responds(to: selector) == true
    }

    override func forwardingTarget(for selector: Selector!) -> Any? {
        if forwardedDelegate?.responds(to: selector) == true { return forwardedDelegate }
        return super.forwardingTarget(for: selector)
    }

    func windowDidFailToEnterFullScreen(_ window: NSWindow) {
        owner?.fullscreenTransitionDidFail()
        forwardedDelegate?.windowDidFailToEnterFullScreen?(window)
    }

    func windowDidFailToExitFullScreen(_ window: NSWindow) {
        owner?.fullscreenTransitionDidFail()
        forwardedDelegate?.windowDidFailToExitFullScreen?(window)
    }
}

@objc public enum MetallumFullscreenState: UInt32 {
    case windowed = 0
    case entering = 1
    case fullscreen = 2
    case exiting = 3
}

public final class MetallumFullscreenCoordinator {
    public weak var window: NSWindow?
    public weak var layer: CAMetalLayer?

    // AppKit callbacks own the transition state on the main thread.
    private var state: MetallumFullscreenState = .windowed
    private var generation: UInt64 = 1
    private let snapshotLock = NSLock()
    private var snapshot: UInt64 = 0

    // This is only an intent submitted during an active transition. Keeping the
    // original request here would retry indefinitely after AppKit rejects it.
    private var requestedFullscreen: Bool?
    private var fullscreenDelegateProxy: MetallumFullscreenDelegateProxy?
    private var observerTokens: [NSObjectProtocol] = []
    private var lastObservedDrawableSize: CGSize?

    public init(window: NSWindow, layer: CAMetalLayer) {
        self.window = window
        self.layer = layer

        if Thread.isMainThread {
            initializeWindowState()
        } else {
            DispatchQueue.main.sync { self.initializeWindowState() }
        }
    }

    private func initializeWindowState() {
        installObservers()
        updateStateFromWindow()
        updateDrawableSize()
        ensureFullscreenDelegateProxyInstalled()
    }

    deinit {
        let center = NotificationCenter.default
        observerTokens.forEach(center.removeObserver)
        observerTokens.removeAll()
        let window = window
        let proxy = fullscreenDelegateProxy
        let restore = {
            guard let window, let proxy, window.delegate === proxy else { return }
            window.delegate = proxy.forwardedDelegate
        }
        if Thread.isMainThread { restore() } else { DispatchQueue.main.async(execute: restore) }
    }

    private func ensureFullscreenDelegateProxyInstalled() {
        precondition(Thread.isMainThread)
        guard let window else { return }
        if let proxy = fullscreenDelegateProxy, window.delegate === proxy { return }
        let proxy = MetallumFullscreenDelegateProxy(owner: self, forwardedDelegate: window.delegate)
        fullscreenDelegateProxy = proxy
        window.delegate = proxy
    }

    private func installObservers() {
        guard let window else { return }
        let center = NotificationCenter.default

        observe(center, name: NSWindow.willEnterFullScreenNotification, window: window) { [weak self] in
            self?.beginTransition(to: .entering)
        }

        observe(center, name: NSWindow.didEnterFullScreenNotification, window: window) { [weak self] in
            self?.finishTransition(fullscreen: true)
        }

        observe(center, name: NSWindow.willExitFullScreenNotification, window: window) { [weak self] in
            self?.beginTransition(to: .exiting)
        }

        observe(center, name: NSWindow.didExitFullScreenNotification, window: window) { [weak self] in
            self?.finishTransition(fullscreen: false)
        }

        observe(center, name: NSWindow.didResizeNotification, window: window) { [weak self] in
            self?.updateDrawableSize()
        }

        observe(center, name: NSWindow.didChangeBackingPropertiesNotification, window: window) { [weak self] in
            self?.handleBackingChange()
        }

        observe(center, name: NSWindow.didChangeScreenNotification, window: window) { [weak self] in
            self?.handleScreenChange()
        }

        observe(center, name: NSWindow.didChangeScreenProfileNotification, window: window) { [weak self] in
            self?.handleScreenChange()
        }
    }

    private func observe(
        _ center: NotificationCenter,
        name: Notification.Name,
        window: NSWindow,
        action: @escaping () -> Void
    ) {
        let token = center.addObserver(forName: name, object: window, queue: .main) { _ in
            action()
        }
        observerTokens.append(token)
    }

    private func updateStateFromWindow() {
        guard let window else { return }
        let isFs = window.styleMask.contains(.fullScreen)
        state = isFs ? .fullscreen : .windowed
    }

    public func toggleFullscreen() {
        DispatchQueue.main.async { [weak self] in
            guard let self, let window = self.window else { return }
            self.ensureFullscreenDelegateProxyInstalled()

            guard self.state != .entering && self.state != .exiting else {
                self.requestedFullscreen = self.state == .entering ? false : true
                return
            }

            window.toggleFullScreen(nil)
        }
    }

    public func setFullscreen(_ enabled: Bool) {
        DispatchQueue.main.async { [weak self] in
            guard let self, let window = self.window else { return }
            self.ensureFullscreenDelegateProxyInstalled()

            let actual = window.styleMask.contains(.fullScreen)

            if self.state == .entering || self.state == .exiting {
                self.requestedFullscreen = enabled
                return
            }

            guard actual != enabled else { return }

            self.requestedFullscreen = nil
            window.toggleFullScreen(nil)
        }
    }

    private func beginTransition(to newState: MetallumFullscreenState) {
        guard state != .entering && state != .exiting else { return }
        ensureFullscreenDelegateProxyInstalled()
        state = newState
        generation &+= 1
        publishSnapshot()
        if let window {
            MetallumExtendedProMotionSchedulerRegistry.shared.update(window: window)
        }
        let reconcile = { [weak self] in
            guard let self, self.state == .entering || self.state == .exiting else { return }
            self.ensureFullscreenDelegateProxyInstalled()
        }
        DispatchQueue.main.async(execute: reconcile)
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.05, execute: reconcile)
    }

    fileprivate func fullscreenTransitionDidFail() {
        if Thread.isMainThread { reconcileFailedTransition() }
        else { DispatchQueue.main.async { [weak self] in self?.reconcileFailedTransition() } }
    }

    private func reconcileFailedTransition() {
        guard state == .entering || state == .exiting else { return }
        finishTransition(fullscreen: window?.styleMask.contains(.fullScreen) ?? false)
    }

    private func finishTransition(fullscreen: Bool) {
        guard state == .entering || state == .exiting else { return }
        state = fullscreen ? .fullscreen : .windowed
        generation &+= 1

        updateDrawableSize()
        processDeferredRequest()
    }

    private func handleBackingChange() {
        generation &+= 1
        updateDrawableSize()
    }

    private func handleScreenChange() {
        generation &+= 1
        updateDrawableSize()
    }

    private func updateDrawableSize() {
        publishSnapshot()
        guard let window, let view = window.contentView, let layer else { return }

        let backingRect = view.convertToBacking(view.bounds)
        let width = max(backingRect.width, 1.0)
        let height = max(backingRect.height, 1.0)

        let nextSize = CGSize(width: width, height: height)
        let changed = lastObservedDrawableSize.map {
            abs($0.width - nextSize.width) >= 0.5 || abs($0.height - nextSize.height) >= 0.5
        } ?? true
        if changed {
            // AppKit observes backing-size changes, but the render thread is
            // the sole owner of CAMetalLayer.drawableSize through
            // MetalSurface.configure. Mutating it here races the display-sized
            // UI target during fullscreen animation and can present a black
            // UI-only frame. Close FI admission now; Mojang's settled resize
            // will reconfigure the layer and renderer resources together.
            metallumInvalidateFrameInterpolationForLayerMutation(layer)
            lastObservedDrawableSize = nextSize
        }
        MetallumExtendedProMotionSchedulerRegistry.shared.update(window: window)
    }

    private func processDeferredRequest() {
        guard let req = requestedFullscreen else { return }
        requestedFullscreen = nil
        let actual = window?.styleMask.contains(.fullScreen) ?? false
        if req != actual {
            setFullscreen(req)
        }
    }

    private func publishSnapshot() {
        precondition(Thread.isMainThread)
        let actualFs = window?.styleMask.contains(.fullScreen) ?? false
        let isTrans = (state == .entering || state == .exiting)
        var val: UInt64 = UInt64(state.rawValue & 0x0F)
        if actualFs { val |= (1 << 4) }
        if isTrans { val |= (1 << 5) }
        val |= ((generation & 0x00FF_FFFF_FFFF_FFFF) << 8)
        snapshotLock.lock()
        snapshot = val
        snapshotLock.unlock()
    }

    public func encodedSnapshot() -> UInt64 {
        snapshotLock.lock()
        defer { snapshotLock.unlock() }
        return snapshot
    }
}
