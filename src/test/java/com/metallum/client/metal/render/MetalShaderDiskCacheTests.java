package com.metallum.client.metal.render;

import com.mojang.blaze3d.vulkan.VulkanBindGroupLayout;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.vulkan.glsl.GlslCompiler;
import com.mojang.blaze3d.vulkan.glsl.IntermediaryShaderModule;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Integration contract for persistent shaderc SPIR-V entries. */
public final class MetalShaderDiskCacheTests {
    private static final String DEBUG_NAME = "metallum-cache-test.frag";
    private static final String SOURCE = """
            #version 450
            layout(location = 0) in vec2 TexCoord;
            layout(location = 0) out vec4 Color;
            layout(location = 1) out vec4 Glow;
            layout(set = 0, binding = 0) uniform Params { vec4 Tint; } params;
            layout(set = 0, binding = 1) uniform sampler2D Atlas;
            void main() {
                vec4 texel = texture(Atlas, TexCoord) * params.Tint;
                Color = texel;
                Glow = vec4(texel.rgb * 0.25, texel.a);
            }
            """;
    private static final String VERTEX_SOURCE = """
            #version 450
            layout(location = 0) in vec3 Position;
            void main() { gl_Position = vec4(Position, 1.0); }
            """;
    private static final List<String> REBIND_NAMES = List.of("TexCoord");
    private static final List<VulkanBindGroupLayout.Entry> REBIND_LAYOUT = List.of(
            new VulkanBindGroupLayout.Entry(
                    VulkanBindGroupLayout.VulkanBindGroupEntryType.SAMPLED_IMAGE, "Atlas", null),
            new VulkanBindGroupLayout.Entry(
                    VulkanBindGroupLayout.VulkanBindGroupEntryType.UNIFORM_BUFFER, "Params", null)
    );

    private MetalShaderDiskCacheTests() {
    }

    public static void main(final String[] arguments) throws Exception {
        Path temporary = Files.createTempDirectory("metallum-spirv-cache-test");
        try {
            MetalShaderDiskCache cache = new MetalShaderDiskCache(temporary, "test-minecraft-lwjgl-v1");
            cacheKeyIncludesEveryCompilerInput(temporary, cache);
            renderThreadLookupAndPublishRoundTrips(cache);
            fragmentWorkerCompilesWhileRenderThreadCompilesVertex();
            cacheHitSkipsShaderCompilerAndPreservesUnboundModule(cache);
            corruptedAndTruncatedEntriesFallBackToCompiler(cache);
            unavailableCacheDirectoryFallsBackToCompiler(temporary);
            System.out.println("Metallum shader disk cache tests passed");
        } finally {
            deleteTree(temporary);
        }
    }

    private static void fragmentWorkerCompilesWhileRenderThreadCompilesVertex() throws Exception {
        if (!Boolean.parseBoolean(System.getProperty("metallum.shaderPreflight.parallel", "true"))) return;
        try (SodiumPreflightShaderCompiler.Scope ignored = SodiumPreflightShaderCompiler.begin()) {
            require(SodiumPreflightShaderCompiler.isActive(), "preflight scope did not enable shader worker");
            var worker = SodiumPreflightShaderCompiler.submit(
                    DEBUG_NAME + ".parallel", SOURCE, ShaderType.FRAGMENT);
            IntermediaryShaderModule vertex = null;
            IntermediaryShaderModule fragment = null;
            IntermediaryShaderModule serialFragment = null;
            try {
                vertex = SodiumPreflightShaderCompiler.compile(
                        DEBUG_NAME + ".parallel.vert", VERTEX_SOURCE, ShaderType.VERTEX);
                fragment = SodiumPreflightShaderCompiler.await(worker);
                serialFragment = SodiumPreflightShaderCompiler.compile(
                        DEBUG_NAME + ".parallel", SOURCE, ShaderType.FRAGMENT);
                require(vertex != IntermediaryShaderModule.INVALID && fragment != IntermediaryShaderModule.INVALID,
                        "parallel shaderc compile returned an invalid module");
                require(bytes(vertex).length > 0 && bytes(fragment).length > 0,
                        "parallel shaderc compile returned an empty module");
                require(java.util.Arrays.equals(bytes(fragment), bytes(serialFragment)),
                        "worker and render-thread shaderc compiles produced different SPIR-V bytes");
            } finally {
                if (vertex != null && vertex != IntermediaryShaderModule.INVALID) vertex.close();
                if (fragment != null && fragment != IntermediaryShaderModule.INVALID) fragment.close();
                if (serialFragment != null && serialFragment != IntermediaryShaderModule.INVALID) serialFragment.close();
            }
        }
        require(!SodiumPreflightShaderCompiler.isActive(), "preflight scope leaked after close");
    }

    private static void renderThreadLookupAndPublishRoundTrips(final MetalShaderDiskCache cache) throws Exception {
        String debugName = DEBUG_NAME + ".worker-api";
        MetalShaderDiskCache.CacheLookup miss = cache.lookup(debugName, SOURCE, ShaderType.FRAGMENT);
        require(miss.module() == null, "new cache lookup unexpectedly hit");
        IntermediaryShaderModule compiled = compile(debugName, SOURCE, ShaderType.FRAGMENT);
        byte[] expected;
        try {
            expected = bytes(compiled);
            cache.publish(miss, compiled);
        } finally {
            compiled.close();
        }

        MetalShaderDiskCache.CacheLookup hit = cache.lookup(debugName, SOURCE, ShaderType.FRAGMENT);
        require(hit.module() != null && hit.module() != IntermediaryShaderModule.INVALID,
                "render-thread cache lookup missed a published module");
        try {
            require(java.util.Arrays.equals(expected, bytes(hit.module())),
                    "render-thread cache lookup changed the published SPIR-V");
        } finally {
            hit.module().close();
        }
    }

    private static void cacheKeyIncludesEveryCompilerInput(
            final Path temporary,
            final MetalShaderDiskCache cache
    ) {
        Path baseline = cache.pathFor(DEBUG_NAME, SOURCE, ShaderType.FRAGMENT);
        require(baseline != null, "enabled cache did not produce a file path");
        require(!baseline.equals(cache.pathFor(DEBUG_NAME, SOURCE + "\n// changed", ShaderType.FRAGMENT)),
                "shader source was omitted from the cache key");
        require(!baseline.equals(cache.pathFor(DEBUG_NAME, SOURCE, ShaderType.VERTEX)),
                "shader type was omitted from the cache key");
        require(!baseline.equals(cache.pathFor(DEBUG_NAME + ".renamed", SOURCE, ShaderType.FRAGMENT)),
                "debug filename was omitted from the cache key");
        require(!baseline.equals(new MetalShaderDiskCache(temporary, "new-compiler-salt")
                        .pathFor(DEBUG_NAME, SOURCE, ShaderType.FRAGMENT)),
                "compiler/cache-format salt was omitted from the cache key");
    }

    private static void cacheHitSkipsShaderCompilerAndPreservesUnboundModule(
            final MetalShaderDiskCache cache
    ) throws Exception {
        AtomicInteger compilerCalls = new AtomicInteger();
        byte[] originalBytes;
        byte[] reboundBytes;
        List<String> expectedInputs;
        List<String> expectedOutputs;
        List<String> expectedUniforms;
        List<String> expectedSamplers;
        IntermediaryShaderModule first = cache.loadOrCompile(
                DEBUG_NAME, SOURCE, ShaderType.FRAGMENT,
                () -> {
                    compilerCalls.incrementAndGet();
                    return compile(DEBUG_NAME, SOURCE, ShaderType.FRAGMENT);
                }
        );
        try {
            originalBytes = bytes(first);
            expectedInputs = variableNames(first.inputs());
            expectedOutputs = variableNames(first.outputs());
            expectedUniforms = first.uniformBuffers().stream().map(Object::toString).toList();
            expectedSamplers = first.samplers().stream().map(Object::toString).toList();
            require(expectedOutputs.size() == 2, "fixture did not produce both fragment outputs");
            require(expectedUniforms.size() == 1, "fixture did not produce a uniform buffer");
            require(expectedSamplers.size() == 1, "fixture did not produce a sampler");
            first.rebind(REBIND_NAMES, REBIND_LAYOUT);
            reboundBytes = bytes(first);
            require(!java.util.Arrays.equals(originalBytes, reboundBytes),
                    "fixture rebind did not mutate descriptor bindings");
        } finally {
            first.close();
        }
        require(compilerCalls.get() == 1, "cache miss did not compile exactly once");

        IntermediaryShaderModule cached = cache.loadOrCompile(
                DEBUG_NAME, SOURCE, ShaderType.FRAGMENT,
                () -> {
                    compilerCalls.incrementAndGet();
                    throw new AssertionError("cache hit invoked shaderc");
                }
        );
        try {
            require(java.util.Arrays.equals(originalBytes, bytes(cached)),
                    "cache persisted mutated SPIR-V instead of the original module");
            require(cached.name().equals(DEBUG_NAME), "cached module lost its debug name");
            require(variableNames(cached.inputs()).equals(expectedInputs),
                    "cached SPIR-V input metadata was not reconstructed");
            require(variableNames(cached.outputs()).equals(expectedOutputs),
                    "cached SPIR-V output metadata was not reconstructed");
            require(cached.uniformBuffers().stream().map(Object::toString).toList().equals(expectedUniforms),
                    "cached SPIR-V uniform metadata was not reconstructed");
            require(cached.samplers().stream().map(Object::toString).toList().equals(expectedSamplers),
                    "cached SPIR-V sampler metadata was not reconstructed");
            cached.rebind(REBIND_NAMES, REBIND_LAYOUT);
            require(java.util.Arrays.equals(reboundBytes, bytes(cached)),
                    "cached module did not rebind to identical descriptor bytes");
        } finally {
            cached.close();
        }
        require(compilerCalls.get() == 1, "cache hit called the compiler");
    }

    private static void corruptedAndTruncatedEntriesFallBackToCompiler(
            final MetalShaderDiskCache cache
    ) throws Exception {
        AtomicInteger compilerCalls = new AtomicInteger();
        Path entry = cache.pathFor(DEBUG_NAME, SOURCE, ShaderType.FRAGMENT);
        byte[] validEntry = Files.readAllBytes(entry);

        byte[] corrupted = validEntry.clone();
        corrupted[corrupted.length - 1] ^= 0x40;
        Files.write(entry, corrupted);
        IntermediaryShaderModule repaired = cache.loadOrCompile(
                DEBUG_NAME, SOURCE, ShaderType.FRAGMENT,
                () -> {
                    compilerCalls.incrementAndGet();
                    return compile(DEBUG_NAME, SOURCE, ShaderType.FRAGMENT);
                }
        );
        byte[] repairedBytes;
        try {
            repairedBytes = bytes(repaired);
        } finally {
            repaired.close();
        }
        require(compilerCalls.get() == 1, "checksum corruption did not fall back to shaderc");

        Files.write(entry, new byte[]{0x4d, 0x53, 0x50, 0x56, 0x00});
        IntermediaryShaderModule rebuilt = cache.loadOrCompile(
                DEBUG_NAME, SOURCE, ShaderType.FRAGMENT,
                () -> {
                    compilerCalls.incrementAndGet();
                    return compile(DEBUG_NAME, SOURCE, ShaderType.FRAGMENT);
                }
        );
        try {
            require(java.util.Arrays.equals(repairedBytes, bytes(rebuilt)),
                    "truncated-entry fallback changed SPIR-V");
        } finally {
            rebuilt.close();
        }
        require(compilerCalls.get() == 2, "truncated cache entry did not trigger one fallback compile");
    }

    private static void unavailableCacheDirectoryFallsBackToCompiler(final Path temporary) throws Exception {
        Path blockedRoot = temporary.resolve("cache-root-is-a-file");
        Files.write(blockedRoot, new byte[]{1});
        MetalShaderDiskCache cache = new MetalShaderDiskCache(blockedRoot, "io-fallback");
        AtomicInteger compilerCalls = new AtomicInteger();
        IntermediaryShaderModule module = cache.loadOrCompile(
                DEBUG_NAME, SOURCE, ShaderType.FRAGMENT,
                () -> {
                    compilerCalls.incrementAndGet();
                    return compile(DEBUG_NAME, SOURCE, ShaderType.FRAGMENT);
                }
        );
        try {
            require(module != IntermediaryShaderModule.INVALID,
                    "cache I/O failure prevented shader compilation");
            require(compilerCalls.get() == 1, "cache I/O failure did not fall back to shaderc");
        } finally {
            module.close();
        }
    }

    private static IntermediaryShaderModule compile(
            final String debugName,
            final String source,
            final ShaderType type
    ) throws com.mojang.blaze3d.vulkan.glsl.ShaderCompileException {
        try (GlslCompiler compiler = new GlslCompiler()) {
            return compiler.createIntermediary(debugName, source, type);
        }
    }

    private static byte[] bytes(final IntermediaryShaderModule module) {
        ByteBuffer source = module.spirv().duplicate();
        byte[] result = new byte[source.remaining()];
        source.get(result);
        return result;
    }

    private static List<String> variableNames(final List<com.mojang.blaze3d.vulkan.glsl.SpvVariable> variables) {
        return variables.stream().map(com.mojang.blaze3d.vulkan.glsl.SpvVariable::name).toList();
    }

    private static void deleteTree(final Path root) throws IOException {
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
