package com.metallum.client.metal.render;

import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.vulkan.glsl.IntermediaryShaderModule;
import com.mojang.blaze3d.vulkan.glsl.ShaderCompileException;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.SharedConstants;
import org.lwjgl.Version;
import org.lwjgl.system.MemoryUtil;
import org.jspecify.annotations.Nullable;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Persistent cache of un-rebound shaderc SPIR-V modules. */
final class MetalShaderDiskCache {
    static final String DISABLE_PROPERTY = "metallum.shaderCache.disable";

    private static final int MAGIC = 0x4d535056; // MSPV
    private static final int CACHE_FORMAT_VERSION = 1;
    private static final int DIGEST_BYTES = 32;
    private static final int FIXED_HEADER_BYTES = Integer.BYTES * 3 + DIGEST_BYTES * 2;
    private static final int MIN_SPIRV_BYTES = 5 * Integer.BYTES;
    private static final int MAX_SPIRV_BYTES = 32 * 1024 * 1024;
    private static final MetalShaderDiskCache DEFAULT = createDefault();

    @FunctionalInterface
    interface Compiler {
        IntermediaryShaderModule compile() throws ShaderCompileException;
    }

    private final Path directory;
    private final String compilerSalt;

    MetalShaderDiskCache(final Path gameDirectory, final String compilerSalt) {
        this.directory = gameDirectory.resolve(".cache/metallum/spirv-v1");
        this.compilerSalt = compilerSalt;
    }

    private MetalShaderDiskCache() {
        this.directory = null;
        this.compilerSalt = "disabled";
    }

    /** Render-thread cache probe used to keep all disk access outside compiler workers. */
    static CacheLookup lookupDefault(final String debugName, final String sourceWithDefines, final ShaderType type) {
        return DEFAULT.lookup(debugName, sourceWithDefines, type);
    }

    /** Publish a worker-produced module from the owning render thread. */
    static void publishDefault(final CacheLookup lookup, final IntermediaryShaderModule module) {
        DEFAULT.publish(lookup, module);
    }

    CacheLookup lookup(final String debugName, final String sourceWithDefines, final ShaderType type) {
        PreparedKey prepared = this.prepareKey(debugName, sourceWithDefines, type);
        IntermediaryShaderModule cached = prepared.path() == null ? null
                : read(prepared.path(), prepared.key(), debugName);
        return new CacheLookup(prepared, cached);
    }

    void publish(final CacheLookup lookup, final IntermediaryShaderModule module) {
        if (lookup != null && module != IntermediaryShaderModule.INVALID && lookup.prepared().path() != null) {
            write(lookup.prepared().path(), lookup.prepared().key(), module.spirv());
        }
    }

    private PreparedKey prepareKey(final String debugName, final String sourceWithDefines, final ShaderType type) {
        byte[] key = this.keyBytes(debugName, sourceWithDefines, type);
        return new PreparedKey(key, this.pathForKey(key));
    }

    record CacheLookup(PreparedKey prepared, @Nullable IntermediaryShaderModule module) { }

    record PreparedKey(byte[] key, @Nullable Path path) { }

    IntermediaryShaderModule loadOrCompile(
            final String debugName,
            final String sourceWithDefines,
            final ShaderType type,
            final Compiler compiler
    ) throws ShaderCompileException {
        CacheLookup lookup = this.lookup(debugName, sourceWithDefines, type);
        if (lookup.module() != null) return lookup.module();
        IntermediaryShaderModule compiled = compiler.compile();
        this.publish(lookup, compiled);
        return compiled;
    }

    @Nullable
    Path pathFor(final String debugName, final String sourceWithDefines, final ShaderType type) {
        if (this.directory == null) {
            return null;
        }
        return this.pathForKey(this.keyBytes(debugName, sourceWithDefines, type));
    }

    @Nullable
    private Path pathForKey(final byte[] key) {
        return this.directory == null
                ? null : this.directory.resolve(HexFormat.of().formatHex(key) + ".spv");
    }

    private byte[] keyBytes(
            final String debugName,
            final String sourceWithDefines,
            final ShaderType type
    ) {
        MessageDigest digest = sha256();
        updateComponent(digest, this.compilerSalt);
        updateComponent(digest, debugName);
        updateComponent(digest, type.name());
        updateComponent(digest, sourceWithDefines);
        return digest.digest();
    }

    @Nullable
    private static IntermediaryShaderModule read(
            final Path path,
            final byte[] expectedKey,
            final String debugName
    ) {
        byte[] payload;
        try {
            long fileBytes = Files.size(path);
            if (fileBytes < FIXED_HEADER_BYTES + MIN_SPIRV_BYTES
                    || fileBytes > FIXED_HEADER_BYTES + MAX_SPIRV_BYTES) {
                discard(path);
                return null;
            }
            try (DataInputStream input = new DataInputStream(Files.newInputStream(path))) {
                if (input.readInt() != MAGIC || input.readInt() != CACHE_FORMAT_VERSION) {
                    discard(path);
                    return null;
                }
                int payloadBytes = input.readInt();
                if (payloadBytes < MIN_SPIRV_BYTES || payloadBytes > MAX_SPIRV_BYTES
                        || (payloadBytes & (Integer.BYTES - 1)) != 0
                        || fileBytes != FIXED_HEADER_BYTES + (long) payloadBytes) {
                    discard(path);
                    return null;
                }
                byte[] storedKey = input.readNBytes(DIGEST_BYTES);
                byte[] storedChecksum = input.readNBytes(DIGEST_BYTES);
                if (!MessageDigest.isEqual(storedKey, expectedKey)) {
                    discard(path);
                    return null;
                }
                payload = input.readNBytes(payloadBytes);
                if (storedKey.length != DIGEST_BYTES || storedChecksum.length != DIGEST_BYTES
                        || payload.length != payloadBytes || input.read() != -1
                        || !MessageDigest.isEqual(storedChecksum, sha256().digest(payload))
                        || !validSpirvHeader(payload)) {
                    discard(path);
                    return null;
                }
            }
        } catch (IOException | RuntimeException failure) {
            return null;
        }

        ByteBuffer spirv = MemoryUtil.memAlloc(payload.length).order(ByteOrder.nativeOrder());
        boolean transferred = false;
        try {
            spirv.put(payload).flip();
            IntermediaryShaderModule module = IntermediaryShaderModule.createFromSpirv(debugName, spirv);
            transferred = true;
            return module;
        } catch (ShaderCompileException | RuntimeException failure) {
            discard(path);
            return null;
        } finally {
            if (!transferred) {
                MemoryUtil.memFree(spirv);
            }
        }
    }

    private static void write(
            final Path path,
            final byte[] key,
            @Nullable final ByteBuffer spirv
    ) {
        if (spirv == null) {
            return;
        }
        ByteBuffer source = spirv.duplicate();
        int payloadBytes = source.remaining();
        if (payloadBytes < MIN_SPIRV_BYTES || payloadBytes > MAX_SPIRV_BYTES
                || (payloadBytes & (Integer.BYTES - 1)) != 0) {
            return;
        }
        byte[] payload = new byte[payloadBytes];
        source.get(payload);
        if (!validSpirvHeader(payload)) {
            return;
        }
        Path temporary = null;
        try {
            Files.createDirectories(path.getParent());
            temporary = Files.createTempFile(path.getParent(), path.getFileName().toString(), ".tmp");
            try (DataOutputStream output = new DataOutputStream(Files.newOutputStream(temporary))) {
                output.writeInt(MAGIC);
                output.writeInt(CACHE_FORMAT_VERSION);
                output.writeInt(payloadBytes);
                output.write(key);
                output.write(sha256().digest(payload));
                output.write(payload);
            }
            try {
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException ignored) {
            if (temporary != null) {
                discard(temporary);
            }
        }
    }

    private static boolean validSpirvHeader(final byte[] payload) {
        if (payload.length < MIN_SPIRV_BYTES || (payload.length & (Integer.BYTES - 1)) != 0) {
            return false;
        }
        ByteBuffer words = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        int version = words.getInt(Integer.BYTES);
        return words.getInt(0) == 0x07230203
                && version >= 0x00010000 && version <= 0x00010600
                && (version & 0xff) == 0
                && words.getInt(3 * Integer.BYTES) > 0
                && words.getInt(4 * Integer.BYTES) == 0;
    }

    private static void updateComponent(final MessageDigest digest, final String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        int length = bytes.length;
        digest.update((byte) (length >>> 24));
        digest.update((byte) (length >>> 16));
        digest.update((byte) (length >>> 8));
        digest.update((byte) length);
        digest.update(bytes);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static void discard(final Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
        }
    }

    private static MetalShaderDiskCache createDefault() {
        if (Boolean.getBoolean(DISABLE_PROPERTY)) {
            return new MetalShaderDiskCache();
        }
        try {
            String minecraft = SharedConstants.getCurrentVersion().id();
            String compilerSalt = "metallum-spirv-cache-format=" + CACHE_FORMAT_VERSION
                    + ";minecraft=" + minecraft + ";lwjgl=" + Version.getVersion();
            return new MetalShaderDiskCache(FabricLoader.getInstance().getGameDir(), compilerSalt);
        } catch (RuntimeException | LinkageError unavailable) {
            return new MetalShaderDiskCache();
        }
    }
}
