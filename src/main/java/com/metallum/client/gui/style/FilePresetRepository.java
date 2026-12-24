package com.metallum.client.gui.style;

import com.metallum.Metallum;
import com.metallum.client.renderer.style.AppearancePreset;
import com.metallum.client.renderer.style.AppearancePresetStore;
import com.metallum.client.renderer.style.AppearanceSettings;
import com.metallum.client.renderer.style.VisualStyle;
import com.metallum.client.renderer.style.VisualStyleDefinition;
import com.metallum.client.renderer.style.VisualStyleJsonCodec;
import com.metallum.client.renderer.style.VisualStyleRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Repository backed by {@link VisualStyleRegistry} and {@code config/metallum/styles/*.json}.
 * Saves user presets as sparse deltas against their parent style ({@code extends}), supports
 * hot reloading from disk/resource packs, and migrates legacy 3-slot entries non-destructively.
 */
public final class FilePresetRepository implements PresetRepository {
    private static final long MAX_JSON_BYTES = 128 * 1024;
    private static final String LEGACY_IMPORT_MARKER = ".legacy-slots-imported";

    private final VisualStyleRegistry registry;
    private final Path stylesDir;
    private final AppearancePresetStore legacyStore;
    private boolean legacyImportChecked;

    public FilePresetRepository() {
        this(
                VisualStyleRegistry.global(),
                FabricLoader.getInstance().getConfigDir().resolve("metallum").resolve("styles"),
                AppearanceSettings.store()
        );
    }

    public FilePresetRepository(
            final VisualStyleRegistry registry,
            final Path stylesDir,
            final AppearancePresetStore legacyStore
    ) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.stylesDir = Objects.requireNonNull(stylesDir, "stylesDir");
        this.legacyStore = legacyStore;
    }

    public static String builtInId(final VisualStyle style) {
        return style.styleId();
    }

    @Override
    public synchronized List<PresetEntry> listAll() throws IOException {
        importLegacySlotsOnce();
        registry.reload();
        List<PresetEntry> result = new ArrayList<>();
        for (VisualStyleDefinition def : registry.all()) {
            // ResourceManager also enumerates bundled JSONs as pack resources.
            // Keep canonical IDs together and in a deterministic order.
            if (def.id().equals(VisualStyle.NATURAL.styleId())) continue;
            VisualStyleDefinition parent = def.parentId() != null
                    ? registry.find(def.parentId()).orElse(def)
                    : def;
            VisualStyleDefinition localized = localizeBuiltInName(def);
            VisualStyleDefinition localizedParent = localizeBuiltInName(parent);
            result.add(new PresetEntry(def.id(), !def.isUserOwned(), localized, localizedParent));
        }
        result.sort(Comparator.comparingInt(entry -> VisualStyle.tryParse(entry.id())
                .map(Enum::ordinal).orElse(Integer.MAX_VALUE)));
        return result;
    }

    @Override
    public synchronized void reload() {
        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (Throwable ignored) {
        }
        if (mc != null && mc.getResourceManager() != null) {
            registry.reloadWithResourceManager(mc.getResourceManager());
            com.metallum.client.renderer.style.LutRegistry.global().reloadWithResourceManager(mc.getResourceManager());
        } else {
            registry.reload();
            com.metallum.client.renderer.style.LutRegistry.global().reload();
        }
    }

    @Override
    public synchronized PresetEntry saveNew(
            final VisualStyleDefinition definition,
            final VisualStyleDefinition parent
    ) throws IOException {
        Objects.requireNonNull(definition, "definition");
        importLegacySlotsOnce();
        Files.createDirectories(stylesDir);
        String stem = allocateUniqueFileStem(definition.name());
        String newId = "custom:" + stem;
        // Save As and Duplicate create independent presets, even when the source
        // is itself a sparse user preset. Retain the original built-in base.
        VisualStyleDefinition base = registry.copyBase(definition, parent);
        VisualStyleDefinition toWrite = new VisualStyleDefinition(
                newId,
                definition.name(),
                base.id(),
                VisualStyleDefinition.SourceLayer.USER,
                definition.profile(),
                definition.postProcess(),
                stylesDir.resolve(stem + ".json"),
                definition.overrides()
        );
        writePresetFile(toWrite.userFilePath(), toWrite, base);
        registry.reload();
        VisualStyleDefinition resolved = registry.find(newId).orElse(toWrite);
        return new PresetEntry(newId, false, resolved, base);
    }

    @Override
    public synchronized PresetEntry overwrite(
            final PresetEntry target,
            final VisualStyleDefinition updated,
            final VisualStyleDefinition parent
    ) throws IOException {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(updated, "updated");
        if (target.builtIn()) {
            throw new IllegalArgumentException("Built-in or resource-pack presets cannot be overwritten");
        }
        Path file = resolveUserFile(target.definition());
        String parentId = (parent != null && !target.id().equals(parent.id()))
                ? parent.id()
                : target.definition().parentId();
        if (target.id().equals(parentId)) {
            parentId = null;
        }
        VisualStyleDefinition toWrite = new VisualStyleDefinition(
                target.id(),
                updated.name(),
                parentId,
                VisualStyleDefinition.SourceLayer.USER,
                updated.profile(),
                updated.postProcess(),
                file,
                updated.overrides()
        );
        Files.createDirectories(stylesDir);
        VisualStyleDefinition writeParent = (parent != null && !target.id().equals(parent.id())) ? parent : null;
        writePresetFile(file, toWrite, writeParent);
        registry.reload();
        VisualStyleDefinition resolved = registry.find(target.id()).orElse(toWrite);
        VisualStyleDefinition resolvedParent = parentId != null ? registry.resolveOrDefault(parentId) : resolved;
        return new PresetEntry(target.id(), false, resolved, resolvedParent);
    }

    @Override
    public synchronized PresetEntry rename(
            final PresetEntry target,
            final String newName,
            final VisualStyleDefinition parent
    ) throws IOException {
        Objects.requireNonNull(target, "target");
        String trimmed = newName == null ? "" : newName.strip();
        if (trimmed.isEmpty() || trimmed.length() > AppearancePreset.MAX_NAME_LENGTH
                || trimmed.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid preset name");
        }
        VisualStyleDefinition renamed = new VisualStyleDefinition(
                target.id(),
                trimmed,
                target.definition().parentId(),
                VisualStyleDefinition.SourceLayer.USER,
                target.definition().profile(),
                target.definition().postProcess(),
                target.definition().userFilePath(),
                target.definition().overrides()
        );
        return overwrite(target, renamed, parent);
    }

    @Override
    public synchronized void delete(final PresetEntry target) throws IOException {
        Objects.requireNonNull(target, "target");
        if (target.builtIn()) {
            throw new IllegalArgumentException("Built-in or resource-pack presets cannot be deleted");
        }
        Path file = resolveUserFile(target.definition());
        // Older duplicates may still inherit from the deleted file. Rebase
        // direct children first so their descendants keep the same appearance.
        registry.reload();
        for (VisualStyleDefinition child : registry.all()) {
            if (child.isUserOwned() && target.id().equals(child.parentId()) && !target.id().equals(child.id())) {
                writePresetFile(resolveUserFile(child), child, registry.copyBase(child, target.definition()));
            }
        }
        if (registry == VisualStyleRegistry.global()) {
            var active = AppearanceSettings.loadActiveFullDefinition();
            if (active.isPresent() && target.id().equals(active.get().parentId())) {
                AppearanceSettings.saveActiveFullDefinition(active.get());
            }
        }
        Files.deleteIfExists(file);
        registry.reload();
    }

    @Override
    public String exportJson(final VisualStyleDefinition definition, final VisualStyleDefinition parent) {
        return VisualStyleJsonCodec.toJson(definition, registry.copyBase(definition, parent));
    }

    @Override
    public VisualStyleDefinition importJson(final String jsonOrShareCode) {
        String normalizedJson = StyleShareCodec.decodeToJson(jsonOrShareCode);
        if (normalizedJson.isBlank() || normalizedJson.getBytes(StandardCharsets.UTF_8).length > MAX_JSON_BYTES) {
            throw new IllegalArgumentException("Preset JSON is empty or oversized");
        }
        try {
            VisualStyleJsonCodec.RawStyleDocument raw = VisualStyleJsonCodec.parseRaw(normalizedJson, null);
            VisualStyleDefinition parent = raw.parentId() != null
                    ? registry.find(raw.parentId()).orElseThrow(() ->
                            new IllegalArgumentException("Missing parent style: " + raw.parentId()))
                    : registry.resolveOrDefault(VisualStyle.REALISM.styleId());
            return VisualStyleJsonCodec.resolveAgainstParent(
                    raw, parent, VisualStyleDefinition.SourceLayer.USER, null, false);
        } catch (RuntimeException invalid) {
            String reason = invalid.getMessage();
            throw new IllegalArgumentException(
                    reason == null || reason.isBlank() ? "Invalid preset JSON" : reason,
                    invalid
            );
        }
    }

    public VisualStyleRegistry registry() {
        return registry;
    }

    private VisualStyleDefinition localizeBuiltInName(final VisualStyleDefinition def) {
        if (!def.isBuiltInLayer() && VisualStyle.tryParse(def.id()).isEmpty()) {
            return def;
        }
        String key = def.nameKey();
        if (key == null) {
            var legacyOpt = VisualStyle.tryParse(def.id());
            if (legacyOpt.isPresent()) {
                key = "metallum.style." + legacyOpt.get().persistentName();
            }
        }
        String localized = key != null ? Component.translatable(key).getString() : def.name();
        if (key == null || localized.equals(key)) {
            localized = def.localizedName();
        }
        if (localized.equals(def.name()) && Objects.equals(key, def.nameKey())) {
            return def;
        }
        return new VisualStyleDefinition(def.id(), localized, key, def.parentId(), def.sourceLayer(),
                def.profile(), def.postProcess(), def.userFilePath(), def.overrides());
    }

    private void importLegacySlotsOnce() {
        if (legacyImportChecked) {
            return;
        }
        Path marker = stylesDir.resolve(LEGACY_IMPORT_MARKER);
        if (legacyStore == null || Files.isRegularFile(marker)) {
            legacyImportChecked = true;
            return;
        }
        try {
            List<AppearancePreset> legacyPresets = new ArrayList<>();
            for (int slot = 1; slot <= AppearancePresetStore.SLOT_COUNT; slot++) {
                legacyStore.load(slot).ifPresent(legacyPresets::add);
            }
            if (legacyPresets.isEmpty()) {
                legacyImportChecked = true;
                return;
            }

            registry.reload();
            List<VisualStyleDefinition> existing = new ArrayList<>(registry.all());
            Files.createDirectories(stylesDir);
            for (AppearancePreset legacy : legacyPresets) {
                VisualStyleDefinition parent = registry.resolveOrDefault(legacy.style().styleId());
                StyleDraft draft = StyleDraft.fromAppearancePreset(legacy).withName(legacy.name());
                VisualStyleDefinition imported = existing.stream().filter(style -> style.isUserOwned()
                        && style.name().equals(legacy.name())
                        && parent.id().equals(style.parentId())
                        && style.profile().equals(draft.profile())
                        && style.postProcess().equals(draft.postProcess())).findFirst().orElse(null);
                if (imported != null) {
                    existing.remove(imported);
                    continue;
                }

                String stem = allocateUniqueFileStem(legacy.name());
                VisualStyleDefinition def = new VisualStyleDefinition(
                        "custom:" + stem,
                        legacy.name(),
                        parent.id(),
                        VisualStyleDefinition.SourceLayer.USER,
                        draft.profile(),
                        draft.postProcess(),
                        stylesDir.resolve(stem + ".json"),
                        draft.overrides()
                );
                writePresetFile(def.userFilePath(), def, parent, false);
            }
            Files.createFile(marker);
            legacyImportChecked = true;
        } catch (IOException exception) {
            Metallum.LOGGER.warn("Unable to migrate legacy appearance slots to {}", stylesDir, exception);
        }
    }

    private void writePresetFile(
            final Path file,
            final VisualStyleDefinition definition,
            final VisualStyleDefinition parent
    ) throws IOException {
        writePresetFile(file, definition, parent, true);
    }

    private void writePresetFile(
            final Path file,
            final VisualStyleDefinition definition,
            final VisualStyleDefinition parent,
            final boolean replace
    ) throws IOException {
        Path absParent = file.toAbsolutePath().getParent();
        Files.createDirectories(absParent);
        Path tmp = Files.createTempFile(absParent, "style-", ".tmp");
        try {
            String json = VisualStyleJsonCodec.toJson(definition, parent);
            Files.writeString(tmp, json, StandardCharsets.UTF_8);
            if (replace) {
                try {
                    Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } else {
                Files.copy(tmp, file);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private Path resolveUserFile(final VisualStyleDefinition def) {
        if (def.userFilePath() != null) {
            return def.userFilePath();
        }
        String id = def.id();
        String stem = id.startsWith("custom:") ? id.substring("custom:".length()) : VisualStyleJsonCodec.slug(def.name());
        if (stem.isEmpty() || stem.contains("/") || stem.contains("\\") || stem.contains("..")) {
            throw new IllegalArgumentException("Unsafe style file stem: " + stem);
        }
        return stylesDir.resolve(stem + ".json");
    }

    private String allocateUniqueFileStem(final String name) {
        String base = VisualStyleJsonCodec.slug(name);
        if (fileStemAvailable(base)) {
            return base;
        }
        for (int suffix = 2; suffix < 10_000; suffix++) {
            String candidate = base + "-" + suffix;
            if (fileStemAvailable(candidate)) {
                return candidate;
            }
        }
        return base + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private boolean fileStemAvailable(final String stem) {
        return !Files.exists(stylesDir.resolve(stem + ".json"), LinkOption.NOFOLLOW_LINKS)
                && registry.find("custom:" + stem).isEmpty();
    }
}
