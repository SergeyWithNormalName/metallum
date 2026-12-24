import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

/// G0's OFF packet remains the exact schema-v1 all-zero baseline. Active G3
/// publishes schema v2; an attached frozen G4 field extends the same owner to
/// schema v3. The sole mutable publisher is an opaque G3 context token, so the
/// diagnostic transport cannot steal ownership or make ordinary rendering
/// accidentally report production GI as enabled.
private final class MetallumGlobalIlluminationTelemetryOwnerV1 {
    private let lock = NSLock()
    private var activeToken: UInt64 = 0
    private var nextToken: UInt64 = 1
    private var latest: [String: Any]

    init() {
        latest = Self.offReport()
    }

    private static func offReport() -> [String: Any] {
        [
        "contract_version": 1,
        "mode": "off",
        "resource_count": 0,
        "pass_count": 0,
        "binding_count": 0,
        "shader_symbol_count": 0,
        "allocated_bytes": 0,
        "resident_bytes": 0,
        "valid_probes": 0,
        "unknown_probes": 0,
        "dirty_queued_total": 0,
        "dirty_completed_total": 0,
        "dirty_discarded_total": 0,
        "dirty_pending": 0,
        "injection_dispatches": 0,
        "transport_dispatches": 0,
        "source_epoch": 0,
        "probe_epoch": 0,
        "field_epoch": 0,
        "stale_cell_rejects": 0,
        "reset_reasons": [
            "none": 0,
            "world_change": 0,
            "teleport": 0,
            "scroll": 0,
            "source_epoch": 0,
            "explicit": 0,
            "device_reset": 0
        ],
        "fallback_reasons": [
            "none": 0,
            "disabled": 0,
            "unavailable": 0,
            "invalid_input": 0,
            "stale_data": 0,
            "budget": 0,
            "native_failure": 0
        ]
        ]
    }

    func activate() -> UInt64 {
        lock.lock()
        let token = nextToken
        nextToken &+= 1
        if nextToken == 0 { nextToken = 1 }
        activeToken = token
        latest = Self.offReport()
        latest["mode"] = "active"
        lock.unlock()
        return token
    }

    func publish(token: UInt64, report: [String: Any]) {
        lock.lock()
        if activeToken == token {
            latest = report
        }
        lock.unlock()
    }

    func deactivate(token: UInt64) {
        lock.lock()
        if activeToken == token {
            activeToken = 0
            latest = Self.offReport()
        }
        lock.unlock()
    }

    func snapshot() -> [String: Any] {
        lock.lock()
        let report = latest
        lock.unlock()
        return report
    }
}

enum MetallumGlobalIlluminationTelemetryV1 {
    private static let owner = MetallumGlobalIlluminationTelemetryOwnerV1()

    static var report: [String: Any] { owner.snapshot() }
    static func activate() -> UInt64 { owner.activate() }
    static func publish(token: UInt64, report: [String: Any]) { owner.publish(token: token, report: report) }
    static func deactivate(token: UInt64) { owner.deactivate(token: token) }
}
