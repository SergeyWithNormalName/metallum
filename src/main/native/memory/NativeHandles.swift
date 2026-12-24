import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

@inline(__always)
func retainedPointer(_ object: AnyObject?) -> UnsafeMutableRawPointer? {
    guard let object else {
        return nil
    }
    return UnsafeMutableRawPointer(Unmanaged.passRetained(object).toOpaque())
}

@inline(__always)
func unretainedPointer(_ object: AnyObject?) -> UnsafeMutableRawPointer? {
    guard let object else {
        return nil
    }
    return UnsafeMutableRawPointer(Unmanaged.passUnretained(object).toOpaque())
}

@inline(__always)
func objectAddress(_ object: AnyObject) -> UInt {
    UInt(bitPattern: Unmanaged.passUnretained(object).toOpaque())
}

/// Owns a strong, address-keyed reference for every MTLBuffer exported through the C ABI.
///
/// Java intentionally carries Objective-C objects as raw addresses. Accepting one of those
/// addresses as a typed MTLBuffer argument makes Swift retain/dereference it before the function
/// body can reject a stale handle. Resolve raw buffer handles through this registry instead so an
/// already-released address fails closed without entering Metal or AGX.
final class MetallumBufferHandleRegistry: @unchecked Sendable {
    static let shared = MetallumBufferHandleRegistry()

    private let lock = NSLock()
    private var buffers: [UInt: MTLBuffer] = [:]
    private var rejectedUseCount: UInt64 = 0
    private var loggedFirstRejectedUse = false

    private init() {
    }

    func register(_ buffer: MTLBuffer) {
        let address = objectAddress(buffer)
        lock.lock()
        precondition(buffers[address] == nil, "MTLBuffer handle was registered twice")
        buffers[address] = buffer
        lock.unlock()
    }

    func resolve(_ pointer: UnsafeMutableRawPointer?) -> MTLBuffer? {
        guard let pointer else { return nil }
        lock.lock()
        let buffer = buffers[UInt(bitPattern: pointer)]
        lock.unlock()
        return buffer
    }

    func resolveForEncoding(_ pointer: UnsafeMutableRawPointer?) -> MTLBuffer? {
        guard let pointer else {
            recordRejectedUse()
            return nil
        }

        lock.lock()
        let buffer = buffers[UInt(bitPattern: pointer)]
        lock.unlock()
        if buffer == nil {
            recordRejectedUse()
        }
        return buffer
    }

    @discardableResult
    func unregister(_ pointer: UnsafeMutableRawPointer?) -> Bool {
        guard let pointer else { return false }
        lock.lock()
        let removed = buffers.removeValue(forKey: UInt(bitPattern: pointer))
        lock.unlock()
        return withExtendedLifetime(removed) { removed != nil }
    }

    func isLive(_ pointer: UnsafeMutableRawPointer?) -> Bool {
        resolve(pointer) != nil
    }

    private func recordRejectedUse() {
        var shouldLog = false
        lock.lock()
        rejectedUseCount &+= 1
        if !loggedFirstRejectedUse {
            loggedFirstRejectedUse = true
            shouldLog = true
        }
        lock.unlock()
        if shouldLog {
            NSLog(
                "[metallum] Rejected GPU encoding because an MTLBuffer handle was no longer live"
            )
        }
    }
}

@inline(__always)
func indexBufferRangeIsValid(
    _ buffer: MTLBuffer,
    offset: Int,
    count: Int,
    stride: Int
) -> Bool {
    guard offset >= 0, count >= 0, stride > 0 else { return false }
    let (byteCount, countOverflow) = count.multipliedReportingOverflow(by: stride)
    guard !countOverflow else { return false }
    let (end, endOverflow) = offset.addingReportingOverflow(byteCount)
    return !endOverflow && end <= buffer.length
}

func textureSliceCount(_ texture: MTLTexture) -> Int {
    switch texture.textureType {
    case .type2DArray:
        return max(texture.arrayLength, 1)
    case .typeCube:
        return 6
    case .typeCubeArray:
        return max(texture.arrayLength, 1) * 6
    default:
        return 1
    }
}

func stencilPixelFormat(for depthFormat: MTLPixelFormat) -> MTLPixelFormat {
    switch depthFormat {
    case .depth24Unorm_stencil8, .depth32Float_stencil8:
        return depthFormat
    default:
        return .invalid
    }
}

func makeClearColor(red: Float, green: Float, blue: Float, alpha: Float) -> MTLClearColor {
    MTLClearColor(red: Double(red), green: Double(green), blue: Double(blue), alpha: Double(alpha))
}

func stringFromOptionalCString(_ pointer: UnsafePointer<CChar>?) -> String? {
    guard let pointer else {
        return nil
    }
    let value = String(cString: pointer)
    return value.isEmpty ? nil : value
}

@_cdecl("metallum_release_object")
public func metallum_release_object(_ obj: UnsafeMutableRawPointer?) {
    autoreleasepool {
        guard let obj else { return }
        MetallumBufferHandleRegistry.shared.unregister(obj)
        BindingResourceRegistry.shared.unregister(obj)
        let object = Unmanaged<AnyObject>.fromOpaque(obj).takeUnretainedValue()
        if let commandBuffer = object as? MTLCommandBuffer {
            MetallumGpuTimingCoordinator.shared.abandon(commandBuffer)
        }
        Unmanaged<AnyObject>.fromOpaque(obj).release()
    }
}

@_cdecl("metallum_buffer_handle_is_live")
public func metallum_buffer_handle_is_live(_ obj: UnsafeMutableRawPointer?) -> Int32 {
    MetallumBufferHandleRegistry.shared.isLive(obj) ? 1 : 0
}

@_cdecl("metallum_get_buffer_contents")
public func metallum_get_buffer_contents(_ buffer: MTLBuffer) -> UnsafeMutableRawPointer? {
    return autoreleasepool {
        buffer.contents()
    }
}
