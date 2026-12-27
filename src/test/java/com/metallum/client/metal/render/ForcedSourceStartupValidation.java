package com.metallum.client.metal.render;

import com.metallum.client.metal.render.bridge.MetalNativeBridge;

import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.Path;

/** Exercises the production extraction path with an absent or incomplete Metal library. */
public final class ForcedSourceStartupValidation {
    private ForcedSourceStartupValidation() {
    }

    public static void main(final String[] args) throws Exception {
        boolean partial = args.length == 1;
        if (partial) {
            var resource = MetalNativeBridge.class.getResource("/natives/macos/metallum.metallib");
            require(resource != null && Files.isSameFile(Path.of(resource.toURI()), Path.of(args[0])),
                    "The partial test library did not take precedence on the classpath");
        }
        MemorySegment device = MetalNativeBridge.metallum_create_system_default_device();
        require(!MetalNativeBridge.isNullHandle(device), "Metal device is unavailable");
        try {
            int status = MetalNativeBridge.metallum_init_pipelines(device);
            require(status == (partial ? 1 : 2),
                    "Unexpected Metal mode during base device warmup: " + status);
            // Device warmup alone does not try any of the native terrain functions used on world load.
            terrainFunction(device, "terrain_vertex_sodium", 0);
            terrainFunction(device, "terrain_vertex_vanilla", 0);
            terrainFunction(device, "terrain_fragment_opaque", 0);
            terrainFunction(device, "terrain_fragment_opaque", 1);
            terrainFunction(device, "terrain_fragment_translucent_dual", 2);
            terrainFunction(device, "terrain_fragment_translucent_reactive", 2);
            terrainFunction(device, "terrain_fragment_hiz_water", 2);
            terrainFunction(device, "terrain_fragment_hiz_opaque", 0);
            terrainFunction(device, "terrain_shadow_vertex_sodium", 1);
            terrainFunction(device, "terrain_shadow_fragment", 1);
            terrainFunction(device, "terrain_tile_lighting_vertex", 0);
            terrainFunction(device, "terrain_tile_lighting_fragment", 0);
            terrainFunction(device, "terrain_sparse_evaluate", 0);
            System.out.println((partial ? "Partial-library" : "Forced-source")
                    + " Java/FFM/native startup validation passed");
        } finally {
            MetalNativeBridge.metallum_release_device_caches(device);
            MetalNativeBridge.metallum_release_object(device);
        }
    }

    private static void terrainFunction(MemorySegment device, String name, int pass) {
        MemorySegment function = MetalNativeBridge.createTerrainShaderFunction(
                device, name, 0, pass, pass == 2 ? 3 : 0);
        require(!MetalNativeBridge.isNullHandle(function), "Missing terrain source fallback for " + name);
        MetalNativeBridge.metallum_release_object(function);
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
