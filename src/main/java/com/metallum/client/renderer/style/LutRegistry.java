package com.metallum.client.renderer.style;

import com.metallum.Metallum;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * Three-layer data-driven registry for {@code .cube} 3D LUT assets:
 * <ol>
 *     <li>Built-in mod resources ({@code assets/metallum/luts/*.cube})</li>
 *     <li>Resource packs ({@code assets/&lt;ns&gt;/luts/*.cube})</li>
 *     <li>User LUT directory ({@code config/metallum/luts/*.cube})</li>
 * </ol>
 */
public final class LutRegistry {
    private static final long MAX_LUT_BYTES = 8L * 1024L * 1024L;
    private static final List<String> BUILTIN_NAMES = List.of("warm_film", "cold_cinema", "vintage_matte");
    private static final AtomicLong CACHE_KEY_GENERATOR = new AtomicLong(1L);
    private static final LutRegistry GLOBAL = createDefault();

    private final ClassLoader resourceClassLoader;
    private final Path userLutsDir;
    private volatile ResourceManager resourceManager;
    private volatile Map<String, CubeLut> lutsById = Map.of();

    public LutRegistry(final ClassLoader resourceClassLoader, final Path userLutsDir) {
        this.resourceClassLoader = Objects.requireNonNull(resourceClassLoader, "resourceClassLoader");
        this.userLutsDir = userLutsDir;
        reload();
    }

    private static LutRegistry createDefault() {
        Path userDir = null;
        try {
            Path configDir = FabricLoader.getInstance().getConfigDir();
            if (configDir != null) {
                userDir = configDir.resolve("metallum").resolve("luts");
            }
        } catch (RuntimeException | LinkageError ignored) {
        }
        return new LutRegistry(LutRegistry.class.getClassLoader(), userDir);
    }

    public static LutRegistry global() {
        return GLOBAL;
    }

    public synchronized void reloadWithResourceManager(final ResourceManager manager) {
        this.resourceManager = manager;
        reload();
    }

    public synchronized void reload() {
        Map<String, CubeLut> loaded = new LinkedHashMap<>();

        // 1. Built-in mod .cube files
        for (String name : BUILTIN_NAMES) {
            String path = "assets/metallum/luts/" + name + ".cube";
            try (InputStream in = resourceClassLoader.getResourceAsStream(path)) {
                if (in != null) {
                    String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    String id = "metallum:" + name;
                    CubeLut lut = CubeLutParser.parse(content, id, formatStemTitle(name),
                            CubeLut.SourceLayer.BUILTIN, CACHE_KEY_GENERATOR.getAndIncrement(), null);
                    loaded.put(id, lut);
                }
            } catch (IOException | RuntimeException ex) {
                Metallum.LOGGER.warn("Failed to read built-in LUT {}", path, ex);
            }
        }

        // 2. Resource pack .cube files (assets/*/luts/*.cube)
        ResourceManager rm = this.resourceManager;
        if (rm != null) {
            try {
                Map<Identifier, Resource> packResources = rm.listResources(
                        "luts", id -> id.getPath().endsWith(".cube"));
                for (Map.Entry<Identifier, Resource> entry : packResources.entrySet()) {
                    Identifier loc = entry.getKey();
                    String stem = stripCubeSuffix(loc.getPath());
                    String id = loc.getNamespace() + ":" + stem;
                    try (InputStream in = entry.getValue().open()) {
                        byte[] bytes = in.readNBytes((int) Math.min(MAX_LUT_BYTES + 1, Integer.MAX_VALUE));
                        if (bytes.length > MAX_LUT_BYTES) {
                            Metallum.LOGGER.warn("Skipping oversized resource-pack LUT {}", loc);
                            continue;
                        }
                        String content = new String(bytes, StandardCharsets.UTF_8);
                        CubeLut.SourceLayer layer = "metallum".equals(loc.getNamespace()) && BUILTIN_NAMES.contains(stem)
                                ? CubeLut.SourceLayer.BUILTIN
                                : CubeLut.SourceLayer.RESOURCE_PACK;
                        CubeLut lut = CubeLutParser.parse(content, id, formatStemTitle(stem),
                                layer, CACHE_KEY_GENERATOR.getAndIncrement(), null);
                        loaded.put(id, lut);
                    } catch (IOException | RuntimeException ex) {
                        Metallum.LOGGER.warn("Skipping malformed resource-pack LUT {}", loc, ex);
                    }
                }
            } catch (RuntimeException ex) {
                Metallum.LOGGER.warn("Unable to scan resource-pack LUTs", ex);
            }
        }

        // 3. User LUT files (config/metallum/luts/*.cube)
        if (userLutsDir != null && Files.isDirectory(userLutsDir)) {
            try (Stream<Path> files = Files.list(userLutsDir)) {
                List<Path> sorted = files
                        .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().toLowerCase().endsWith(".cube"))
                        .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                        .toList();
                for (Path file : sorted) {
                    try {
                        if (Files.size(file) > MAX_LUT_BYTES) {
                            Metallum.LOGGER.warn("Skipping oversized user LUT {}", file.getFileName());
                            continue;
                        }
                        String stem = stripCubeSuffix(file.getFileName().toString());
                        String id = "custom:" + VisualStyleJsonCodec.slug(stem);
                        String content = Files.readString(file, StandardCharsets.UTF_8);
                        CubeLut lut = CubeLutParser.parse(content, id, formatStemTitle(stem),
                                CubeLut.SourceLayer.USER, CACHE_KEY_GENERATOR.getAndIncrement(), file);
                        loaded.put(id, lut);
                    } catch (IOException | RuntimeException ex) {
                        Metallum.LOGGER.warn("Skipping malformed user LUT {}", file.getFileName(), ex);
                    }
                }
            } catch (IOException ex) {
                Metallum.LOGGER.warn("Unable to read user LUT directory {}", userLutsDir, ex);
            }
        }

        this.lutsById = Map.copyOf(loaded);
    }

    public List<CubeLut> all() {
        List<CubeLut> builtIns = new ArrayList<>();
        List<CubeLut> packs = new ArrayList<>();
        List<CubeLut> users = new ArrayList<>();
        for (CubeLut lut : lutsById.values()) {
            switch (lut.sourceLayer()) {
                case BUILTIN -> builtIns.add(lut);
                case RESOURCE_PACK -> packs.add(lut);
                case USER -> users.add(lut);
            }
        }
        List<CubeLut> ordered = new ArrayList<>(lutsById.size());
        ordered.addAll(builtIns);
        ordered.addAll(packs);
        ordered.addAll(users);
        return ordered;
    }

    public Optional<CubeLut> find(final String id) {
        if (id == null || id.isBlank() || ColorGradingProfile.LUT_NONE.equalsIgnoreCase(id.strip())) {
            return Optional.empty();
        }
        return Optional.ofNullable(lutsById.get(id.strip()));
    }

    private static String stripCubeSuffix(final String path) {
        int slash = path.lastIndexOf('/');
        String file = slash >= 0 ? path.substring(slash + 1) : path;
        if (file.toLowerCase().endsWith(".cube")) {
            return file.substring(0, file.length() - 5);
        }
        return file;
    }

    private static String formatStemTitle(final String stem) {
        StringBuilder sb = new StringBuilder();
        boolean capNext = true;
        for (int i = 0; i < stem.length(); i++) {
            char ch = stem.charAt(i);
            if (ch == '_' || ch == '-') {
                sb.append(' ');
                capNext = true;
            } else if (capNext) {
                sb.append(Character.toUpperCase(ch));
                capNext = false;
            } else {
                sb.append(ch);
            }
        }
        return sb.toString().trim();
    }
}
