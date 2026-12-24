package com.metallum.client.renderer.style;

import com.metallum.Metallum;
import com.metallum.client.material.labpbr.ThinSssConfig;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Three-layer data-driven registry for visual styles:
 * <ol>
 *     <li>Built-in mod resources ({@code assets/metallum/styles/*.json})</li>
 *     <li>Resource packs ({@code assets/&lt;ns&gt;/styles/*.json})</li>
 *     <li>User presets directory ({@code config/metallum/styles/*.json})</li>
 * </ol>
 * Resolves {@code extends} inheritance chains with cycle protection and fault-tolerant defaults.
 */
public final class VisualStyleRegistry {
    private static final long MAX_STYLE_BYTES = 128 * 1024;

    private static final VisualStyleDefinition EMERGENCY_VANILLA = new VisualStyleDefinition(
            "metallum:vanilla",
            "Vanilla",
            null,
            VisualStyleDefinition.SourceLayer.BUILTIN,
            new VisualStyleProfile(
                    new CelestialLightingProfile(
                            new LinearColor(1.00f, 0.93f, 0.78f),
                            new LinearColor(1.00f, 0.93f, 0.78f),
                            0.015f, 0.16f, 1.65f,
                            new LinearColor(0.50f, 0.62f, 0.90f),
                            0.13f, 0.18f, 0.82f,
                            LinearColor.WHITE, LinearColor.WHITE, LinearColor.WHITE, 1.00f,
                            LinearColor.WHITE, LinearColor.WHITE, 1.00f
                    ),
                    new AtmosphereProfile(1.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, LinearColor.WHITE),
                    new WaterStyleProfile(false, false, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.075f, 0.0f, 0.0f, LinearColor.BLACK),
                    0.85f,
                    1.00f
            ),
            VisualStyleDefinition.PostProcess.DEFAULTS,
            null
    );

    private static final VisualStyleRegistry GLOBAL = createDefault();

    private record StagedEntry(
            VisualStyleJsonCodec.RawStyleDocument raw,
            VisualStyleDefinition.SourceLayer layer,
            Path userFilePath,
            String rawJson
    ) { }

    private final ClassLoader resourceClassLoader;
    private final Path userStylesDir;
    private volatile ResourceManager resourceManager;
    private volatile Map<String, VisualStyleDefinition> resolvedById = Map.of();
    private volatile Map<String, String> rawParentIds = Map.of();

    public VisualStyleRegistry(final ClassLoader resourceClassLoader, final Path userStylesDir) {
        this.resourceClassLoader = Objects.requireNonNull(resourceClassLoader, "resourceClassLoader");
        this.userStylesDir = userStylesDir;
        reload();
    }

    private static VisualStyleRegistry createDefault() {
        Path userDir = null;
        try {
            Path configDir = FabricLoader.getInstance().getConfigDir();
            if (configDir != null) {
                userDir = configDir.resolve("metallum").resolve("styles");
            }
        } catch (RuntimeException | LinkageError ignored) {
        }
        return new VisualStyleRegistry(VisualStyleRegistry.class.getClassLoader(), userDir);
    }

    public static VisualStyleRegistry global() {
        return GLOBAL;
    }

    public synchronized void reloadWithResourceManager(final ResourceManager manager) {
        this.resourceManager = manager;
        reload();
    }

    public synchronized void reload() {
        Map<String, StagedEntry> staged = new LinkedHashMap<>();

        // 1. Built-in mod JSONs
        for (VisualStyle style : VisualStyle.values()) {
            String path = "assets/metallum/styles/" + style.persistentName() + ".json";
            try (InputStream in = resourceClassLoader.getResourceAsStream(path)) {
                if (in != null) {
                    String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    VisualStyleJsonCodec.RawStyleDocument raw = VisualStyleJsonCodec.parseRaw(json, style.styleId());
                    staged.put(raw.id(), new StagedEntry(raw, VisualStyleDefinition.SourceLayer.BUILTIN, null, json));
                }
            } catch (IOException | RuntimeException ex) {
                Metallum.LOGGER.warn("Failed to read built-in style {}", path, ex);
            }
        }

        // 2. Resource pack styles (assets/*/styles/*.json)
        ResourceManager rm = this.resourceManager;
        if (rm != null) {
            try {
                Map<Identifier, Resource> packResources = rm.listResources(
                        "styles", id -> id.getPath().endsWith(".json"));
                for (Map.Entry<Identifier, Resource> entry : packResources.entrySet()) {
                    Identifier loc = entry.getKey();
                    try (InputStream in = entry.getValue().open()) {
                        String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                        String fallbackId = loc.getNamespace() + ":" + stripJsonSuffix(loc.getPath());
                        VisualStyleJsonCodec.RawStyleDocument raw = VisualStyleJsonCodec.parseRaw(json, fallbackId);
                        StagedEntry existing = staged.get(raw.id());
                        if (existing != null
                                && existing.layer() == VisualStyleDefinition.SourceLayer.BUILTIN
                                && json.equals(existing.rawJson())) {
                            // ResourceManager re-enumerates the mod's bundled JSONs; keep them BUILTIN.
                            continue;
                        }
                        staged.put(raw.id(), new StagedEntry(raw, VisualStyleDefinition.SourceLayer.RESOURCE_PACK, null, json));
                    } catch (IOException | RuntimeException ex) {
                        Metallum.LOGGER.warn("Skipping malformed resource-pack style {}", loc, ex);
                    }
                }
            } catch (RuntimeException ex) {
                Metallum.LOGGER.warn("Unable to scan resource-pack styles", ex);
            }
        }

        // 3. User styles in config/metallum/styles/*.json
        if (userStylesDir != null && Files.isDirectory(userStylesDir)) {
            try (Stream<Path> files = Files.list(userStylesDir)) {
                List<Path> sorted = files
                        .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json"))
                        .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                        .toList();
                for (Path file : sorted) {
                    try {
                        if (Files.size(file) > MAX_STYLE_BYTES) {
                            Metallum.LOGGER.warn("Skipping oversized user style {}", file.getFileName());
                            continue;
                        }
                        String json = Files.readString(file, StandardCharsets.UTF_8);
                        String stem = stripJsonSuffix(file.getFileName().toString());
                        VisualStyleJsonCodec.RawStyleDocument raw = VisualStyleJsonCodec.parseRaw(json, "custom:" + stem);
                        staged.put(raw.id(), new StagedEntry(raw, VisualStyleDefinition.SourceLayer.USER, file, json));
                    } catch (IOException | RuntimeException ex) {
                        Metallum.LOGGER.warn("Skipping malformed user style {}", file.getFileName(), ex);
                    }
                }
            } catch (IOException ex) {
                Metallum.LOGGER.warn("Unable to read user styles directory {}", userStylesDir, ex);
            }
        }

        Map<String, String> parentLinks = new HashMap<>();
        for (StagedEntry entry : staged.values()) {
            if (entry.raw().parentId() != null) {
                parentLinks.put(entry.raw().id(), entry.raw().parentId());
            }
        }
        this.rawParentIds = Map.copyOf(parentLinks);

        Map<String, VisualStyleDefinition> resolved = new LinkedHashMap<>();
        Set<String> visiting = new HashSet<>();
        for (String id : staged.keySet()) {
            resolveEntry(id, staged, resolved, visiting);
        }
        if (!resolved.containsKey(EMERGENCY_VANILLA.id())) {
            resolved.put(EMERGENCY_VANILLA.id(), EMERGENCY_VANILLA);
        }
        this.resolvedById = Map.copyOf(resolved);
    }

    private VisualStyleDefinition resolveEntry(
            final String id,
            final Map<String, StagedEntry> staged,
            final Map<String, VisualStyleDefinition> resolved,
            final Set<String> visiting
    ) {
        VisualStyleDefinition cached = resolved.get(id);
        if (cached != null) {
            return cached;
        }
        StagedEntry entry = staged.get(id);
        if (entry == null) {
            return null;
        }
        if (!visiting.add(id)) {
            Metallum.LOGGER.warn("Cyclic style inheritance detected at '{}'; falling back to default parent", id);
            VisualStyleDefinition fallbackParent = defaultFallbackParent(staged, resolved, visiting);
            VisualStyleDefinition safe = VisualStyleJsonCodec.resolveAgainstParent(
                    entry.raw(), fallbackParent, entry.layer(), entry.userFilePath(), true);
            resolved.put(id, safe);
            return safe;
        }
        try {
            VisualStyleDefinition parent = EMERGENCY_VANILLA;
            String parentId = entry.raw().parentId();
            if (parentId != null) {
                VisualStyleDefinition candidate = resolveEntry(parentId, staged, resolved, visiting);
                if (candidate != null) {
                    parent = candidate;
                } else {
                    Metallum.LOGGER.warn("Style '{}' references missing parent '{}'; falling back to default",
                            id, parentId);
                    parent = defaultFallbackParent(staged, resolved, visiting);
                }
            }
            VisualStyleDefinition result = VisualStyleJsonCodec.resolveAgainstParent(
                    entry.raw(), parent, entry.layer(), entry.userFilePath(), true);
            resolved.put(id, result);
            return result;
        } finally {
            visiting.remove(id);
        }
    }

    private VisualStyleDefinition defaultFallbackParent(
            final Map<String, StagedEntry> staged,
            final Map<String, VisualStyleDefinition> resolved,
            final Set<String> visiting
    ) {
        if (resolved.containsKey("metallum:realism")) {
            return resolved.get("metallum:realism");
        }
        if (staged.containsKey("metallum:realism") && !visiting.contains("metallum:realism")) {
            VisualStyleDefinition realism = resolveEntry("metallum:realism", staged, resolved, visiting);
            if (realism != null) return realism;
        }
        return resolved.getOrDefault(EMERGENCY_VANILLA.id(), EMERGENCY_VANILLA);
    }

    public List<VisualStyleDefinition> all() {
        List<VisualStyleDefinition> builtIns = new ArrayList<>();
        List<VisualStyleDefinition> packs = new ArrayList<>();
        List<VisualStyleDefinition> users = new ArrayList<>();
        for (VisualStyleDefinition def : resolvedById.values()) {
            switch (def.sourceLayer()) {
                case BUILTIN -> builtIns.add(def);
                case RESOURCE_PACK -> packs.add(def);
                case USER -> users.add(def);
            }
        }
        packs.sort(Comparator.comparing(VisualStyleDefinition::name, String.CASE_INSENSITIVE_ORDER));
        users.sort(Comparator.comparing(VisualStyleDefinition::name, String.CASE_INSENSITIVE_ORDER));
        List<VisualStyleDefinition> combined = new ArrayList<>(builtIns.size() + packs.size() + users.size());
        combined.addAll(builtIns);
        combined.addAll(packs);
        combined.addAll(users);
        return combined;
    }

    public Optional<VisualStyleDefinition> find(final String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(resolvedById.get(id.strip()));
    }

    public VisualStyleDefinition resolveOrDefault(final String id) {
        return find(id).orElseGet(() -> find(VisualStyle.DEFAULT.styleId()).orElse(EMERGENCY_VANILLA));
    }

    /** User presets and resource packs may be missing when a copy is opened elsewhere. */
    public VisualStyleDefinition copyBase(final VisualStyleDefinition definition, final VisualStyleDefinition parent) {
        VisualStyleDefinition source = parent != null ? parent : definition;
        return resolveOrDefault(source.closestLegacyStyle(this).styleId());
    }

    Optional<String> findRawParentId(final String id) {
        return Optional.ofNullable(rawParentIds.get(id));
    }

    private static String stripJsonSuffix(final String path) {
        int slash = path.lastIndexOf('/');
        String file = slash >= 0 ? path.substring(slash + 1) : path;
        return file.endsWith(".json") ? file.substring(0, file.length() - ".json".length()) : file;
    }
}
