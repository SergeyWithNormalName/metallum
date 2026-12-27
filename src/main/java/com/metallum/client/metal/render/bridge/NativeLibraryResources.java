package com.metallum.client.metal.render.bridge;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import java.lang.foreign.Arena;
import java.lang.foreign.SymbolLookup;

/** Stage the dylib and shader resources together for the lifetime of the process. */
final class NativeLibraryResources {
    private NativeLibraryResources() {}

    private static final String RESOURCE_PATH = "/natives/macos/libmetallum.dylib";
    private static final String BUILTIN_LIBRARY_RESOURCE_PATH = "/natives/macos/metallum.metallib";
    private static final String[] BUILTIN_SHADER_RESOURCE_PATHS = {
            "/natives/macos/shaders/MetallumPresent.metal",
            "/natives/macos/shaders/MetallumStylePreview.metal",
            "/natives/macos/shaders/MetallumColorGradingCommon.metalh",
            "/natives/macos/shaders/MetallumHdrEffects.metal",
            "/natives/macos/shaders/MetallumClear.metal",
            "/natives/macos/shaders/MetallumSodiumLightPatch.metal",
            "/natives/macos/shaders/MetallumTemporalDiagnostics.metal",
            "/natives/macos/shaders/MetallumClusterBuild.metal",
            "/natives/macos/shaders/MetallumVoxelOccupancy.metal",
            "/natives/macos/shaders/MetallumDynamicVoxelShadow.metal",
            "/natives/macos/shaders/MetallumGiField.metal",
            "/natives/macos/shaders/MetallumGiTransport.metal",
            "/natives/macos/shaders/MetallumRadianceClipmap.metal",
            "/natives/macos/shaders/MetallumReflectionHiZ.metal"
    };

    static SymbolLookup load() throws IOException {
        Path tempDirectory = Files.createTempDirectory("metallum-native-");
        tempDirectory.toFile().deleteOnExit();
        Path shaderDirectory = Files.createDirectories(tempDirectory.resolve("shaders"));
        shaderDirectory.toFile().deleteOnExit();

        Path tempLib = tempDirectory.resolve("libmetallum.dylib");
        tempLib.toFile().deleteOnExit();
        copyRequiredResource(RESOURCE_PATH, tempLib);

        stageOptionalResource(BUILTIN_LIBRARY_RESOURCE_PATH, tempDirectory);
        // The optional compute path can compile its queue kernels from source.
        stageOptionalResource("/natives/macos/shaders/MetallumSparseSolid.metal", shaderDirectory);
        // Native terrain is specialized on demand, after device warmup.
        stageOptionalResource("/natives/macos/shaders/MetallumTerrainEntries.metal", shaderDirectory);
        stageOptionalResource("/natives/macos/shaders/MetallumTerrainOpaque.metal", shaderDirectory);
        stageOptionalResource("/natives/macos/shaders/MetallumTerrainTranslucent.metal", shaderDirectory);
        stageOptionalResource("/natives/macos/shaders/MetallumTerrainShadowCaster.metal", shaderDirectory);
        stageOptionalResource("/natives/macos/shaders/MetallumTerrainSparse.metal", shaderDirectory);
        for (String shaderResourcePath : BUILTIN_SHADER_RESOURCE_PATHS) {
            Path shaderPath = shaderDirectory.resolve(Path.of(shaderResourcePath).getFileName());
            copyRequiredResource(shaderResourcePath, shaderPath);
            shaderPath.toFile().deleteOnExit();
        }

        return SymbolLookup.libraryLookup(tempLib, Arena.global());
    }

    private static void stageOptionalResource(String resourcePath, Path directory) throws IOException {
        Path destination = directory.resolve(Path.of(resourcePath).getFileName());
        if (copyOptionalResource(resourcePath, destination)) {
            destination.toFile().deleteOnExit();
        }
    }

    private static void copyRequiredResource(final String resourcePath, final Path destination) throws IOException {
        if (!copyOptionalResource(resourcePath, destination)) {
            throw new IllegalStateException("Missing native resource: " + resourcePath);
        }
    }

    private static boolean copyOptionalResource(final String resourcePath, final Path destination) throws IOException {
        try (InputStream stream = MetalNativeBridge.class.getResourceAsStream(resourcePath)) {
            if (stream == null) {
                return false;
            }
            Files.copy(stream, destination, StandardCopyOption.REPLACE_EXISTING);
            return true;
        }
    }
}
