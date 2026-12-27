package com.metallum.client.metal.render;

import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModOrigin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.LinkOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.regex.Pattern;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.zip.ZipFile;

/** Native compilation may overlap only while the render thread owns this preflight scope. */
final class SodiumNativePreflight implements AutoCloseable {
    private static final ThreadLocal<SodiumNativePreflight> ACTIVE = new ThreadLocal<>();
    private final MetalDevice device;
    private final boolean archiveStarted;
    private Path cacheDirectory;
    private String currentDigest;
    private static final Pattern ARCHIVE = Pattern.compile(
            "pso-v2-arm64-[A-Za-z0-9]+-([a-f0-9]{64})-[A-Za-z0-9]+-[0-9]+-[0-9]+[.][0-9]+[.][0-9]+(?:-part[12])?[.]metallib");

    private SodiumNativePreflight(MetalDevice device) {
        this.device = device;
        this.archiveStarted = startArchive(device);
    }

    static SodiumNativePreflight begin(MetalDevice device) {
        if (isActive()) throw new IllegalStateException("Nested Sodium native preflight");
        var scope = new SodiumNativePreflight(device);
        ACTIVE.set(scope);
        return scope;
    }

    static boolean isActive() {
        return ACTIVE.get() != null;
    }

    private boolean startArchive(MetalDevice device) {
        if (Boolean.getBoolean(MetalShaderDiskCache.DISABLE_PROPERTY)) return false;
        // Shader validation changes native functions. Let the driver instrument them
        // directly without reading or populating the ordinary release archive.
        String validation = System.getenv("MTL_SHADER_VALIDATION");
        if (validation != null && !validation.isEmpty() && !"0".equals(validation)) return false;
        var loader = FabricLoader.getInstance();
        try {
            var mod = loader.getModContainer("metallum").orElse(null);
            if (mod == null || mod.getOrigin().getKind() != ModOrigin.Kind.PATH) return false;
            var paths = mod.getOrigin().getPaths();
            if (paths.size() != 1 || !Files.isRegularFile(paths.getFirst())) return false;
            // The archive covers both the built-in library and the remaining dynamic shaders.
            var digest = MessageDigest.getInstance("SHA-256");
            try (var input = new DigestInputStream(Files.newInputStream(paths.getFirst()), digest)) {
                input.transferTo(java.io.OutputStream.nullOutputStream());
            }
            byte[] jarSha = digest.digest();
            byte[] librarySha;
            try (var jar = new ZipFile(paths.getFirst().toFile())) {
                var library = jar.getEntry("natives/macos/metallum.metallib");
                if (library == null) return false;
                try (var input = new DigestInputStream(jar.getInputStream(library), digest)) {
                    input.transferTo(java.io.OutputStream.nullOutputStream());
                }
                librarySha = digest.digest();
            }
            cacheDirectory = loader.getGameDir().resolve(".cache/metallum/metal-pso-v1").toAbsolutePath();
            currentDigest = archiveKey(digest, jarSha, librarySha, device.terrainAuthoredLabPbr());
            return MetalNativeBridge.beginPreflightBinaryArchive(device.metalDeviceHandle(),
                    cacheDirectory.toString(), currentDigest);
        } catch (IOException | NoSuchAlgorithmException | SecurityException unavailable) {
            // Archive access is optional and ordinary Metal compilation remains available.
            return false;
        }
    }

    static String archiveKey(MessageDigest digest, byte[] jarSha, byte[] librarySha, boolean authoredLabPbr) {
        // A pack reload can change the LabPBR function constant. Appending the new
        // fragment variants to a loaded base archive can fail Metal serialization.
        digest.update(jarSha);
        digest.update((byte) (authoredLabPbr ? 1 : 0));
        return HexFormat.of().formatHex(digest.digest(librarySha));
    }

    /** Keep up to eight archives including the active family's supplemental files. */
    static void trimArchives(Path directory, String active) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return;
        record Archive(Path file, FileTime modified, boolean current) {}
        var archives = new ArrayList<Archive>();
        boolean published = false;
        try (var files = Files.newDirectoryStream(directory, "pso-v2-arm64-*.metallib")) {
            for (Path file : files) {
                var match = ARCHIVE.matcher(file.getFileName().toString());
                if (!match.matches() || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                boolean current = match.group(1).equals(active);
                published |= current;
                archives.add(new Archive(file, Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS), current));
            }
        }
        if (!published || archives.size() <= 8) return;
        // The same JAR digest can be present for multiple OS builds or GPUs.
        archives.sort(Comparator.comparing(Archive::current).thenComparing(Archive::modified)
                .reversed().thenComparing(Archive::file));
        for (int i = 8; i < archives.size(); i++) Files.deleteIfExists(archives.get(i).file());
    }

    @Override
    public void close() {
        ACTIVE.remove();
        if (this.archiveStarted) {
            MetalNativeBridge.endPreflightBinaryArchive(this.device.metalDeviceHandle());
            try {
                trimArchives(cacheDirectory, currentDigest);
            } catch (IOException | java.nio.file.DirectoryIteratorException | SecurityException ignored) {
                // Cache cleanup must never change native pipeline admission.
            }
        }
    }
}
