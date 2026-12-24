package com.metallum.client.renderer.style;

import com.metallum.Metallum;
import com.metallum.client.hdr.HdrConfig;
import com.metallum.client.lighting.GodRayVisibilityDiagnostic;
import com.metallum.client.material.labpbr.ThinSssConfig;
import com.metallum.client.renderer.RendererConfig;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Optional;

/** Startup/settings storage bridge; never called by a frame loop. */
public final class AppearanceSettings {
    private static final String ACTIVE_STYLE_JSON = "metallum-active-style.json";

    private AppearanceSettings() { }

    public static AppearancePresetStore store() {
        return new AppearancePresetStore(FabricLoader.getInstance().getConfigDir()
                .resolve(AppearancePresetStore.FILE_NAME));
    }

    public static Path activeStyleJsonPath() {
        return FabricLoader.getInstance().getConfigDir().resolve(ACTIVE_STYLE_JSON);
    }

    public static void selectBuiltIn(final RendererConfig renderer) throws IOException {
        saveSelection(renderer, null, null, null);
    }

    /** An ordinary quick selection clears both overrides but retains the independent HDR/SSS controls. */
    public static void saveSelection(final RendererConfig renderer, final VisualStyleDefinition definition,
                                     final AppearancePreset preset, final HdrConfig hdr) throws IOException {
        Path dir = FabricLoader.getInstance().getConfigDir();
        Files.createDirectories(dir);
        var backups = new ArrayList<Backup>();
        try {
            backups.add(Backup.capture(dir.resolve(AppearancePresetStore.FILE_NAME)));
            if (preset == null) {
                store().clearActive();
            } else if (definition == null) {
                store().saveBuiltInSelection(preset.godRayIntensity());
            } else {
                store().saveActive(preset);
            }
            backups.add(Backup.capture(activeStyleJsonPath()));
            if (definition == null) {
                clearActiveFullDefinition();
            } else {
                saveActiveFullDefinition(definition);
            }
            if (hdr != null) {
                backups.add(Backup.capture(dir.resolve(HdrConfig.FILE_NAME)));
                hdr.saveChecked();
            }
            if (preset != null && preset.thinSssStrength() != ThinSssConfig.requestedStrength()) {
                backups.add(Backup.capture(dir.resolve(ThinSssConfig.FILE_NAME)));
                ThinSssConfig.saveStrengthChecked(preset.thinSssStrength());
            }
            // This atomic write is the last operation that can fail. Only then
            // is the new selection visible to RendererConfig.load().
            renderer.saveChecked(dir);
        } catch (IOException | RuntimeException failure) {
            for (Backup backup : backups.reversed()) {
                try {
                    backup.restore();
                } catch (IOException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
            }
            if (failure instanceof IOException io) throw io;
            throw new IOException("Could not save visual style", failure);
        }
        for (Backup backup : backups) {
            if (backup.original() != null) {
                try {
                    Files.deleteIfExists(backup.original());
                } catch (IOException failure) {
                    Metallum.LOGGER.warn("Unable to remove temporary appearance backup", failure);
                }
            }
        }
        if (preset != null) ThinSssConfig.applySavedStrength(preset.thinSssStrength());
    }

    private record Backup(Path target, Path original) {
        static Backup capture(Path target) throws IOException {
            if (Files.notExists(target)) return new Backup(target, null);
            if (!Files.isRegularFile(target)) throw new IOException("Invalid settings file " + target);
            Path copy = Files.createTempFile(target.getParent(), "appearance-backup-", ".tmp");
            try {
                Files.copy(target, copy, StandardCopyOption.REPLACE_EXISTING);
                return new Backup(target, copy);
            } catch (IOException failure) {
                Files.deleteIfExists(copy);
                throw failure;
            }
        }

        void restore() throws IOException {
            if (original == null) Files.deleteIfExists(target);
            else Files.move(original, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static void saveActiveFullDefinition(final VisualStyleDefinition definition) throws IOException {
        Path path = activeStyleJsonPath();
        Files.createDirectories(path.toAbsolutePath().getParent());
        VisualStyleDefinition parent = VisualStyleRegistry.global().copyBase(definition, null);
        String json = VisualStyleJsonCodec.toJson(definition, parent);
        Path tmp = Files.createTempFile(path.getParent(), "active-style-", ".tmp");
        try {
            Files.writeString(tmp, json, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    public static void clearActiveFullDefinition() throws IOException {
        Files.deleteIfExists(activeStyleJsonPath());
    }

    public static Optional<VisualStyleDefinition> loadActiveFullDefinition() {
        Path path = activeStyleJsonPath();
        if (!Files.isRegularFile(path)) {
            return Optional.empty();
        }
        try {
            String json = Files.readString(path, StandardCharsets.UTF_8);
            VisualStyleJsonCodec.RawStyleDocument raw = VisualStyleJsonCodec.parseRaw(json, "custom:active");
            VisualStyleRegistry registry = VisualStyleRegistry.global();
            VisualStyleDefinition parent = raw.parentId() != null
                    ? registry.resolveOrDefault(raw.parentId())
                    : registry.resolveOrDefault(VisualStyle.REALISM.styleId());
            return Optional.of(VisualStyleJsonCodec.resolveAgainstParent(
                    raw, parent, VisualStyleDefinition.SourceLayer.USER, path, true));
        } catch (IOException | RuntimeException exception) {
            Metallum.LOGGER.warn("Unable to read active full style JSON; preserving file", exception);
            return Optional.empty();
        }
    }

    public static void setGodRayIntensity(final float intensity) {
        try {
            store().saveGodRayIntensity(intensity);
            GodRayVisibilityDiagnostic.setIntensity(intensity);
        } catch (IOException exception) {
            Metallum.LOGGER.warn("Unable to save god-ray intensity; preserving applied setting and preset file", exception);
        }
    }

    public static void initialize() {
        VisualStyleRegistry.global().reload();
        LutRegistry.global().reload();
        Optional<VisualStyleDefinition> fullActive = loadActiveFullDefinition();
        if (fullActive.isPresent()) {
            VisualStyleDefinition def = fullActive.get();
            VisualStyle base = def.closestLegacyStyle(VisualStyleRegistry.global());
            AtmosphereProfile atmo = def.profile().atmosphere();
            StyleCustomization custom = new StyleCustomization(
                    def.postProcess().sunsetWarmth(),
                    Math.clamp(atmo.fogDistanceStartRatio(), 0.25f, 1.0f),
                    atmo.nightCoolWeight()
            );
            VisualStyleRuntime.initializeFull(def.id(), base, custom, def.effectiveProfile(),
                    def.postProcess().colorGrading(), def.overrides());
            ThinSssConfig.setRequestedStrength(def.postProcess().thinSssUserStrength());
            GodRayVisibilityDiagnostic.setIntensity(def.postProcess().godRayIntensity());
            ThinSssConfig.captureRendererStartupStrength();
            return;
        }
        try {
            var saved = store().loadActive().filter(preset -> preset.style() == VisualStyleRuntime.activeStyle());
            if (saved.isPresent()) {
                VisualStyleRuntime.initializeCustomization(saved.get().customization());
                ThinSssConfig.setRequestedStrength(saved.get().thinSssStrength());
            } else if (VisualStyleRuntime.activeStyle() == VisualStyle.NATURAL) {
                // Only a bare legacy selection upgrades. Saved edits still inherit the original palette.
                VisualStyleRuntime.initialize(VisualStyle.REALISM);
            }
            store().loadGodRayIntensity().ifPresent(GodRayVisibilityDiagnostic::setIntensity);
        } catch (IOException exception) {
            Metallum.LOGGER.warn("Unable to restore custom appearance; preserving preset file", exception);
        }
        ThinSssConfig.captureRendererStartupStrength();
    }
}
