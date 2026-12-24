package com.metallum.client.renderer.terrain;

import com.metallum.client.compat.vanilla.VanillaTerrainBackend;
import com.metallum.client.metal.render.MetalDevice;
import net.fabricmc.loader.api.FabricLoader;

import java.util.Optional;

/** Startup contract shared by terrain renderers. */
public interface TerrainBackendBridge {
    boolean usesNativeAdvancedTerrainSources();

    boolean preflight(MetalDevice device);

    default void finishReflectionCapture() {}

    default boolean usesVanillaVertexMetadata() {
        return false;
    }

    default boolean usesCompactPositionCarrier() {
        return false;
    }

    static Optional<TerrainBackendBridge> installed() {
        return Installed.BACKEND;
    }

    final class Installed {
        private static final Optional<TerrainBackendBridge> BACKEND = load();

        private Installed() {}

        private static Optional<TerrainBackendBridge> load() {
            FabricLoader loader = FabricLoader.getInstance();
            if (!loader.isModLoaded("sodium")) {
                return Optional.of(new VanillaTerrainBackend());
            }
            return loader.getEntrypoints("metallum:terrain_backend", TerrainBackendBridge.class)
                    .stream().findFirst();
        }
    }
}
