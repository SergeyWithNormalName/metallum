import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

private final class MetallumEdrMonitor: NSObject, @unchecked Sendable {
    private weak var window: NSWindow?
    private let lock = NSLock()
    private var currentHeadroom: Float = 1.0
    private var potentialHeadroom: Float = 1.0
    private var maximumFramesPerSecond = 0
    private var refreshScheduled = false
    private var lastRefreshUptime: TimeInterval = 0.0
    private var observers: [NSObjectProtocol] = []

    init(window: NSWindow) {
        self.window = window
        super.init()

        let center = NotificationCenter.default
        observers.append(center.addObserver(
            forName: NSWindow.didChangeScreenNotification,
            object: window,
            queue: .main
        ) { [weak self] _ in
            self?.refreshOnMainThread()
        })
        observers.append(center.addObserver(
            forName: NSWindow.didChangeScreenProfileNotification,
            object: window,
            queue: .main
        ) { [weak self] _ in
            self?.refreshOnMainThread()
        })
        observers.append(center.addObserver(
            forName: NSWindow.didChangeBackingPropertiesNotification,
            object: window,
            queue: .main
        ) { [weak self] _ in
            self?.refreshOnMainThread()
        })
        observers.append(center.addObserver(
            forName: NSWindow.didEnterFullScreenNotification,
            object: window,
            queue: .main
        ) { [weak self] _ in
            self?.refreshOnMainThread()
        })
        observers.append(center.addObserver(
            forName: NSWindow.didExitFullScreenNotification,
            object: window,
            queue: .main
        ) { [weak self] _ in
            self?.refreshOnMainThread()
        })
        observers.append(center.addObserver(
            forName: NSApplication.didChangeScreenParametersNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            self?.refreshOnMainThread()
        })

        requestRefresh()
    }

    deinit {
        for observer in observers {
            NotificationCenter.default.removeObserver(observer)
        }
    }

    func snapshot() -> (current: Float, potential: Float, maximumFramesPerSecond: Int) {
        requestRefresh()
        lock.lock()
        defer { lock.unlock() }
        return (currentHeadroom, potentialHeadroom, maximumFramesPerSecond)
    }

    private func requestRefresh() {
        let now = ProcessInfo.processInfo.systemUptime
        lock.lock()
        if refreshScheduled || now - lastRefreshUptime < 0.1 {
            lock.unlock()
            return
        }
        refreshScheduled = true
        lock.unlock()

        if Thread.isMainThread {
            refreshOnMainThread()
            return
        }

        DispatchQueue.main.async { [weak self] in
            self?.refreshOnMainThread()
        }
    }

    private func refreshOnMainThread() {
        let currentWindow = window
        let screen = currentWindow?.screen
        let current = Float(max(
            1.0,
            screen?.maximumExtendedDynamicRangeColorComponentValue ?? 1.0
        ))
        let potential = Float(max(
            1.0,
            screen?.maximumPotentialExtendedDynamicRangeColorComponentValue ?? 1.0
        ))
        let refresh = max(0, screen?.maximumFramesPerSecond ?? 0)

        lock.lock()
        currentHeadroom = current.isFinite ? current : 1.0
        potentialHeadroom = potential.isFinite ? potential : 1.0
        maximumFramesPerSecond = refresh
        refreshScheduled = false
        lastRefreshUptime = ProcessInfo.processInfo.systemUptime
        lock.unlock()

        if let currentWindow {
            MetallumExtendedProMotionSchedulerRegistry.shared.update(window: currentWindow)
        }
    }
}

@_cdecl("metallum_create_system_default_device")
public func metallum_create_system_default_device() -> UnsafeMutableRawPointer? {
    return autoreleasepool {
        retainedPointer(MTLCreateSystemDefaultDevice())
    }
}

@_cdecl("metallum_copy_device_name")
public func metallum_copy_device_name(
    _ device: MTLDevice,
    _ output: UnsafeMutablePointer<CChar>?,
    _ capacity: Int64
) -> Int32 {
    return autoreleasepool {
        guard let output, capacity > 0 else {
            return 1
        }
        let maxLength = Int(capacity - 1)
        let bytes = Array(device.name.utf8.prefix(maxLength))
        for i in 0..<bytes.count {
            output[i] = CChar(bitPattern: bytes[i])
        }
        output[bytes.count] = 0
        return 0
    }
}

@_cdecl("metallum_NSWindow_backingScaleFactor")
public func metallum_NSWindow_backingScaleFactor(_ window: NSWindow) -> Double {
    Double(window.backingScaleFactor)
}

@_cdecl("metallum_create_edr_monitor")
public func metallum_create_edr_monitor(_ window: NSWindow) -> UnsafeMutableRawPointer? {
    retainedPointer(MetallumEdrMonitor(window: window))
}

@_cdecl("metallum_EDRMonitor_query")
public func metallum_EDRMonitor_query(
    _ rawMonitor: UnsafeMutableRawPointer?
) -> UInt64 {
    guard let rawMonitor else {
        return UInt64(Float(1.0).bitPattern)
            | (UInt64(Float(1.0).bitPattern) << 32)
    }

    let monitor = Unmanaged<MetallumEdrMonitor>
        .fromOpaque(rawMonitor)
        .takeUnretainedValue()
    let snapshot = monitor.snapshot()
    return UInt64(snapshot.current.bitPattern)
        | (UInt64(snapshot.potential.bitPattern) << 32)
}

private let rendererCapabilityMetal3Base: UInt64 = 1 << 0
private let rendererCapabilityMetal4OsApi: UInt64 = 1 << 1
private let rendererCapabilityMetal4GpuFamily: UInt64 = 1 << 2
private let rendererCapabilityMetal4Core: UInt64 = 1 << 3
private let rendererCapabilityMetal4Compiler: UInt64 = 1 << 4
private let rendererCapabilityMetal4CommandLifecycle: UInt64 = 1 << 5
private let rendererCapabilityMetal4ArgumentTables: UInt64 = 1 << 6
private let rendererCapabilityMetal4ExplicitBarriers: UInt64 = 1 << 7
private let rendererCapabilityMetalFxSpatial: UInt64 = 1 << 8
private let rendererCapabilityMetalFxTemporal: UInt64 = 1 << 9
private let rendererCapabilityMetalFxFrameInterpolation: UInt64 = 1 << 10
private let rendererCapabilityMetalFxTemporalMetal4: UInt64 = 1 << 11
private let rendererCapabilityMetalFxFrameInterpolationMetal4: UInt64 = 1 << 12
private let rendererCapabilityRequiredTextureFormatsUsages: UInt64 = 1 << 13
private let rendererCapabilityDisplayRefresh: UInt64 = 1 << 14
private let rendererCapabilityDisplayHeadroom: UInt64 = 1 << 15
private let rendererCapabilityTemporalProfile: UInt64 = 1 << 16
private let rendererCapabilityFrameInterpolationProfile: UInt64 = 1 << 17
private let rendererCapabilitySpatialFrameInterpolationProfile: UInt64 = 1 << 18
private let rendererCapabilityTemporalProfileEligible: UInt64 = 1 << 19
private let rendererCapabilityFixedTemporalInterpolationEligible: UInt64 = 1 << 20
private let rendererCapabilitySpatialInterpolationEligible: UInt64 = 1 << 21
private let rendererCapabilityDynamicTemporalInterpolationEligible: UInt64 = 1 << 22
private let rendererCapabilityTemporalFortyPercent: UInt64 = 1 << 23
private let rendererCapabilityRefreshShift: UInt64 = 48

func rendererCapabilityReport(_ snapshot: UInt64) -> [String: Bool] {
    [
        "metal3_base": snapshot & rendererCapabilityMetal3Base != 0,
        "metal4_os_api": snapshot & rendererCapabilityMetal4OsApi != 0,
        "metal4_gpu_family": snapshot & rendererCapabilityMetal4GpuFamily != 0,
        "metal4_core": snapshot & rendererCapabilityMetal4Core != 0,
        "metal4_compiler": snapshot & rendererCapabilityMetal4Compiler != 0,
        "metal4_command_lifecycle": snapshot & rendererCapabilityMetal4CommandLifecycle != 0,
        "metal4_argument_tables": snapshot & rendererCapabilityMetal4ArgumentTables != 0,
        "metal4_explicit_barriers": snapshot & rendererCapabilityMetal4ExplicitBarriers != 0,
        "metalfx_spatial": snapshot & rendererCapabilityMetalFxSpatial != 0,
        "metalfx_temporal": snapshot & rendererCapabilityMetalFxTemporal != 0,
        "metalfx_frame_interpolation": snapshot & rendererCapabilityMetalFxFrameInterpolation != 0,
        "metalfx_temporal_metal4": snapshot & rendererCapabilityMetalFxTemporalMetal4 != 0,
        "metalfx_frame_interpolation_metal4": snapshot
            & rendererCapabilityMetalFxFrameInterpolationMetal4 != 0,
        "required_texture_formats_usages": snapshot
            & rendererCapabilityRequiredTextureFormatsUsages != 0,
        "display_refresh": snapshot & rendererCapabilityDisplayRefresh != 0,
        "display_headroom": snapshot & rendererCapabilityDisplayHeadroom != 0,
        "temporal_diagnostic_profile": snapshot & rendererCapabilityTemporalProfile != 0,
        "frame_interpolation_fixed_temporal_profile": snapshot
            & rendererCapabilityFrameInterpolationProfile != 0,
        "frame_interpolation_spatial_profile": snapshot
            & rendererCapabilitySpatialFrameInterpolationProfile != 0,
        "temporal_diagnostic_profile_eligible": snapshot & rendererCapabilityTemporalProfileEligible != 0,
        "frame_interpolation_fixed_temporal_profile_eligible": snapshot
            & rendererCapabilityFixedTemporalInterpolationEligible != 0,
        "frame_interpolation_spatial_profile_eligible": snapshot
            & rendererCapabilitySpatialInterpolationEligible != 0
    ]
}

private func supportsRendererTextureFormatUsageProfile(_ device: MTLDevice) -> Bool {
    func supports(_ format: MTLPixelFormat, _ usage: MTLTextureUsage) -> Bool {
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: format,
            width: 1,
            height: 1,
            mipmapped: false
        )
        descriptor.storageMode = .private
        descriptor.usage = usage
        return device.makeTexture(descriptor: descriptor) != nil
    }

    let colorUsage: MTLTextureUsage = [.shaderRead, .shaderWrite, .renderTarget]
    return supports(.rgba16Float, colorUsage)
        && supports(.rg16Float, colorUsage)
        && supports(.r8Unorm, colorUsage)
        && supports(.depth32Float, [.shaderRead, .renderTarget])
}

private func supportsTemporalInputContentScale(_ device: MTLDevice, maximumOutputToInput: Float = 2.0) -> Bool {
    guard #available(macOS 14.4, *) else { return false }

    let supportedMinimum = MTLFXTemporalScalerDescriptor
        .supportedInputContentMinScale(device: device)
    let supportedMaximum = MTLFXTemporalScalerDescriptor
        .supportedInputContentMaxScale(device: device)
    return supportedMinimum.isFinite && supportedMaximum.isFinite
        && supportedMinimum <= 1.0 && supportedMaximum >= maximumOutputToInput
        && supportedMinimum <= supportedMaximum
}

@_cdecl("metallum_renderer_capabilities_v1")
public func metallum_renderer_capabilities_v1(
    _ device: MTLDevice,
    _ rawMonitor: UnsafeMutableRawPointer?
) -> UInt64 {
    autoreleasepool {
        var snapshot = rendererCapabilityMetal3Base

        let spatialSupported = MTLFXSpatialScalerDescriptor.supportsDevice(device)
        let temporalSupported = MTLFXTemporalScalerDescriptor.supportsDevice(device)
        let formatsSupported = supportsRendererTextureFormatUsageProfile(device)
        if spatialSupported {
            snapshot |= rendererCapabilityMetalFxSpatial
        }
        if temporalSupported {
            snapshot |= rendererCapabilityMetalFxTemporal
        }
        if formatsSupported {
            snapshot |= rendererCapabilityRequiredTextureFormatsUsages
        }
        // MetalFX factories can compile effects and block on ANE work. At
        // discovery time report eligibility only. The render thread creates
        // and validates the exact requested workspace at runtime.
        let temporalProfileEligible = temporalSupported && formatsSupported
            && supportsTemporalInputContentScale(device)
        if temporalProfileEligible {
            snapshot |= rendererCapabilityTemporalProfileEligible
            if supportsTemporalInputContentScale(device, maximumOutputToInput: 2.5) {
                snapshot |= rendererCapabilityTemporalFortyPercent
            }
        }

        if #available(macOS 26.0, *) {
            snapshot |= rendererCapabilityMetal4OsApi
            if device.supportsFamily(.metal4) {
                snapshot |= rendererCapabilityMetal4GpuFamily
                    | rendererCapabilityMetal4Core
                    | rendererCapabilityMetal4CommandLifecycle
                    | rendererCapabilityMetal4ArgumentTables
                    | rendererCapabilityMetal4ExplicitBarriers
                do {
                    _ = try device.makeCompiler(descriptor: MTL4CompilerDescriptor())
                    snapshot |= rendererCapabilityMetal4Compiler
                } catch {
                    // Compiler support stays independently unavailable.
                }
            }
            if MTLFXFrameInterpolatorDescriptor.supportsDevice(device) {
                snapshot |= rendererCapabilityMetalFxFrameInterpolation
                if temporalProfileEligible {
                    snapshot |= rendererCapabilityFixedTemporalInterpolationEligible
                    if metallumDynamicTemporalFrameInterpolationContentAvailable() {
                        snapshot |= rendererCapabilityDynamicTemporalInterpolationEligible
                    }
                }
                if spatialSupported && formatsSupported {
                    snapshot |= rendererCapabilitySpatialInterpolationEligible
                }
            }
            if MTLFXTemporalScalerDescriptor.supportsMetal4FX(device) {
                snapshot |= rendererCapabilityMetalFxTemporalMetal4
            }
            if MTLFXFrameInterpolatorDescriptor.supportsMetal4FX(device) {
                snapshot |= rendererCapabilityMetalFxFrameInterpolationMetal4
            }
        }

        var refresh = 0
        var currentHeadroom: Float = 1.0
        var potentialHeadroom: Float = 1.0
        if let rawMonitor {
            let monitor = Unmanaged<MetallumEdrMonitor>
                .fromOpaque(rawMonitor)
                .takeUnretainedValue()
            let display = monitor.snapshot()
            refresh = max(0, min(1_000, display.maximumFramesPerSecond))
            currentHeadroom = display.current
            potentialHeadroom = display.potential
            snapshot |= rendererCapabilityDisplayHeadroom
            if refresh > 0 {
                snapshot |= rendererCapabilityDisplayRefresh
            }
        }
        if refresh > 0 {
            snapshot |= UInt64(refresh) << rendererCapabilityRefreshShift
        }

        NativeState.rendererCapabilitySnapshotV1 = snapshot
        NativeState.rendererDisplayMaximumFramesPerSecond = refresh
        NativeState.rendererDisplayCurrentHeadroom = currentHeadroom
        NativeState.rendererDisplayPotentialHeadroom = potentialHeadroom
        return snapshot
    }
}

@_cdecl("metallum_create_metal_layer")
public func metallum_create_metal_layer(
    _ device: MTLDevice,
    _ contentsScale: Double
) -> UnsafeMutableRawPointer? {
    let layer = CAMetalLayer()
    layer.device = device
    layer.framebufferOnly = true
    layer.isOpaque = true
    layer.contentsScale = CGFloat(contentsScale)
    return retainedPointer(layer)
}

@_cdecl("metallum_NSView_setMetalLayer")
public func metallum_NSView_setMetalLayer(
    _ view: NSView,
    _ layer: CAMetalLayer
) {
    if let previousLayer = view.layer as? CAMetalLayer, previousLayer !== layer {
        MetallumCompletedDrawablePresenter.shared.invalidate(layer: previousLayer)
    }
    view.wantsLayer = true
    view.layer = layer
    MetallumExtendedProMotionSchedulerRegistry.shared.bind(layer: layer, view: view)
}

@_cdecl("metallum_NSView_clearLayer")
public func metallum_NSView_clearLayer(_ view: NSView) {
    if let layer = view.layer as? CAMetalLayer {
        MetallumCompletedDrawablePresenter.shared.invalidate(layer: layer)
        MetallumExtendedProMotionSchedulerRegistry.shared.unbind(layer: layer)
    } else {
        MetallumExtendedProMotionSchedulerRegistry.shared.unbind(view: view)
    }
    view.layer = nil
    view.wantsLayer = false
}

@inline(__always)
private func sanitizedLayerContentsHeadroom(_ contentHeadroom: Float) -> CGFloat {
    let finiteHeadroom = contentHeadroom.isFinite ? contentHeadroom : 1.0
    return CGFloat(min(max(finiteHeadroom, 1.0), 8.0))
}

@_cdecl("metallum_update_layer_contents_headroom")
public func metallum_update_layer_contents_headroom(
    _ layer: CAMetalLayer,
    _ contentHeadroom: Float
) -> Int32 {
    if #available(macOS 26.0, *) {
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        layer.contentsHeadroom = sanitizedLayerContentsHeadroom(contentHeadroom)
        CATransaction.commit()
    }
    return 1
}

@_cdecl("metallum_configure_layer")
public func metallum_configure_layer(
    _ layer: CAMetalLayer,
    _ width: Double,
    _ height: Double,
    _ immediatePresentMode: Int32,
    _ outputMode: Int32,
    _ contentHeadroom: Float
) -> Int32 {
    guard width > 0.0, height > 0.0, (0...2).contains(outputMode) else {
        return 0
    }

    let useEdr = outputMode != 0
    let colorSpace = CGColorSpace(name: useEdr
        ? CGColorSpace.extendedLinearSRGB
        : CGColorSpace.sRGB)
    guard colorSpace != nil else {
        return 0
    }

    let nextPixelFormat: MTLPixelFormat = outputMode != 0 ? .rgba16Float : .bgra8Unorm
    let nextDisplaySyncEnabled = immediatePresentMode == 0
    if abs(layer.drawableSize.width - CGFloat(width)) >= 0.5
        || abs(layer.drawableSize.height - CGFloat(height)) >= 0.5
        || layer.pixelFormat != nextPixelFormat
        || layer.displaySyncEnabled != nextDisplaySyncEnabled {
        MetallumCompletedDrawablePresenter.shared.invalidate(layer: layer)
        // Configuration changes are renderer-generation boundaries for fixed
        // FI rings.  Keep an active pair ordered while closing new admission.
        metallumInvalidateFrameInterpolationForLayerMutation(layer)
    }

    CATransaction.begin()
    CATransaction.setDisableActions(true)
    layer.isOpaque = true
    layer.opacity = 1.0
    layer.pixelFormat = nextPixelFormat
    layer.colorspace = colorSpace
    layer.edrMetadata = nil
    if #available(macOS 26.0, *) {
        layer.preferredDynamicRange = useEdr ? .high : .standard
        layer.contentsHeadroom = useEdr
            ? sanitizedLayerContentsHeadroom(contentHeadroom)
            : 1.0
        layer.wantsExtendedDynamicRangeContent = false
    } else {
        layer.wantsExtendedDynamicRangeContent = useEdr
    }
    if #available(macOS 15.0, *) {
        layer.toneMapMode = .never
    }
    layer.drawableSize = CGSize(width: width, height: height)
    layer.allowsNextDrawableTimeout = true
    layer.presentsWithTransaction = false
    layer.displaySyncEnabled = nextDisplaySyncEnabled
    MetallumExtendedProMotionSchedulerRegistry.shared.scheduler(for: layer)
        .updateDisplaySyncEnabled(layer.displaySyncEnabled)
    CATransaction.commit()
    return 1
}

@_cdecl("metallum_fullscreen_create")
public func metallum_fullscreen_create(
    _ rawWindow: UnsafeMutableRawPointer?,
    _ rawLayer: UnsafeMutableRawPointer?
) -> UnsafeMutableRawPointer? {
    guard let rawWindow, let rawLayer else {
        return nil
    }

    let window = Unmanaged<NSWindow>.fromOpaque(rawWindow).takeUnretainedValue()
    let layer = Unmanaged<CAMetalLayer>.fromOpaque(rawLayer).takeUnretainedValue()

    let coordinator = MetallumFullscreenCoordinator(window: window, layer: layer)
    return Unmanaged.passRetained(coordinator).toOpaque()
}

@_cdecl("metallum_fullscreen_set")
public func metallum_fullscreen_set(
    _ rawCoordinator: UnsafeMutableRawPointer?,
    _ enabled: Int32
) -> Int32 {
    guard let rawCoordinator else {
        return 0
    }

    let coordinator = Unmanaged<MetallumFullscreenCoordinator>.fromOpaque(rawCoordinator).takeUnretainedValue()
    coordinator.setFullscreen(enabled != 0)
    return 1
}

@_cdecl("metallum_fullscreen_toggle")
public func metallum_fullscreen_toggle(
    _ rawCoordinator: UnsafeMutableRawPointer?
) -> Int32 {
    guard let rawCoordinator else {
        return 0
    }

    let coordinator = Unmanaged<MetallumFullscreenCoordinator>.fromOpaque(rawCoordinator).takeUnretainedValue()
    coordinator.toggleFullscreen()
    return 1
}

@_cdecl("metallum_fullscreen_query")
public func metallum_fullscreen_query(
    _ rawCoordinator: UnsafeMutableRawPointer?
) -> UInt64 {
    guard let rawCoordinator else {
        return 0
    }

    let coordinator = Unmanaged<MetallumFullscreenCoordinator>.fromOpaque(rawCoordinator).takeUnretainedValue()
    return coordinator.encodedSnapshot()
}

@_cdecl("metallum_fullscreen_release")
public func metallum_fullscreen_release(
    _ rawCoordinator: UnsafeMutableRawPointer?
) {
    guard let rawCoordinator else {
        return
    }

    Unmanaged<MetallumFullscreenCoordinator>.fromOpaque(rawCoordinator).release()
}
