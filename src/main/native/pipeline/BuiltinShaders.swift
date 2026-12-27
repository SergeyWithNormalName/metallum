import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

enum MetallumBuiltinShaderSet: String, CaseIterable {
    case present
    case stylePreview
    case hdrEffects
    case clear
    case sodiumLightPatch
    case temporalDiagnostics
    case clusterBuild
    case sparseSolid
    case terrainEntries
    case terrainOpaque
    case terrainTranslucent
    case terrainShadowCaster
    case terrainSparse
    // L5 is optional and deliberately does not participate in base renderer warm-up.
    // A missing voxel metallib/source must fail context creation, never Vanilla/L3/L4.
    case voxelOccupancy
    case dynamicVoxelShadow
    // G1/G2 fields are explicit diagnostic contexts and never participate in startup warm-up.
    case giField
    // G4 is a frozen, private field-only transport experiment. It is resolved only when
    // its explicit context is created and can never make ordinary renderer startup fail.
    case giTransport
    // This is opt-in frozen-prototype work. A missing source/metallib must fail only the
    // prototype context; it must never affect ordinary Advanced startup.
    case radianceClipmap
    case reflectionHiZ

    static let startupMandatory: [Self] = [
        .present, .stylePreview, .hdrEffects, .clear, .sodiumLightPatch, .temporalDiagnostics
    ]

    static let terrain: [Self] = [
        .terrainEntries, .terrainOpaque, .terrainTranslucent, .terrainShadowCaster, .terrainSparse
    ]

    var sourceFileName: String {
        switch self {
        case .present: "MetallumPresent.metal"
        case .stylePreview: "MetallumStylePreview.metal"
        case .hdrEffects: "MetallumHdrEffects.metal"
        case .clear: "MetallumClear.metal"
        case .sodiumLightPatch: "MetallumSodiumLightPatch.metal"
        case .temporalDiagnostics: "MetallumTemporalDiagnostics.metal"
        case .clusterBuild: "MetallumClusterBuild.metal"
        case .sparseSolid: "MetallumSparseSolid.metal"
        case .terrainEntries: "MetallumTerrainEntries.metal"
        case .terrainOpaque: "MetallumTerrainOpaque.metal"
        case .terrainTranslucent: "MetallumTerrainTranslucent.metal"
        case .terrainShadowCaster: "MetallumTerrainShadowCaster.metal"
        case .terrainSparse: "MetallumTerrainSparse.metal"
        case .voxelOccupancy: "MetallumVoxelOccupancy.metal"
        case .dynamicVoxelShadow: "MetallumDynamicVoxelShadow.metal"
        case .giField: "MetallumGiField.metal"
        case .giTransport: "MetallumGiTransport.metal"
        case .radianceClipmap: "MetallumRadianceClipmap.metal"
        case .reflectionHiZ: "MetallumReflectionHiZ.metal"
        }
    }

    var requiredFunctionNames: [String] {
        switch self {
        case .present:
            [
                "metallum_present_vs",
                "metallum_offscreen_vs",
                "metallum_sdr_present_fs",
                "metallum_present_fs",
                "metallum_actual_hdr_present_fs",
                "metallum_actual_hdr_ui_only_fs",
                "metallum_actual_hdr_linear_ui_only_fs",
                "metallum_spatial_world_fs",
                "metallum_actual_spatial_world_fs",
                "metallum_native_world_ui_fs",
                "metallum_actual_native_world_ui_fs",
                "metallum_sdr_graded_present_fs",
                "metallum_graded_present_fs",
                "metallum_actual_graded_present_fs",
                "metallum_spatial_graded_world_fs",
                "metallum_actual_spatial_graded_world_fs",
                "metallum_native_graded_world_ui_fs",
                "metallum_actual_native_graded_world_ui_fs",
                "metallum_spatial_present_fs",
                "metallum_spatial_screenshot_fs",
                "metallum_menu_blur_compose_fs",
                "metallum_menu_blur_fs",
                "metallum_menu_blur_resolve_fs"
            ]
        case .stylePreview:
            [
                "metallum_preview_vs",
                "metallum_style_preview_fs"
            ]
        case .hdrEffects:
            [
                "metallum_hdr_vs",
                "metallum_hdr_extract_fs",
                "metallum_actual_hdr_extract_fs",
                "metallum_hdr_histogram_build",
                "metallum_hdr_histogram_reduce",
                "metallum_actual_hdr_exposure_reduce",
                "metallum_color_grading_auto_exposure_step",
                "metallum_hdr_blur",
                "metallum_hdr_ui_backdrop_fs",
                "metallum_hdr_ui_compare_fs",
                "metallum_hdr_ui_dilate_fs",
                "metallum_god_ray_visibility_fs",
                "metallum_god_ray_visualize_fs"
            ]
        case .clear:
            ["metallum_clear_vs", "metallum_clear_fs"]
        case .sodiumLightPatch:
            ["metallum_sodium_light_legacy_patch"]
        case .temporalDiagnostics:
            [
                "metallum_temporal_diagnostic_vs",
                "metallum_temporal_diagnostic_fs",
                "metallum_temporal_lod_fs",
                "metallum_temporal_mask_first_person",
                "metallum_motion_vector_validate"
            ]
        case .clusterBuild:
            [
                "metallum_cluster_prepare_v1",
                "metallum_cluster_count_v1",
                "metallum_cluster_masks_v1",
                "metallum_cluster_prefix_blocks_v1",
                "metallum_cluster_prefix_groups_v1",
                "metallum_cluster_prefix_add_v1",
                "metallum_cluster_fill_v1"
            ]
        case .sparseSolid:
            ["miss_pack_and_count", "miss_prefix_clusters", "miss_indirect_args",
             "miss_clear_grouped", "miss_scatter_clusters",
             "sparse_solid_live_compose_vs", "sparse_solid_live_compose_fs"]
        // Only the selected backend's terrain entry points are requested at runtime.
        case .terrainEntries:
            ["terrain_vertex_sodium", "terrain_vertex_vanilla", "terrain_vertex_vanilla_packed"]
        case .terrainOpaque:
            ["terrain_fragment_opaque", "terrain_tile_lighting_vertex", "terrain_tile_lighting_fragment"]
        case .terrainTranslucent:
            ["terrain_fragment_translucent_dual", "terrain_fragment_translucent_reactive",
             "terrain_fragment_hiz_water", "terrain_fragment_hiz_opaque"]
        case .terrainShadowCaster:
            ["terrain_shadow_vertex_sodium", "terrain_shadow_vertex_vanilla",
             "terrain_shadow_vertex_vanilla_packed", "terrain_shadow_fragment"]
        case .terrainSparse:
            ["terrain_sparse_evaluate"]
        case .voxelOccupancy:
            [
                "metallum_voxel_apply_v1",
                "metallum_voxel_checksum_v1"
            ]
        case .dynamicVoxelShadow:
            ["metallum_dynamic_voxel_shadow_v1"]
        case .giField:
            [
                "metallum_gi_field_downsample_v1",
                "metallum_gi_semantic_downsample_v1",
                "metallum_gi_direct_clear_v1",
                "metallum_gi_direct_capture_geometry_slice_v1",
                "metallum_gi_direct_geometry_apply_v1",
                "metallum_gi_direct_topology_reset_v1",
                "metallum_gi_direct_inject_v1"
            ]
        case .giTransport:
            [
                "metallum_gi_transport_clear_v1",
                "metallum_gi_transport_jacobi_sh_v1"
            ]
        case .reflectionHiZ:
            ["metallum_reflection_reset", "metallum_reflection_classify", "metallum_reflection_args",
             "metallum_reflection_depth_range", "metallum_reflection_depth_range_reduce", "metallum_reflection_trace",
             "metallum_reflection_water_world", "metallum_reflection_water_screen_resolve",
             "metallum_reflection_compact", "metallum_reflection_miss_reset", "metallum_reflection_miss_args",
             "metallum_reflection_world_fallback",
             "metallum_reflection_tile_vertex", "metallum_reflection_opaque_resolve"]
        case .radianceClipmap:
            ["metallum_radiance_downsample_mip"]
        }
    }
}

enum MetallumBuiltinShaderLibraryMode: String {
    case uninitialized = "UNINITIALIZED"
    case precompiled = "PRECOMPILED"
    case sourceFallback = "SOURCE_FALLBACK"
    case failed = "FAILED"
}

struct MetallumBuiltinShaderSnapshot {
    let mode: MetallumBuiltinShaderLibraryMode
    let sourceCompileCount: Int
    let libraryLoadMilliseconds: Double
    let sourceCompileMilliseconds: Double
    let pipelineWarmupMilliseconds: Double
    let pipelineCount: Int
    let pipelineFailureCount: Int
    let pipelineCacheHitCount: Int
    let pipelineCacheMissCount: Int
    let pipelineCreationsAfterWarmup: Int
    let warmupComplete: Bool
}

final class MetallumBuiltinShaderState {
    let initializationLock = NSLock()
    private let lock = NSLock()
    var precompiledLoadAttempted = false
    var precompiledLibrary: MTLLibrary?
    var precompiledTerrainEntries: Set<String> = []
    var reflectionHiZPipelines: MetallumReflectionHiZPipelines?
    var fallbackLibraries: [MetallumBuiltinShaderSet: MTLLibrary] = [:]
    var mode = MetallumBuiltinShaderLibraryMode.uninitialized
    var sourceCompileCount = 0
    var libraryLoadMilliseconds = 0.0
    var sourceCompileMilliseconds = 0.0
    var pipelineWarmupMilliseconds = 0.0
    var pipelineCount = 0
    var pipelineFailureCount = 0
    var pipelineCacheHitCount = 0
    var pipelineCacheMissCount = 0
    var pipelineCreationsAfterWarmup = 0
    var warmupComplete = false
    var generationWarmupInProgress = false

    func withLock<T>(_ body: () throws -> T) rethrows -> T {
        lock.lock()
        defer { lock.unlock() }
        return try body()
    }

    func snapshot() -> MetallumBuiltinShaderSnapshot {
        withLock {
            MetallumBuiltinShaderSnapshot(
                mode: mode,
                sourceCompileCount: sourceCompileCount,
                libraryLoadMilliseconds: libraryLoadMilliseconds,
                sourceCompileMilliseconds: sourceCompileMilliseconds,
                pipelineWarmupMilliseconds: pipelineWarmupMilliseconds,
                pipelineCount: pipelineCount,
                pipelineFailureCount: pipelineFailureCount,
                pipelineCacheHitCount: pipelineCacheHitCount,
                pipelineCacheMissCount: pipelineCacheMissCount,
                pipelineCreationsAfterWarmup: pipelineCreationsAfterWarmup,
                warmupComplete: warmupComplete
            )
        }
    }
}

func builtinShaderState(device: MTLDevice) -> MetallumBuiltinShaderState {
    let key = objectAddress(device)
    NativeState.builtinShaderStatesLock.lock()
    defer { NativeState.builtinShaderStatesLock.unlock() }
    if let cached = NativeState.builtinShaderStates[key] {
        return cached
    }
    let created = MetallumBuiltinShaderState()
    NativeState.builtinShaderStates[key] = created
    return created
}

func existingBuiltinShaderState(device: MTLDevice) -> MetallumBuiltinShaderState? {
    NativeState.builtinShaderStatesLock.lock()
    defer { NativeState.builtinShaderStatesLock.unlock() }
    return NativeState.builtinShaderStates[objectAddress(device)]
}

func removeBuiltinShaderState(device: MTLDevice) {
    NativeState.builtinShaderStatesLock.lock()
    defer { NativeState.builtinShaderStatesLock.unlock() }
    NativeState.builtinShaderStates.removeValue(forKey: objectAddress(device))
}

func nativeAssetDirectory() -> URL? {
    var info = Dl_info()
    guard dladdr(UnsafeRawPointer(#dsohandle), &info) != 0,
          let imagePath = info.dli_fname else {
        return nil
    }
    return URL(fileURLWithPath: String(cString: imagePath)).deletingLastPathComponent()
}

@discardableResult
func loadPrecompiledBuiltinShaderLibrary(device: MTLDevice) -> MTLLibrary? {
    let state = builtinShaderState(device: device)
    return state.withLock {
        if state.precompiledLoadAttempted {
            return state.precompiledLibrary
        }
        state.precompiledLoadAttempted = true
        guard !NativeState.forceBuiltinShaderSource else {
            state.mode = .sourceFallback
            NSLog("[metallum] Built-in Metal shader source fallback forced for validation")
            return nil
        }
        guard let assetDirectory = nativeAssetDirectory() else {
            state.mode = .sourceFallback
            NSLog("[metallum] Could not resolve the native shader asset directory; using source fallback")
            return nil
        }

        let libraryURL = assetDirectory.appendingPathComponent("metallum.metallib")
        let start = ProcessInfo.processInfo.systemUptime
        do {
            let library = try device.makeLibrary(URL: libraryURL)
            state.libraryLoadMilliseconds = (ProcessInfo.processInfo.systemUptime - start) * 1_000.0
            // Clustered lighting is an optional, lazy Advanced-generation capability. A
            // missing cluster function must not invalidate the base Metal/Vanilla device.
            let requiredNames = MetallumBuiltinShaderSet.startupMandatory
                .flatMap(\.requiredFunctionNames)
            let missingNames = requiredNames.filter { library.makeFunction(name: $0) == nil }
            guard missingNames.isEmpty else {
                state.mode = .sourceFallback
                NSLog(
                    "[metallum] Precompiled Metal library is missing required functions (%@); using source fallback",
                    missingNames.joined(separator: ", ")
                )
                return nil
            }
            library.label = "Metallum built-in precompiled shaders"
            state.precompiledLibrary = library
            state.precompiledTerrainEntries = Set(library.functionNames.filter { $0.hasPrefix("terrain_") })
            state.mode = .precompiled
            NSLog(
                "[metallum] Precompiled Metal library ready in %.3f ms (%d functions)",
                state.libraryLoadMilliseconds,
                requiredNames.count
            )
            return library
        } catch {
            state.libraryLoadMilliseconds = (ProcessInfo.processInfo.systemUptime - start) * 1_000.0
            state.mode = .sourceFallback
            NSLog(
                "[metallum] Failed to load precompiled Metal library at %@: %@; using source fallback",
                libraryURL.path,
                String(describing: error)
            )
            return nil
        }
    }
}

func metallumResolveNativeTerrainShaders(
    device: MTLDevice, entry: String, pairedEntry: String? = nil
) -> MTLLibrary? {
    // Base warm-up can succeed on a library that lacks an optional terrain unit.
    // Resolve a tile pipeline's vertex and fragment functions together.
    if let library = loadPrecompiledBuiltinShaderLibrary(device: device) {
        let state = builtinShaderState(device: device)
        let available = state.withLock {
            state.precompiledTerrainEntries.contains(entry)
                && (pairedEntry.map { state.precompiledTerrainEntries.contains($0) } ?? true)
        }
        if available { return library }
    }
    guard let source = MetallumBuiltinShaderSet.terrain.first(where: {
        $0.requiredFunctionNames.contains(entry)
    }) else {
        NSLog("[metallum] No terrain shader source registered for %@", entry)
        return nil
    }
    do {
        return try resolveBuiltinShaderSource(device: device, shaderSet: source)
    } catch {
        NSLog("[metallum] Failed to load %@ for %@: %@", source.sourceFileName, entry, String(describing: error))
        return nil
    }
}

func metallumResolveSparseSolidShaders(device: MTLDevice) throws -> MTLLibrary {
    try resolveBuiltinShaderLibrary(device: device, shaderSet: .sparseSolid)
}

func resolveBuiltinShaderLibrary(
    device: MTLDevice,
    shaderSet: MetallumBuiltinShaderSet
) throws -> MTLLibrary {
    if let precompiled = loadPrecompiledBuiltinShaderLibrary(device: device) {
        return precompiled
    }
    return try resolveBuiltinShaderSource(device: device, shaderSet: shaderSet)
}

private func resolveBuiltinShaderSource(
    device: MTLDevice, shaderSet: MetallumBuiltinShaderSet
) throws -> MTLLibrary {
    let state = builtinShaderState(device: device)
    return try state.withLock {
        if let cached = state.fallbackLibraries[shaderSet] {
            return cached
        }
        guard let assetDirectory = nativeAssetDirectory() else {
            if shaderSet != .clusterBuild && shaderSet != .sparseSolid {
                state.mode = .failed
            }
            throw NSError(
                domain: "MetallumBuiltinShaders",
                code: 1,
                userInfo: [NSLocalizedDescriptionKey: "Native shader asset directory is unavailable"]
            )
        }
        let sourceURL = assetDirectory
            .appendingPathComponent("shaders", isDirectory: true)
            .appendingPathComponent(shaderSet.sourceFileName)
        var source = try String(contentsOf: sourceURL, encoding: .utf8)
        let includeToken = "#include \"MetallumColorGradingCommon.metalh\""
        if source.contains(includeToken) {
            let commonURL = assetDirectory
                .appendingPathComponent("shaders", isDirectory: true)
                .appendingPathComponent("MetallumColorGradingCommon.metalh")
            let commonSource = try String(contentsOf: commonURL, encoding: .utf8)
            source = source.replacingOccurrences(of: includeToken, with: commonSource)
        }
        let start = ProcessInfo.processInfo.systemUptime
        state.sourceCompileCount += 1
        do {
            let options: MTLCompileOptions?
            if MetallumBuiltinShaderSet.terrain.contains(shaderSet) {
                let terrainOptions = MTLCompileOptions()
                terrainOptions.languageVersion = .version3_1
                options = terrainOptions
            } else {
                options = nil
            }
            let library = try device.makeLibrary(source: source, options: options)
            state.sourceCompileMilliseconds += (ProcessInfo.processInfo.systemUptime - start) * 1_000.0
            library.label = "Metallum built-in \(shaderSet.rawValue) source fallback"
            state.fallbackLibraries[shaderSet] = library
            state.mode = .sourceFallback
            return library
        } catch {
            state.sourceCompileMilliseconds += (ProcessInfo.processInfo.systemUptime - start) * 1_000.0
            if shaderSet != .clusterBuild && shaderSet != .sparseSolid {
                state.mode = .failed
            }
            throw error
        }
    }
}

func recordBuiltinPipelineCreation(
    device: MTLDevice,
    count: Int = 1,
    succeeded: Bool
) {
    let state = builtinShaderState(device: device)
    state.withLock {
        state.pipelineCacheMissCount += count
        if succeeded {
            state.pipelineCount += count
            if state.warmupComplete && !state.generationWarmupInProgress {
                state.pipelineCreationsAfterWarmup += count
            }
        } else {
            state.pipelineFailureCount += 1
        }
    }
}

func builtinShaderInitializationStatus(_ state: MetallumBuiltinShaderState) -> Int32 {
    let snapshot = state.snapshot()
    guard snapshot.pipelineFailureCount == 0, snapshot.pipelineCount >= 5 else {
        return -1
    }
    switch snapshot.mode {
    case .precompiled where snapshot.sourceCompileCount == 0:
        return 1
    case .sourceFallback where snapshot.sourceCompileCount >= MetallumBuiltinShaderSet.startupMandatory.count:
        return 2
    default:
        return -1
    }
}
