package com.metallum.client.gui.style;

import com.metallum.client.hdr.HdrConfig;
import com.metallum.client.hdr.HdrMode;
import com.metallum.client.hdr.HdrSourceEncoding;
import com.metallum.client.lighting.shader.EnvironmentShadowBindingAbi;
import com.metallum.client.material.labpbr.ThinSssConfig;
import com.metallum.client.renderer.SunShadowLayout;
import com.metallum.client.renderer.style.AppearancePreset;
import com.metallum.client.renderer.style.AppearancePresetStore;
import com.metallum.client.renderer.style.ColorGradingProfile;
import com.metallum.client.renderer.style.ContextOverrideProfile;
import com.metallum.client.renderer.style.LinearColor;
import com.metallum.client.renderer.style.StyleContext;
import com.metallum.client.renderer.style.StyleCustomization;
import com.metallum.client.renderer.style.TonemapOperator;
import com.metallum.client.renderer.style.VisualStyle;
import com.metallum.client.renderer.style.VisualStyleDefinition;
import com.metallum.client.renderer.style.VisualStyleJsonCodec;
import com.metallum.client.renderer.style.VisualStyleProfiles;
import com.metallum.client.renderer.style.VisualStyleRegistry;
import com.metallum.client.renderer.style.VisualStyleRuntime;
import com.metallum.client.renderer.style.WaterStyleProfile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Verifies the data-driven Stage 1+2 Style Editor architecture:
 * - Parameter registry exposing ~46 engine parameters across 5 categories, no restart flags, dependency gates
 * - Three-layer JSON StyleRegistry (unlimited styles, extends inheritance, cycle protection, lenient fallback)
 * - FilePresetRepository CRUD, sparse delta JSON export/import, legacy migration, and hot reload
 * - Edit session live preview (including ThinSssConfig.runtimeStrength), honest rollback, and commit persistence
 * - Expanded 640-byte GPU EnvironmentShadow uniform contract
 */
public final class StyleEditorArchitectureTests {
    private StyleEditorArchitectureTests() {
    }

    public static void main(final String[] args) throws Exception {
        testRegistryFilteringAndDependencies();
        testColorConversionRoundTrip();
        testJsonStyleRegistryInheritanceAndFaultTolerance();
        testUnlimitedPresetRepositoryAndMigration();
        testPortablePresetsAndContexts();
        testLegacyMigrationResumesWithoutReplacingPresets();
        testEditSessionLivePreviewRollbackAndCommit();
        testGpuUniformStyleAbi();
        System.out.println("Style editor architecture tests passed");
    }

    private static void testRegistryFilteringAndDependencies() {
        boolean[] hdrOn = {true};
        boolean[] raysOn = {true};
        boolean[] giOn = {true};
        boolean[] sssOn = {true};
        StyleParameterRegistry registry = StyleParameterRegistry.createWithFeatureGates(
                new StyleParameterRegistry.FeatureGateProvider() {
                    @Override public boolean isHdrEnabled() { return hdrOn[0]; }
                    @Override public boolean isGodRaysEnabled() { return raysOn[0]; }
                    @Override public boolean isGiEnabled() { return giOn[0]; }
                    @Override public boolean isThinSssEnabled() { return sssOn[0]; }
                }
        );

        List<StyleCategory> visible = registry.nonEmptyCategories();
        require(visible.equals(List.of(
                        StyleCategory.BASIC,
                        StyleCategory.CELESTIAL,
                        StyleCategory.ATMOSPHERE,
                        StyleCategory.WATER,
                        StyleCategory.LIGHTING_MATERIALS,
                        StyleCategory.COLOR_POST,
                        StyleCategory.DIMENSIONS)),
                "Expected all 7 implemented engine parameter categories to be visible");
        require(registry.byCategory(StyleCategory.BASIC).size() == 10, "Expected 10 General parameters");
        require(registry.byCategory(StyleCategory.CELESTIAL).size() == 17, "Expected 17 Celestial parameters");
        require(registry.byCategory(StyleCategory.ATMOSPHERE).size() == 12, "Expected 12 Atmosphere parameters");
        require(registry.byCategory(StyleCategory.WATER).size() == 15, "Expected 15 Water parameters");
        require(registry.byCategory(StyleCategory.LIGHTING_MATERIALS).size() == 8,
                "Expected 8 Light & Materials parameters");
        require(registry.byCategory(StyleCategory.COLOR_POST).size() == 17,
                "Expected 17 Color & Post-Processing parameters");
        require(registry.byCategory(StyleCategory.DIMENSIONS).size() == 15,
                "Expected 15 Dimensions contextual override parameters");
        require(registry.all().stream().noneMatch(StyleParameterSpec::requiresRestart),
                "No style parameter must require a game restart in Stage 1+2 / 3A / 3B");

        StyleDraft vanillaDraft = StyleDraft.defaultsFor(VisualStyle.VANILLA, "Vanilla");
        StyleParameterSpec<?> sunsetSpec = findSpec(registry, "sunset_warmth");
        require(!sunsetSpec.availability(vanillaDraft).available(),
                "Sunset warmth must be disabled when high and horizon sun colors are equal");
        StyleParameterSpec<?> waterDisplacement = findSpec(registry, "water_displacement_strength");
        require(!waterDisplacement.availability(vanillaDraft).available(),
                "Water optical parameters must be disabled when water_enhanced is false");

        StyleDraft realismDraft = StyleDraft.defaultsFor(VisualStyle.REALISM, "Realism");
        @SuppressWarnings("unchecked")
        StyleParameterSpec<Float> mist = (StyleParameterSpec<Float>) findSpec(registry, "atmo_mist_density");
        StyleDraft hazy = mist.set(realismDraft, 0.77f).withFogStart(0.34f).withNightCoolness(0.3f).withSunsetWarmth(0.5f);
        require(hazy.effectiveProfile().atmosphere().mistDensity() == 0.77f
                        && mist.defaultValue(hazy).equals(mist.get(realismDraft)),
                "Mist must survive nearby controls and reset to the parent");
        var parent = realismDraft.toDefinition();
        var json = VisualStyleJsonCodec.toJson(hazy.toDefinition(), parent);
        var raw = VisualStyleJsonCodec.parseRaw(json, "custom:hazy");
        require(VisualStyleJsonCodec.resolveAgainstParent(raw, parent, VisualStyleDefinition.SourceLayer.USER,
                        null, false).profile().atmosphere().mistDensity() == 0.77f,
                "Custom mist must survive sparse JSON export and import");
        require(sunsetSpec.availability(realismDraft).available(),
                "Sunset warmth must be enabled for Realism base style");
        require(waterDisplacement.availability(realismDraft).available(),
                "Water optical parameters must be enabled when water_enhanced is true");

        StyleParameterSpec<Float> cloudRim = (StyleParameterSpec<Float>) findSpec(registry, "cloud_rim");
        StyleDraft cloudEdited = cloudRim.set(realismDraft, 0.72f).withFogStart(0.68f);
        require(!vanillaDraft.profile().clouds().active() && realismDraft.profile().clouds().active()
                        && Math.abs(cloudRim.get(cloudEdited) - 0.72f) < 1.0e-5f
                        && Math.abs(cloudRim.defaultValue(cloudEdited) - cloudRim.get(realismDraft)) < 1.0e-5f
                        && !cloudEdited.sameValues(realismDraft),
                "Cloud sliders must update the live draft, preserve inherited reset and survive unrelated edits");

        // WaterDraft preserves slider values while disabled and sanitizes to GPU profile
        StyleParameterSpec<Boolean> waterEnhanced = (StyleParameterSpec<Boolean>) findSpec(registry, "water_enhanced");
        StyleDraft disabledWaterDraft = waterEnhanced.set(realismDraft, false);
        require(disabledWaterDraft.waterDraft().causticStrength() > 0.0f
                        && disabledWaterDraft.profile().water().causticStrength() == 0.0f,
                "Disabled WaterDraft must preserve user slider values while emitting a clean disabled WaterStyleProfile");
        StyleDraft reenabledWaterDraft = waterEnhanced.set(disabledWaterDraft, true);
        require(Math.abs(reenabledWaterDraft.profile().water().causticStrength()
                        - realismDraft.profile().water().causticStrength()) < 1.0e-5f,
                "Re-enabling water optics must restore preserved WaterDraft slider values");

        StyleParameterSpec<?> hdrSpec = findSpec(registry, "hdr_strength");
        StyleParameterSpec<?> raysSpec = findSpec(registry, "god_ray_intensity");
        StyleParameterSpec<Float> haze = (StyleParameterSpec<Float>) findSpec(registry, "heat_haze_strength");
        require(haze.get(realismDraft) == 1.0f && haze.get(haze.set(realismDraft, 0f)) == 0f
                        && haze.get(haze.set(realismDraft, 0.4f).withPlantSwayStrength(0f)
                                .withLocalGodRayStrength(0.5f)) == 0.4f,
                "Heat haze must preserve its default, zero and intermediate values across style edits");
        StyleParameterSpec<Float> sway = (StyleParameterSpec<Float>) findSpec(registry, "plant_sway_strength");
        require(sway.get(realismDraft) == 1.0f && sway.get(sway.set(realismDraft, 0f)) == 0f
                        && sway.get(sway.set(realismDraft, 2f).withLocalGodRayStrength(0.5f)) == 2f,
                "Plant sway default, off and maximum must survive unrelated edits");
        StyleParameterSpec<?> localRaysSpec = findSpec(registry, "local_god_ray_strength");
        StyleParameterSpec<?> giSpec = findSpec(registry, "gi_diffuse_strength");
        StyleParameterSpec<?> sssUserSpec = findSpec(registry, "thin_sss_strength");
        hdrOn[0] = false;
        raysOn[0] = false;
        giOn[0] = false;
        sssOn[0] = false;
        require(!hdrSpec.availability(realismDraft).available()
                        && !raysSpec.availability(realismDraft).available()
                        && !localRaysSpec.availability(realismDraft).available()
                        && !giSpec.availability(realismDraft).available()
                        && !sssUserSpec.availability(realismDraft).available(),
                "Disabled Graphics features must automatically disable linked Style sliders");

        hdrOn[0] = true;
        raysOn[0] = true;
        giOn[0] = true;
        sssOn[0] = true;
        require(registry.filter(StyleCategory.BASIC, "", true, realismDraft).isEmpty(),
                "Modified-only filter must be empty on unmodified base style");
        StyleDraft edited = realismDraft.withHdrStrength(1.35f);
        List<StyleParameterSpec<?>> modified = registry.filter(StyleCategory.BASIC, "", true, edited);
        require(modified.size() == 1 && modified.getFirst().id().equals("hdr_strength"),
                "Modified-only filter must isolate only changed parameters");
        require(registry.filter(StyleCategory.BASIC, "caustic", false, edited).size() == 1,
                "Search across categories must match water_caustic_strength");

        // Linked controls share underlying draft state without duplication
        StyleParameterSpec<Float> lightSssSpec = (StyleParameterSpec<Float>) findSpec(registry, "light_thin_sss_strength");
        StyleDraft sssEdited = lightSssSpec.set(realismDraft, 1.45f);
        require(Math.abs(((StyleParameterSpec<Float>) sssUserSpec).get(sssEdited) - 1.45f) < 1.0e-5f,
                "BASIC and LIGHTING_MATERIALS Thin SSS controls must mutate the same draft field");
        StyleParameterSpec<Float> lightLocalRaysSpec =
                (StyleParameterSpec<Float>) findSpec(registry, "light_local_god_ray_strength");
        StyleDraft localRaysEdited = lightLocalRaysSpec.set(realismDraft, 0.45f);
        require(Math.abs(((StyleParameterSpec<Float>) localRaysSpec).get(localRaysEdited) - 0.45f) < 1.0e-5f
                        && Math.abs(localRaysEdited.profile().localGodRayStrength() - 0.45f) < 1.0e-5f,
                "BASIC and LIGHTING_MATERIALS Local God Ray controls must mutate the same draft field");
        StyleParameterSpec<TonemapOperator> tonemapSpec = (StyleParameterSpec<TonemapOperator>) findSpec(registry, "tonemap_operator");
        require(tonemapSpec.controlType() == StyleControlType.CYCLE, "tonemap_operator must be CYCLE");
        StyleParameterSpec<?> lutPickerSpec = findSpec(registry, "lut_id");
        StyleParameterSpec<?> lutStrengthSpec = findSpec(registry, "lut_strength");
        require(lutPickerSpec.controlType() == StyleControlType.RESOURCE_PICKER, "lut_id must be RESOURCE_PICKER");
        require(!lutStrengthSpec.availability(realismDraft).available(),
                "lut_strength must be disabled when lut_id is none");
        StyleDraft lutSelected = realismDraft.withColorGrading(realismDraft.colorGrading().withLutId("metallum:warm_film"));
        require(lutStrengthSpec.availability(lutSelected).available(),
                "lut_strength must enable when a LUT is selected");
    }

    private static void testColorConversionRoundTrip() {
        LinearColor base = new LinearColor(0.85f, 0.42f, 0.16f);
        int argb = StyleParameterSpec.linearToSrgbArgb(base);
        LinearColor roundTrip = StyleParameterSpec.srgbArgbToLinear(argb, 1.0f);
        require(Math.abs(base.red() - roundTrip.red()) < 0.02f
                        && Math.abs(base.green() - roundTrip.green()) < 0.02f
                        && Math.abs(base.blue() - roundTrip.blue()) < 0.02f,
                "sRGB <-> LinearColor conversion drifted beyond 8-bit quantization tolerance");

        LinearColor hdr = new LinearColor(1.80f, 0.90f, 0.45f);
        int hdrArgb = StyleParameterSpec.linearToSrgbArgb(hdr);
        LinearColor hdrRoundTrip = StyleParameterSpec.srgbArgbToLinear(hdrArgb, 1.80f);
        require(Math.abs(hdr.red() - hdrRoundTrip.red()) < 0.03f,
                "HDR color scale must survive sRGB picker round-trip");
    }

    private static void testJsonStyleRegistryInheritanceAndFaultTolerance() throws Exception {
        Path tempDir = Files.createTempDirectory("metallum-style-json-");
        try {
            // 6th custom style inheriting from realism, overriding only 2 fields + corrupt style + cycle style
            Files.writeString(tempDir.resolve("aurora_nights.json"), """
                    {
                      "schemaVersion": 1,
                      "id": "custom:aurora_nights",
                      "name": "Aurora Nights",
                      "extends": "metallum:realism",
                      "water": {
                        "causticStrength": 0.92,
                        "displacementStrength": 0.44
                      },
                      "lighting": {
                        "giDiffuseStrength": 1.18
                      }
                    }
                    """);
            Files.writeString(tempDir.resolve("broken.json"), "{ invalid json!");
            Files.writeString(tempDir.resolve("cycle_a.json"), """
                    {"schemaVersion": 1, "id": "custom:cycle_a", "name": "Cycle A", "extends": "custom:cycle_b"}
                    """);
            Files.writeString(tempDir.resolve("cycle_b.json"), """
                    {"schemaVersion": 1, "id": "custom:cycle_b", "name": "Cycle B", "extends": "custom:cycle_a"}
                    """);

            VisualStyleRegistry registry = new VisualStyleRegistry(VisualStyleRegistry.class.getClassLoader(), tempDir);
            require(registry.all().size() >= 6,
                    "Registry must load built-in styles plus additional unlimited JSON styles (6+)");
            VisualStyleDefinition aurora = registry.find("custom:aurora_nights")
                    .orElseThrow(() -> new AssertionError("6th custom JSON style missing"));
            require(Math.abs(aurora.profile().water().causticStrength() - 0.92f) < 1.0e-5f
                            && Math.abs(aurora.profile().water().displacementStrength() - 0.44f) < 1.0e-5f
                            && Math.abs(aurora.profile().giDiffuseStrength() - 1.18f) < 1.0e-5f
                            && Math.abs(aurora.profile().celestialLighting().sunIntensityScale()
                                    - VisualStyleProfiles.profile(VisualStyle.REALISM).celestialLighting().sunIntensityScale()) < 1.0e-5f,
                    "Sparse extends inheritance must preserve parent fields while applying overrides");
            require(registry.find("custom:cycle_a").isPresent(),
                    "Cycle guard must resolve safely without crashing");
        } finally {
            deleteRecursively(tempDir);
        }
    }

    private static void testUnlimitedPresetRepositoryAndMigration() throws Exception {
        Path tempDir = Files.createTempDirectory("metallum-style-repo-");
        try {
            Path legacyFile = tempDir.resolve(AppearancePresetStore.FILE_NAME);
            AppearancePresetStore legacyStore = new AppearancePresetStore(legacyFile);
            AppearancePreset legacy1 = new AppearancePreset("Legacy Dawn", VisualStyle.NATURAL,
                    1.20f, 0.28f, 0.45f, new StyleCustomization(0.80f, 0.65f, 0.30f), 1.15f);
            legacyStore.save(1, legacy1);

            Path stylesDir = Files.createDirectory(tempDir.resolve("styles"));
            VisualStyleRegistry reg = new VisualStyleRegistry(VisualStyleRegistry.class.getClassLoader(), stylesDir);
            FilePresetRepository repo = new FilePresetRepository(reg, stylesDir, legacyStore);
            List<PresetEntry> initial = repo.listAll();
            require(initial.size() == 5 && initial.stream().noneMatch(e -> e.id().equals("metallum:natural"))
                            && reg.find("metallum:natural").isPresent(),
                    "Repository must expose 4 built-in styles plus migrated legacy preset");
            require(initial.stream().anyMatch(e -> !e.builtIn() && e.name().equals("Legacy Dawn")),
                    "Legacy slot 1 must migrate into user presets without data loss");

            // Save 6 more user presets (> 3 old slot limit!)
            for (int i = 1; i <= 6; i++) {
                StyleDraft customDraft = StyleDraft.defaultsFor(VisualStyle.REALISM, "Custom Look " + i)
                        .withHeatHazeStrength(i * 0.125f).withPlantSwayStrength(i * 0.25f).withHdrStrength(1.0f + i * 0.1f);
                repo.saveNew(customDraft.toDefinition(), null);
            }
            List<PresetEntry> all = repo.listAll();
            long userCount = all.stream().filter(e -> !e.builtIn()).count();
            require(userCount == 7, "Repository must support unlimited (>3) user presets, found " + userCount);

            PresetEntry target = all.stream().filter(e -> e.name().equals("Custom Look 3")).findFirst().orElseThrow();
            PresetEntry renamed = repo.rename(target, "Golden Canyon", target.parentDefinition());
            require(renamed.name().equals("Golden Canyon")
                            && !renamed.id().equals(renamed.definition().parentId()),
                    "Rename must persist updated preset name without introducing self-inheritance");

            String json = repo.exportJson(renamed.definition(), renamed.parentDefinition());
            VisualStyleDefinition imported = repo.importJson(json);
            require(imported.profile().heatHazeStrength() == 0.375f, "Preset lost heat haze on save or import");
            require(imported.profile().plantSwayStrength() == 0.75f, "Preset lost plant sway on save or import");
            require(imported.name().equals(renamed.name()) && imported.profile().equals(renamed.definition().profile()),
                    "Clipboard JSON export/import must round-trip identically");

            boolean rejectedInvalid = false;
            try {
                repo.importJson("{not valid json");
            } catch (IllegalArgumentException expected) {
                rejectedInvalid = true;
            }
            require(rejectedInvalid, "Malformed preset JSON must be rejected");

            repo.delete(renamed);
            require(repo.listAll().stream().noneMatch(e -> e.id().equals(renamed.id())),
                    "Deleted preset must be removed from repository");
        } finally {
            deleteRecursively(tempDir);
        }
    }

    private static void testPortablePresetsAndContexts() throws Exception {
        Path dir = Files.createTempDirectory("metallum-style-copy-");
        try {
            var loader = VisualStyleRegistry.class.getClassLoader();
            var registry = new VisualStyleRegistry(loader, dir);
            var repo = new FilePresetRepository(registry, dir, null);
            var session = new StyleEditSession(repo, new RecordingBridge());
            session.selectPreset(session.presets().stream()
                    .filter(entry -> entry.id().equals(VisualStyle.PAINTERLY.styleId())).findFirst().orElseThrow());
            var draft = session.draft().withColorGrading(session.draft().colorGrading().withExposureEv(-1.60f));
            for (var context : StyleContext.values()) {
                draft = draft.withActiveContext(context).withActiveContextDraft(
                        new StyleDraft.ContextDraft(true, ContextOverrideProfile.EMPTY.withExposureOffsetEv(-1.25f)));
            }
            session.updateDraft(draft);
            session.saveAsNew("Original");
            require(session.draft().sameValues(draft), "Save As dropped dimension overrides");
            var edited = draft.withActiveContext(StyleContext.CAVE)
                    .withActiveContextDraft(new StyleDraft.ContextDraft(true, ContextOverrideProfile.EMPTY
                            .withExposureOffsetEv(0.72f).withFogDensityScale(1.3f)));
            session.updateDraft(edited);
            var saved = session.overwriteActive();
            require(saved.toDraft().sameValues(edited), "Overwrite must preserve all contexts");
            var original = session.renameActive("Renamed");
            require(original.toDraft().sameValues(edited), "Rename must preserve all contexts");
            var copy = session.duplicateActive("Duplicate");
            require(!original.id().equals(copy.definition().parentId()), "A duplicate cannot depend on its original");

            // Simulate a child created by a previous version with no explicit values.
            var child = new VisualStyleDefinition("custom:legacy", "Legacy copy", original.id(),
                    VisualStyleDefinition.SourceLayer.USER, edited.profile(), edited.postProcess(), null, edited.overrides());
            Files.writeString(dir.resolve("legacy.json"), VisualStyleJsonCodec.toJson(child, original.definition()));
            session.reloadPresets();
            session.selectPreset(session.presets().stream().filter(e -> e.id().equals(child.id())).findFirst().orElseThrow());
            Path clean = dir.resolve("clean");
            var receiver = new StyleEditSession(new FilePresetRepository(
                    new VisualStyleRegistry(loader, clean), clean, null), new RecordingBridge());
            for (String payload : List.of(session.exportActiveJson(), session.exportActiveShareCode())) {
                require(receiver.importFromJson(payload).toDraft().sameValues(edited),
                        "Import into a fresh profile must preserve the original and its contextual edits");
            }
            repo.delete(original);
            var reopened = new VisualStyleRegistry(loader, dir);
            for (String id : List.of(child.id(), copy.id())) {
                var def = reopened.find(id).orElseThrow();
                require(VisualStyle.PAINTERLY.styleId().equals(def.parentId())
                                && def.profile().equals(edited.profile()) && def.postProcess().equals(edited.postProcess())
                                && def.overrides().equals(edited.overrides()),
                        "Deleting an original changed its copy " + id);
            }
        } finally {
            deleteRecursively(dir);
        }
    }

    private static void testLegacyMigrationResumesWithoutReplacingPresets() throws Exception {
        Path tempDir = Files.createTempDirectory("metallum-style-migration-");
        try {
            Path legacyFile = tempDir.resolve(AppearancePresetStore.FILE_NAME);
            AppearancePresetStore legacyStore = new AppearancePresetStore(legacyFile);
            AppearancePreset dawn = new AppearancePreset("Legacy Dawn", VisualStyle.NATURAL,
                    1.20f, 0.28f, 0.45f, new StyleCustomization(0.80f, 0.65f, 0.30f), 1.15f);
            AppearancePreset dusk = new AppearancePreset("Legacy Dusk", VisualStyle.TWILIGHT,
                    1.30f, 0.32f, 0.42f, new StyleCustomization(0.72f, 0.60f, 0.35f), 1.25f);
            legacyStore.save(1, dawn);
            legacyStore.save(2, dusk);
            legacyStore.saveActive(dawn);
            String originalLegacy = Files.readString(legacyFile);

            Path stylesDir = Files.createDirectory(tempDir.resolve("styles"));
            VisualStyleRegistry registry = new VisualStyleRegistry(VisualStyleRegistry.class.getClassLoader(), stylesDir);
            VisualStyleDefinition parent = registry.resolveOrDefault(dawn.style().styleId());
            StyleDraft dawnDraft = StyleDraft.fromAppearancePreset(dawn);
            Path dawnFile = stylesDir.resolve("earlier-import.json");
            String dawnId = "custom:earlier-dawn";
            var imported = new VisualStyleDefinition(dawnId, dawn.name(), parent.id(),
                    VisualStyleDefinition.SourceLayer.USER, dawnDraft.profile(), dawnDraft.postProcess(), dawnFile);
            String earlierImport = VisualStyleJsonCodec.toJson(imported, parent);
            Files.writeString(dawnFile, earlierImport);

            Path userFile = stylesDir.resolve("another-filename.json");
            String userId = "custom:" + VisualStyleJsonCodec.slug(dusk.name());
            var unrelated = new VisualStyleDefinition(userId, "My Saved Style", parent.id(),
                    VisualStyleDefinition.SourceLayer.USER, parent.profile(), parent.postProcess(), userFile);
            String userStyle = VisualStyleJsonCodec.toJson(unrelated, parent);
            Files.writeString(userFile, userStyle);

            FilePresetRepository repo = new FilePresetRepository(registry, stylesDir, legacyStore);
            List<PresetEntry> migrated = repo.listAll();
            require(migrated.stream().filter(entry -> entry.name().equals(dawn.name())).count() == 1
                            && migrated.stream().anyMatch(entry -> entry.id().equals(dawnId)),
                    "Resuming an old import duplicated or changed the existing preset ID");
            require(migrated.stream().anyMatch(entry -> entry.id().equals(userId)
                            && entry.name().equals(unrelated.name())),
                    "Legacy import reused a user preset ID from a different file");
            PresetEntry importedDusk = migrated.stream().filter(entry -> entry.name().equals(dusk.name()))
                    .findFirst().orElseThrow();
            require(!importedDusk.id().equals(userId) && Files.readString(dawnFile).equals(earlierImport)
                            && Files.readString(userFile).equals(userStyle),
                    "Resuming migration must leave both existing preset files intact");
            require(Files.readString(legacyFile).equals(originalLegacy) && legacyStore.loadActive().orElseThrow().equals(dawn),
                    "Legacy import modified the original slots or active look");

            repo.delete(importedDusk);
            FilePresetRepository reopened = new FilePresetRepository(registry, stylesDir, legacyStore);
            require(reopened.listAll().stream().noneMatch(entry -> entry.name().equals(dusk.name())),
                    "A completed migration must not restore a preset the user deleted");
        } finally {
            deleteRecursively(tempDir);
        }
    }

    private static void testEditSessionLivePreviewRollbackAndCommit() throws Exception {
        Path tempDir = Files.createTempDirectory("metallum-style-session-");
        try {
            Path stylesDir = tempDir.resolve("styles");
            VisualStyleRegistry reg = new VisualStyleRegistry(VisualStyleRegistry.class.getClassLoader(), stylesDir);
            FilePresetRepository repo = new FilePresetRepository(reg, stylesDir, null);
            RecordingBridge bridge = new RecordingBridge();
            StyleEditSession session = new StyleEditSession(repo, bridge);

            require(!session.isDirty() && !session.hasSessionChanges(),
                    "Fresh session must start clean");

            PresetEntry painterly = session.presets().stream()
                    .filter(e -> e.id().equals(FilePresetRepository.builtInId(VisualStyle.PAINTERLY)))
                    .findFirst().orElseThrow();
            session.selectPreset(painterly);
            require(bridge.previewCalls == 1 && bridge.liveDraft.baseStyle() == VisualStyle.PAINTERLY,
                    "Selecting a preset must preview live immediately");

            session.updateDraft(session.draft().withHdrStrength(1.55f).withThinSssStrength(1.42f));
            require(session.isDirty() && bridge.previewCalls == 2,
                    "Editing parameters must mark dirty and update live preview");

            session.rollback();
            require(bridge.rollbackCalls == 1 && !bridge.committed,
                    "Cancel rollback must restore baseline without committing");

            PresetEntry saved = session.saveAsNew("My Painterly");
            require(!saved.builtIn() && !session.isDirty(),
                    "Save-as must create a user preset and clear dirty marker");

            session.commit();
            require(bridge.committed && !bridge.clearActiveOverride && bridge.committedPreset.name().equals("My Painterly"),
                    "Commit on custom preset must persist active appearance");

            // ThinSssConfig live runtimeStrength without restart
            float prev = ThinSssConfig.runtimeStrength();
            try {
                ThinSssConfig.setRuntimeStrength(1.65f);
                require(Math.abs(ThinSssConfig.runtimeStrength() - 1.65f) < 1.0e-5f,
                        "ThinSssConfig.runtimeStrength must update live in memory");
            } finally {
                ThinSssConfig.setRuntimeStrength(prev);
            }
        } finally {
            deleteRecursively(tempDir);
        }
    }

    private static void testGpuUniformStyleAbi() {
        require(EnvironmentShadowBindingAbi.PARAMS_BYTES == 640
                        && SunShadowLayout.PARAMS_BYTES == 640
                        && EnvironmentShadowBindingAbi.STYLE_WATER_OPTICS_0_OFFSET == 512
                        && EnvironmentShadowBindingAbi.STYLE_LIGHTING_AND_SSS_OFFSET == 576
                        && EnvironmentShadowBindingAbi.STYLE_RESERVED_2_OFFSET == 624,
                "Expanded 640-byte environment style uniform ABI must remain 16-byte aligned");
        WaterStyleProfile customWater = new WaterStyleProfile(
                true, true, 0.65f, 0.38f, 0.90f, 0.35f, 0.40f, 0.85f,
                0.045f, 0.35f, 1.25f, new LinearColor(0.20f, 0.08f, 0.04f));
        VisualStyleRuntime.setFullAppearance("custom:test_water", VisualStyle.REALISM,
                StyleCustomization.defaults(VisualStyle.REALISM),
                new com.metallum.client.renderer.style.VisualStyleProfile(
                        VisualStyleProfiles.profile(VisualStyle.REALISM).celestialLighting(),
                        VisualStyleProfiles.profile(VisualStyle.REALISM).atmosphere(),
                        customWater,
                        1.15f,
                        0.88f
                ));
        require(VisualStyleRuntime.activeStyleId().equals("custom:test_water")
                        && Math.abs(VisualStyleRuntime.activeWater().displacementStrength() - 0.38f) < 1.0e-5f
                        && Math.abs(VisualStyleRuntime.activeProfile().giDiffuseStrength() - 1.15f) < 1.0e-5f,
                "VisualStyleRuntime must serve arbitrary custom style IDs and full profiles zero-copy");
        VisualStyleRuntime.resetForTests();
    }

    private static StyleParameterSpec<?> findSpec(final StyleParameterRegistry registry, final String id) {
        return registry.all().stream()
                .filter(spec -> spec.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing parameter spec: " + id));
    }

    private static void deleteRecursively(final Path root) throws IOException {
        try (var stream = Files.walk(root)) {
            for (Path p : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class RecordingBridge implements StyleEditSession.RuntimeBridge {
        int previewCalls;
        int rollbackCalls;
        boolean committed;
        boolean clearActiveOverride;
        StyleDraft liveDraft;
        PresetEntry committedPreset;

        @Override
        public StyleEditSession.Snapshot capture() {
            return new StyleEditSession.Snapshot(
                    VisualStyle.VANILLA.styleId(),
                    VisualStyle.VANILLA,
                    StyleCustomization.defaults(VisualStyle.VANILLA),
                    VisualStyleProfiles.profile(VisualStyle.VANILLA),
                    ColorGradingProfile.DEFAULTS,
                    new HdrConfig(HdrMode.AUTO, HdrSourceEncoding.SRGB, 1.0f, 0.22f, false, false),
                    0.30f,
                    1.0f,
                    Optional.empty(),
                    Optional.empty()
            );
        }

        @Override
        public void preview(final StyleDraft draft, final StyleEditSession.Snapshot baseline) {
            previewCalls++;
            liveDraft = draft;
        }

        @Override
        public void rollback(final StyleEditSession.Snapshot baseline) {
            rollbackCalls++;
        }

        @Override
        public void commit(
                final StyleDraft draft,
                final PresetEntry selectedPreset,
                final boolean clearActiveOverride,
                final StyleEditSession.Snapshot baseline
        ) {
            this.committed = true;
            this.clearActiveOverride = clearActiveOverride;
            this.committedPreset = selectedPreset;
        }
    }
}
