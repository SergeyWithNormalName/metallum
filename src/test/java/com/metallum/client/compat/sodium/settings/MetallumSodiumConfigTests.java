package com.metallum.client.compat.sodium.settings;

import com.metallum.client.gui.*;

import com.metallum.client.lighting.reflection.ReflectionDistance;
import com.metallum.client.lighting.reflection.ReflectionSetting;
import com.metallum.client.lighting.reflection.ReflectionTechnology;
import com.metallum.client.lighting.reflection.SsrQuality;
import com.metallum.client.lighting.reflection.WaterReflectionConfig;
import com.metallum.client.lighting.reflection.WaterReflectionMode;
import com.metallum.client.material.labpbr.ThinSssConfig;
import com.metallum.client.material.labpbr.ThinSssMode;
import com.metallum.client.metalfx.MetalFxRenderSettings;
import com.metallum.client.metalfx.MetalFxUpscaling;
import com.metallum.client.metalfx.MetalFxUpscalingMode;
import com.metallum.client.metalfx.MetalFxTemporalScaling;
import com.metallum.client.metalfx.TemporalScalingMode;
import com.metallum.client.metalfx.OverlaySettings;
import com.metallum.client.metalfx.ResolutionOverlayMode;
import com.metallum.client.renderer.GlobalIlluminationMode;
import com.metallum.client.renderer.GraphicsPreset;
import com.metallum.client.renderer.HeatHazeConfig;
import com.metallum.client.renderer.RendererConfig;
import com.metallum.client.renderer.LightingPreset;
import com.metallum.client.renderer.GodRaysMode;
import com.metallum.client.renderer.AdvancedLightingLayout;
import com.metallum.client.renderer.SunShadowLayout;
import com.metallum.client.renderer.style.AppearancePreset;
import com.metallum.client.renderer.style.VisualStyle;
import com.metallum.client.renderer.interpolation.FrameRateMode;
import com.metallum.client.renderer.interpolation.FrameRateModeSettings;
import com.metallum.client.hdr.HdrConfig;
import com.metallum.client.hdr.HdrMode;
import com.metallum.client.hdr.HdrSourceEncoding;
import net.caffeinemc.mods.sodium.api.config.option.OptionFlag;
import net.caffeinemc.mods.sodium.client.config.ConfigManager;
import net.caffeinemc.mods.sodium.client.config.builder.ConfigBuilderImpl;
import net.caffeinemc.mods.sodium.client.config.structure.BooleanOption;
import net.caffeinemc.mods.sodium.client.config.structure.Config;
import net.caffeinemc.mods.sodium.client.config.structure.EnumOption;
import net.caffeinemc.mods.sodium.client.config.structure.IntegerOption;
import net.caffeinemc.mods.sodium.client.config.structure.ModOptions;
import net.caffeinemc.mods.sodium.client.config.structure.Option;
import net.caffeinemc.mods.sodium.client.config.structure.OptionGroup;
import net.caffeinemc.mods.sodium.client.config.structure.OptionPage;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import net.caffeinemc.mods.sodium.client.config.structure.ExternalButtonOption;

/** Verifies the restructured Sodium 0.9.1 config structure exposed by Metallum. */
public final class MetallumSodiumConfigTests {
    private MetallumSodiumConfigTests() {
    }

    public static void main(final String[] args) throws Exception {
        ConfigBuilderImpl builder = new ConfigBuilderImpl(
                ignored -> new ConfigManager.ModMetadata("Metallum", "test"),
                "metallum"
        );
        // Check the withdrawn beta file before the first lazy scaler load.
        try (IsolatedLoaderConfig fixture = new IsolatedLoaderConfig()) {
            var settings = fixture.temporary.resolve("config/metallum-metalfx-temporal.properties");
            Files.writeString(settings, "mode=temporal\nframeGeneration=true\n");
            require(MetalFxUpscaling.savedRequestedMode() == MetalFxUpscalingMode.TEMPORAL
                            && !MetalFxUpscaling.savedFrameInterpolation(),
                    "A previous beta choice must load as ordinary Temporal");
            MetalFxTemporalScaling.setRequestedMode(TemporalScalingMode.TEMPORAL);
            require(!Files.readString(settings).contains("frameGeneration"),
                    "Saving the scaler must drop the obsolete FI switch");
            MetalFxTemporalScaling.setRequestedMode(TemporalScalingMode.OFF);
            RendererConfig.resetForTesting();
        }
        try (IsolatedLoaderConfig fixture = new IsolatedLoaderConfig()) {
            testQuickSurface();
        }
        MetallumSodiumConfig.registerAdvancedConfig(builder);
        Collection<ModOptions> built = builder.build();
        require(built.size() == 1, "Metallum registered an unexpected Sodium config count");

        ModOptions options = built.iterator().next();
        require(options.configId().equals("metallum") && options.pages().size() == 2,
                "Metallum Sodium page was not registered under its own config");
        require(options.pages().getFirst() instanceof OptionPage,
                "Metallum registered an external page instead of its option page");
        List<OptionPage> pages = options.pages().stream().map(value -> (OptionPage) value).toList();
        OptionPage quickPage = pages.getFirst();
        OptionPage page = pages.get(1);
        require(quickPage.groups().size() == 1 && page.groups().size() == 2,
                "Expected one quick group and two detailed groups (Graphics, Style)");
        require(page.groups().get(0).name().equals(Component.translatable("metallum.options.group.graphics"))
                        && page.groups().get(1).name().equals(Component.translatable("metallum.options.group.style")),
                "Detailed groups must be Graphics and Style");
        for (OptionPage candidate : pages) {
            for (OptionGroup group : candidate.groups()) {
                require(!group.options().isEmpty(), "Empty Sodium groups can fail config bootstrap");
            }
        }

        Field idField = Option.class.getDeclaredField("id");
        idField.setAccessible(true);
        require(findOption(pages, idField, "dynamic_shadows") instanceof BooleanOption dynamicShadows
                        && (dynamicShadows.getFlags() == null || dynamicShadows.getFlags().isEmpty())
                        && dynamicShadows.getApplyHook() != null,
                "Dynamic shadows must be a live toggle that refreshes the preset label");

        require(findOption(pages, idField, "heat_haze") instanceof BooleanOption heatHaze
                        && (heatHaze.getFlags() == null || heatHaze.getFlags().isEmpty())
                        && heatHaze.getApplyHook() != null,
                "Heat haze must be a live toggle that refreshes the preset label");

        // Group 1: Summary / Quick Settings
        OptionGroup summary = quickPage.groups().getFirst();
        require(summary.options().size() == 2,
                "Advanced summary must expose only Graphics Preset and Visual Style");
        require(findOption(pages, idField, "thin_material_sss") instanceof EnumOption<?> thin
                        && thin.getEnumClass() == ThinSssMode.class
                        && thin.getFlags().contains(OptionFlag.REQUIRES_GAME_RESTART.getId())
                        && thin.getApplyHook() != null,
                "Thin SSS must be a restart selector that refreshes the preset label");
        Option godRays = findOptionOrNull(pages, idField, "god_rays");
        require(godRays instanceof EnumOption<?> godRaysEnum
                        && godRaysEnum.getEnumClass() == GodRaysMode.class,
                "Celestial God Rays selector must be available in Graphics settings");
        require(godRays.getFlags() == null
                        || !godRays.getFlags().contains(OptionFlag.REQUIRES_GAME_RESTART.getId()),
                "God Rays must apply to the current Metal device without a restart");
        require(!RendererConfig.defaults().celestialGodRays(),
                "Celestial God Rays must remain off in the renderer defaults");
        require(findOptionOrNull(pages, idField, "local_god_rays") == null,
                "The unified God Rays selector replaces the separate local toggle");
        require(page.groups().get(0).options().size() == 21,
                "Graphics must expose lighting, heat haze, reflection, smoothness/resolution, and overlay controls");
        require(page.groups().get(1).options().size() == 1
                        && findOptionOrNull(pages, idField, "style_visual_style") == null,
                "Style tab must expose only the appearance presets editor entrypoint");
        verifySettingsScreenLayoutContracts();
        require(findOption(pages, idField, "appearance_presets") instanceof ExternalButtonOption,
                "Named appearance preset editor must be accessible through a Sodium button");
        require(((ExternalButtonOption) findOption(pages, idField, "appearance_presets"))
                        .getCurrentScreenConsumer() != null,
                "Appearance preset button must open its editor");

        require(findOptionOrNull(pages, idField, "frame_rate_mode") == null,
                "Quality owns scaling in the standalone settings too");

        Option graphicsPreset = findOption(pages, idField, "graphics_preset");
        require(graphicsPreset instanceof EnumOption, "graphics_preset must be an EnumOption");
        require(((EnumOption<?>) graphicsPreset).getApplyHook() != null,
                "graphics_preset must have apply hook for resynchronizing coupled bindings");

        require(graphicsPreset.getFlags().contains(OptionFlag.REQUIRES_GAME_RESTART.getId()),
                "Graphics preset changes lighting startup policy and must advertise restart");

        Option visualStyle = findOption(pages, idField, "visual_style");
        require(visualStyle instanceof EnumOption,
                "Metallum visual_style Sodium option is missing or has the wrong type");
        require(visualStyle.getFlags() == null || !visualStyle.getFlags().contains(OptionFlag.REQUIRES_GAME_RESTART.getId()),
                "Metallum visual_style option must NOT require a game restart");

        Option metalfxUpscaling = findOption(pages, idField, "metalfx_upscaling");
        require(metalfxUpscaling instanceof EnumOption,
                "Metallum metalfx_upscaling Sodium option is missing or has the wrong type");
        @SuppressWarnings("unchecked")
        EnumOption<MetalFxUpscalingMode> upscaler = (EnumOption<MetalFxUpscalingMode>) metalfxUpscaling;
        require(upscaler.isValueAllowed(MetalFxUpscalingMode.OFF)
                        && upscaler.isValueAllowed(MetalFxUpscalingMode.SPATIAL)
                        && upscaler.isValueAllowed(MetalFxUpscalingMode.TEMPORAL)
                        && !upscaler.isValueAllowed(MetalFxUpscalingMode.SPATIAL_FI)
                        && !upscaler.isValueAllowed(MetalFxUpscalingMode.TEMPORAL_FI),
                "The upscaler menu must expose the three standalone modes");
        require(findOptionOrNull(pages, idField, "metalfx_fi") == null,
                "FI must be removed from settings UI");
        require(findOption(pages, idField, "metalfx_output_resolution") instanceof IntegerOption output
                        && output.getBinding().load() == 0,
                "Display settings must expose the world resolution and default to Native without a window");
        require(findOption(pages, idField, "metalfx_minimum_scale") instanceof IntegerOption minimum
                        && minimum.getBinding().load().equals(
                                MetalFxRenderSettings.load().minimumScale().sliderValue()),
                "Display settings must expose the saved dynamic resolution floor as a slider");
        require(findOption(pages, idField, "metalfx_target_frame_rate") instanceof IntegerOption target
                        && target.getBinding().load() == MetalFxRenderSettings.load().targetFps(),
                "Display settings must expose the saved FPS target as a slider");
        require(findOption(pages, idField, "metalfx_fps_limit") instanceof BooleanOption limit
                        && limit.getBinding().load().equals(MetalFxRenderSettings.isFpsLimitEnabled()),
                "Display settings must bind the FPS limiter independently of the target");

        Option hdrOption = findOption(pages, idField, "hdr_enabled");
        require(hdrOption instanceof BooleanOption,
                "Metallum HDR-enabled Sodium option is missing or has the wrong type");
        require(hdrOption.getFlags().contains(OptionFlag.REQUIRES_GAME_RESTART.getId()),
                "Metallum HDR-enabled option must require a full game restart");
        require(findOptionOrNull(pages, idField, "distant_light_grouping") == null,
                "Distant light grouping must be automatic");

        require(findOptionOrNull(pages, idField, "metalfx_resolution_overlay") == null,
                "Legacy single overlay selector must be replaced by modular overlay toggles");
        for (String overlayOptionId : new String[]{
                "overlay_fps", "overlay_resolution",
                "overlay_frame_timings", "overlay_frame_graphs", "overlay_presentation_details"
        }) {
            Option toggle = findOption(pages, idField, overlayOptionId);
            require(toggle instanceof BooleanOption, overlayOptionId + " must be a BooleanOption");
        }
        testModularOverlaySettings();

        // Group 2: Lighting & GI
        require(findOptionOrNull(pages, idField, "improved_lighting") == null,
                "improved_lighting toggle must not be exposed in settings UI");

        Option lightingPreset = findOption(pages, idField, "lighting_preset");
        require(lightingPreset instanceof EnumOption,
                "Metallum lighting-preset Sodium option is missing or has the wrong type");
        require(lightingPreset.getFlags().contains(OptionFlag.REQUIRES_GAME_RESTART.getId()),
                "Metallum lighting-preset option must require a full game restart");
        require(((EnumOption<?>) lightingPreset).getApplyHook() != null,
                "Detailed lighting Apply must resynchronize the Quick quality label");

        Option globalIllumination = findOption(pages, idField, "global_illumination");
        requireRestartBoolean(globalIllumination, "Dynamic Global Illumination");
        require(((BooleanOption) globalIllumination).getApplyHook() != null,
                "GI coupling must resynchronize Sodium values after Apply");

        RendererConfig dynamic = MetallumSettingsOptions.applyGlobalIlluminationSelection(
                RendererConfig.defaults(),
                true
        );
        require(dynamic.globalIllumination() == GlobalIlluminationMode.DYNAMIC
                        && dynamic.improvedLighting(),
                "Enabling production GI must also enable its Advanced Lighting prerequisite");
        RendererConfig diagnostic = MetallumSettingsOptions.applyGlobalIlluminationSelection(
                RendererConfig.defaults(), GlobalIlluminationMode.DYNAMIC_DIAGNOSTIC_5X);
        require(diagnostic.improvedLighting()
                        && diagnostic.globalIllumination() == GlobalIlluminationMode.DYNAMIC_DIAGNOSTIC_5X,
                "Diagnostic5x keeps Advanced/GI admission and its exact requested enum");
        require(MetallumSettingsOptions.applyGlobalIlluminationSelection(diagnostic, GlobalIlluminationMode.DYNAMIC)
                        .equals(dynamic), "Explicit normal selection reverses diagnostic request");
        RendererConfig advancedDisabled = MetallumSettingsOptions.applyImprovedLightingSelection(
                dynamic,
                false
        );
        require(advancedDisabled.globalIllumination() == GlobalIlluminationMode.OFF
                        && !advancedDisabled.improvedLighting(),
                "Disabling Advanced Lighting must fail closed to GI_OFF");

        RendererConfig lowLighting = MetallumSettingsOptions.applyLightingPresetSelection(
                dynamic, LightingPreset.PERFORMANCE
        );
        require(lowLighting.globalIllumination() == GlobalIlluminationMode.DYNAMIC
                        && lowLighting.lightingPreset() == LightingPreset.PERFORMANCE,
                "Selecting Low lighting must preserve GI");
        RendererConfig reenabledGiFromLow = MetallumSettingsOptions.applyGlobalIlluminationSelection(
                lowLighting, true
        );
        require(reenabledGiFromLow.globalIllumination() == GlobalIlluminationMode.DYNAMIC
                        && reenabledGiFromLow.lightingPreset() == LightingPreset.PERFORMANCE,
                "Enabling GI must preserve Low lighting");

        // Shadows group and experimental_shadows toggle are removed from the settings UI.
        require(findOptionOrNull(pages, idField, "experimental_shadows") == null,
                "experimental_shadows must not be exposed in settings UI");

        // Reflections (Merged into Graphics)
        Option reflectionWaterMode = findOption(pages, idField, "water_reflection_mode");
        require(reflectionWaterMode instanceof EnumOption,
                "water_reflection_mode option is missing or has the wrong type");
        @SuppressWarnings("unchecked")
        EnumOption<ReflectionTechnology> waterMode = (EnumOption<ReflectionTechnology>) reflectionWaterMode;
        for (ReflectionTechnology technology : ReflectionTechnology.values()) {
            require(waterMode.isValueAllowed(technology), "Missing reflection technology " + technology);
        }
        require(findOption(pages, idField, "ssr_quality") instanceof EnumOption<?> resolution
                        && resolution.getEnumClass() == SsrQuality.class
                        && findOption(pages, idField, "reflection_distance") instanceof EnumOption<?> distance
                        && distance.getEnumClass() == ReflectionDistance.class
                        && findOption(pages, idField, "reflection_all_surfaces") instanceof BooleanOption,
                "Reflection quality, distance and material coverage must be separate controls");
        require(findOptionOrNull(pages, idField, "geometry_reflection_field_width") == null,
                "The legacy Geometry range control must be hidden");

        // Post-Processing/HDR details, internal flags, and Experimental/Diagnostics options are hidden from settings UI.
        for (String hiddenId : new String[]{
                "cloud_reflections",
                "dense_light_optimization", "celestial_god_rays",
                "water_reflection_face_aware_appearance", "water_reflection_first_surface_integration",
                "water_reflection_representation_confidence", "water_caustics_strength",
                "source_encoding", "hdr_strength", "bloom_strength", "god_ray_intensity",
                "experimental_fp16", "voxel_preview_mode", "voxel_preview_level",
                "voxel_preview_slice", "voxel_debug_checksum", "god_ray_debug",
                "god_ray_debug_mode", "diagnostic_pattern", "gi_g4_debug_hud"
        }) {
            require(findOptionOrNull(pages, idField, hiddenId) == null,
                    hiddenId + " must not be exposed in settings UI");
        }

        // Test GraphicsPreset application and detection with its Advanced Lighting prerequisite.
        RendererConfig.load().withImprovedLighting(true).save();
        GraphicsPreset.apply(GraphicsPreset.PERFORMANCE);
        require(GraphicsPreset.detect() == GraphicsPreset.LOW,
                "Performance preset must detect after apply");
        GraphicsPreset.apply(GraphicsPreset.MEDIUM);
        require(GraphicsPreset.detect() == GraphicsPreset.MEDIUM,
                "Medium preset must detect after apply");
        GraphicsPreset.apply(GraphicsPreset.HIGH);
        require(GraphicsPreset.detect() == GraphicsPreset.HIGH,
                "High preset must select High Dynamic GI with hybrid reflections");
        GraphicsPreset.apply(GraphicsPreset.ULTRA);
        require(GraphicsPreset.detect() == GraphicsPreset.ULTRA
                        && RendererConfig.load().lightingPreset() == LightingPreset.ULTRA,
                "Ultra must keep its lighting budget and tier after applying");

        // Reflection mode is one of the explicit quality knobs; a mixed configuration displays Custom.
        WaterReflectionConfig.setMode(WaterReflectionMode.OFF);
        require(GraphicsPreset.detect() == GraphicsPreset.CUSTOM,
                "A reflection mode outside the selected quality table must display Custom");
        RendererConfig.load().withImprovedLighting(false).save();
        require(GraphicsPreset.detect() == GraphicsPreset.CUSTOM,
                "Vanilla must not claim an active Advanced Lighting quality preset");
        GraphicsPreset.apply(GraphicsPreset.MEDIUM);
        require(RendererConfig.load().improvedLighting() && GraphicsPreset.detect() == GraphicsPreset.MEDIUM
                        && GodRaysMode.detect() == GodRaysMode.SUN,
                "The shared Medium preset must enable Advanced Lighting and celestial rays");
        GodRaysMode.OFF.apply();
        require(GraphicsPreset.detect() == GraphicsPreset.CUSTOM,
                "Manual ray changes must invalidate the displayed quality preset");

        // Restore the deterministic Medium tier for the remaining config checks.
        RendererConfig.load().withImprovedLighting(true).save();
        GraphicsPreset.apply(GraphicsPreset.MEDIUM);

        // Exercise the same predicate used by the actual option-builder mixin.
        for (String path : List.of("general.fullscreen_resolution", "general.graphics_api", "quality.pixel_filtering_mode")) {
            require(!SodiumOptionFilter.isHiddenOnMetal(Identifier.fromNamespaceAndPath("sodium", path)),
                    path + " must remain available");
        }
        for (String path : List.of("performance.use_no_error_context", "quality.graphics", "quality.entity_shadows")) {
            Identifier optionId = Identifier.fromNamespaceAndPath("sodium", path);
            require(SodiumOptionFilter.isHiddenOnMetal(optionId), path + " must be hidden on Metal");
        }
        require(!SodiumOptionFilter.isHiddenOnMetal(Identifier.parse("sodium:quality.clouds")),
                "Cloud quality must remain available on Metal");

        testCoupledApplyResynchronization();
        testQualityApplyResynchronization((EnumOption<?>) graphicsPreset, (EnumOption<?>) lightingPreset);
        try (IsolatedLoaderConfig fixture = new IsolatedLoaderConfig()) {
            testStandalonePresetDraft();
            testStandaloneReflections();
            testStandaloneFrameRatePresetSyncAndNativeSwitch();
            testSettingsAuditRegressions();
        }
        testAppearancePreservesQuality();

        testIndependentMetalFxControls();
        testDynamicOptionDependencies();
        testSavedDetailsSurviveQuickSettingsRefresh();
        testDistantReceiverRestart();
        com.metallum.client.restart.RestartTicketTests.run();
        System.out.println("Metallum Sodium config registration tests passed");
    }

    @SuppressWarnings("unchecked")
    private static void testStandalonePresetDraft() throws Exception {
        var stage = MetallumSettingsOptions.class.getDeclaredMethod("stageGraphicsPreset",
                com.metallum.client.gui.SettingsDraft.class, GraphicsPreset.class);
        stage.setAccessible(true);
        var preview = MetallumSettingsOptions.class.getDeclaredMethod("previewGraphicsPreset",
                com.metallum.client.gui.SettingsDraft.class, GraphicsPreset.class);
        preview.setAccessible(true);

        GraphicsPreset.apply(GraphicsPreset.LOW);
        GodRaysMode.OFF.apply();
        var draft = MetallumSettingsOptions.create();
        draft.reset();
        var quality = (com.metallum.client.gui.SettingsDraft.EnumOption<GraphicsPreset>)
                draft.getOption(Identifier.parse("metallum:graphics_preset"));
        var rays = (com.metallum.client.gui.SettingsDraft.EnumOption<GodRaysMode>)
                draft.getOption(Identifier.parse("metallum:god_rays"));
        var thin = (SettingsDraft.EnumOption<ThinSssMode>) draft.getOption(Identifier.parse("metallum:thin_material_sss"));
        var haze = (SettingsDraft.BooleanOption) draft.getOption(Identifier.parse("metallum:heat_haze"));
        require(!haze.getValidatedValue() && haze.defaultValue() && !HeatHazeConfig.enabled(),
                "Low disables heat haze while Medium defaults to on");
        require(thin.getValidatedValue() == ThinSssMode.OFF && thin.defaultValue() == ThinSssMode.SUN,
                "Low disables SSS and the default Medium preset uses sunlight");
        var cycle = MetallumSettingsScreen.class.getDeclaredMethod("cycleEnum",
                SettingsDraft.class, SettingsDraft.EnumOption.class);
        cycle.setAccessible(true);
        for (var mode : List.of(ThinSssMode.SUN, ThinSssMode.ALL, ThinSssMode.OFF)) {
            cycle.invoke(null, draft, thin);
            require(thin.getValidatedValue() == mode && ThinSssConfig.requestedMode() == ThinSssMode.OFF,
                    "Cycling SSS must preview " + mode + " without committing it");
        }
        var thinFile = net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir()
                .resolve(ThinSssConfig.FILE_NAME);
        Files.writeString(thinFile, "enabled=false\nstrength=0.75\n");
        thin.modifyValue(ThinSssMode.ALL);
        draft.applyAllOptions();
        String savedSss = Files.readString(thinFile);
        require(thin.getValidatedValue() == ThinSssMode.ALL && savedSss.contains("mode=ALL")
                        && !savedSss.contains("enabled=") && savedSss.contains("strength=0.75"),
                "Enabling SSS manually at Low lighting must preserve style strength");
        thin.modifyValue(ThinSssMode.OFF);
        draft.applyAllOptions();
        quality.modifyValue(GraphicsPreset.MEDIUM);
        stage.invoke(null, draft, GraphicsPreset.MEDIUM);
        require(rays.getValidatedValue() == GodRaysMode.SUN && GodRaysMode.detect() == GodRaysMode.OFF,
                "Selecting Medium must preview the rays without saving until Apply");
        require(haze.getValidatedValue() && !HeatHazeConfig.enabled(),
                "Previewing Medium must leave heat haze disabled until Apply");
        haze.modifyValue(false);
        require(preview.invoke(null, draft, GraphicsPreset.MEDIUM) == GraphicsPreset.CUSTOM,
                "A manual heat haze override must preview Custom");
        draft.applyAllOptions();
        require(!HeatHazeConfig.enabled() && GraphicsPreset.detect() == GraphicsPreset.CUSTOM,
                "The manual heat haze override must win even when equal to the previous value");
        quality.modifyValue(GraphicsPreset.LOW);
        stage.invoke(null, draft, GraphicsPreset.LOW);
        draft.applyAllOptions();
        quality.modifyValue(GraphicsPreset.MEDIUM);
        stage.invoke(null, draft, GraphicsPreset.MEDIUM);
        require(thin.getValidatedValue() == ThinSssMode.SUN && ThinSssConfig.requestedMode() == ThinSssMode.OFF,
                "Medium stages SSS without committing it");
        thin.modifyValue(ThinSssMode.OFF);
        require(preview.invoke(null, draft, GraphicsPreset.MEDIUM) == GraphicsPreset.CUSTOM,
                "Manual SSS changes must preview Custom");
        draft.applyAllOptions();
        require(thin.getValidatedValue() == ThinSssMode.OFF && GraphicsPreset.detect() == GraphicsPreset.CUSTOM,
                "An override of a staged preset must survive Apply");
        quality.modifyValue(GraphicsPreset.MEDIUM);
        stage.invoke(null, draft, GraphicsPreset.MEDIUM);
        rays.modifyValue(GodRaysMode.OFF);
        require(preview.invoke(null, draft, GraphicsPreset.MEDIUM) == GraphicsPreset.CUSTOM,
                "A manual draft override must show Custom");
        draft.applyAllOptions();
        require(GodRaysMode.detect() == GodRaysMode.OFF && GraphicsPreset.detect() == GraphicsPreset.CUSTOM,
                "The manual override must win even when it equals the preference from before the preset");
        quality.modifyValue(GraphicsPreset.MEDIUM);
        stage.invoke(null, draft, GraphicsPreset.MEDIUM);
        draft.applyAllOptions();
        require(HeatHazeConfig.enabled() && haze.getValidatedValue(),
                "Reapplying Medium must restore live heat haze");
        require(GodRaysMode.detect() == GodRaysMode.SUN && GraphicsPreset.detect() == GraphicsPreset.MEDIUM,
                "Reapplying Medium must restore the full named preset");
        thin.modifyValue(ThinSssMode.ALL);
        require(preview.invoke(null, draft, GraphicsPreset.MEDIUM) == GraphicsPreset.CUSTOM,
                "Switching between two enabled SSS modes must preview Custom");
        draft.applyAllOptions();
        require(ThinSssConfig.requestedMode() == ThinSssMode.ALL && GraphicsPreset.detect() == GraphicsPreset.CUSTOM,
                "Switching from Sun Only to All Sources must also persist Custom");

        quality.modifyValue(GraphicsPreset.ULTRA);
        stage.invoke(null, draft, GraphicsPreset.ULTRA);
        var ssr = (SettingsDraft.EnumOption<SsrQuality>)
                draft.getOption(Identifier.parse("metallum:ssr_quality"));
        var distance = (SettingsDraft.EnumOption<ReflectionDistance>)
                draft.getOption(Identifier.parse("metallum:reflection_distance"));
        require(preview.invoke(null, draft, GraphicsPreset.ULTRA) == GraphicsPreset.ULTRA
                        && ssr.getValidatedValue() == SsrQuality.ULTRA
                        && distance.getValidatedValue() == ReflectionDistance.FULL,
                "Ultra must preview the complete tier in the standalone menu");
        ssr.modifyValue(SsrQuality.MEDIUM);
        require(preview.invoke(null, draft, GraphicsPreset.ULTRA) == GraphicsPreset.CUSTOM,
                "Changing the pending SSR quality must preview Custom");
        ssr.modifyValue(SsrQuality.ULTRA);
        distance.modifyValue(ReflectionDistance.SHORT);
        require(preview.invoke(null, draft, GraphicsPreset.ULTRA) == GraphicsPreset.CUSTOM,
                "Changing the pending hybrid distance must preview Custom");
        distance.modifyValue(ReflectionDistance.FULL);
        draft.applyAllOptions();
        var reopened = MetallumSettingsOptions.create();
        reopened.reset();
        var saved = (com.metallum.client.gui.SettingsDraft.EnumOption<GraphicsPreset>)
                reopened.getOption(Identifier.parse("metallum:graphics_preset"));
        require(saved.getValidatedValue() == GraphicsPreset.ULTRA
                        && preview.invoke(null, reopened, GraphicsPreset.ULTRA) == GraphicsPreset.ULTRA,
                "Reopening settings must preserve the Ultra budget and label");

        GraphicsPreset.apply(GraphicsPreset.LOW);
        WaterReflectionConfig.setDistance(ReflectionDistance.SHORT);
        draft.reset();
        require(quality.getValidatedValue() == GraphicsPreset.LOW, "Inactive distance changed Low");
        quality.modifyValue(GraphicsPreset.MEDIUM);
        stage.invoke(null, draft, GraphicsPreset.MEDIUM);
        quality.modifyValue(GraphicsPreset.LOW);
        stage.invoke(null, draft, GraphicsPreset.LOW);
        var technology = (SettingsDraft.EnumOption<ReflectionTechnology>)
                draft.getOption(Identifier.parse("metallum:water_reflection_mode"));
        technology.modifyValue(ReflectionTechnology.HYBRID);
        require(distance.isEnabled() && distance.getValidatedValue() == ReflectionDistance.FULL,
                "Hybrid should expose the previewed distance");
        draft.applyAllOptions();
        require(WaterReflectionConfig.getDistance() == ReflectionDistance.FULL,
                "Cycling back to Low lost the newly enabled distance");
        GraphicsPreset.apply(GraphicsPreset.MEDIUM);
    }

    @SuppressWarnings("unchecked")
    private static void testStandaloneReflections() {
        GraphicsPreset.apply(GraphicsPreset.LOW);
        var draft = MetallumSettingsOptions.create();
        draft.reset();
        var technology = (SettingsDraft.EnumOption<ReflectionTechnology>)
                draft.getOption(Identifier.parse("metallum:water_reflection_mode"));
        var resolution = (SettingsDraft.EnumOption<SsrQuality>)
                draft.getOption(Identifier.parse("metallum:ssr_quality"));
        var distance = (SettingsDraft.EnumOption<ReflectionDistance>)
                draft.getOption(Identifier.parse("metallum:reflection_distance"));
        var surfaces = (SettingsDraft.BooleanOption)
                draft.getOption(Identifier.parse("metallum:reflection_all_surfaces"));
        for (var mode : ReflectionTechnology.values()) {
            technology.modifyValue(mode);
            checkReflectionControls(mode, resolution.isEnabled(), distance.isEnabled(), surfaces.isEnabled());
        }
        require(WaterReflectionConfig.getReflectionSetting() == ReflectionSetting.OFF,
                "Previewing reflection modes must not touch disk");
        draft.reset();
        require(technology.getValidatedValue() == ReflectionTechnology.OFF
                        && resolution.getValidatedValue() == SsrQuality.LOW && !surfaces.isEnabled(),
                "Discard must restore Low's reflections-off selection");
        technology.modifyValue(ReflectionTechnology.HYBRID);
        resolution.modifyValue(SsrQuality.HIGH);
        distance.modifyValue(ReflectionDistance.SHORT);
        surfaces.modifyValue(true);
        draft.applyAllOptions();
        WaterReflectionConfig.resetForTesting();
        require(WaterReflectionConfig.getReflectionSetting() == ReflectionSetting.ALL
                        && WaterReflectionConfig.getSsrQuality() == SsrQuality.HIGH
                        && WaterReflectionConfig.getDistance() == ReflectionDistance.SHORT
                        && GraphicsPreset.detect() == GraphicsPreset.CUSTOM,
                "All four reflection settings must survive a single Apply and reload");
        resolution.modifyValue(SsrQuality.ULTRA);
        technology.modifyValue(ReflectionTechnology.GEOMETRY);
        draft.applyAllOptions();
        require(WaterReflectionConfig.getReflectionSetting() == ReflectionSetting.ALL_GEOMETRY
                        && WaterReflectionConfig.getSsrQuality() == SsrQuality.HIGH,
                "Geometry must not write a pending resolution from the disabled control");
        distance.modifyValue(ReflectionDistance.MEDIUM);
        technology.modifyValue(ReflectionTechnology.OFF);
        draft.applyAllOptions();
        WaterReflectionConfig.resetForTesting();
        require(WaterReflectionConfig.getTechnology() == ReflectionTechnology.OFF
                        && WaterReflectionConfig.getDistance() == ReflectionDistance.SHORT,
                "Turning reflections off must retain the last applied distance");
        GraphicsPreset.apply(GraphicsPreset.MEDIUM);
    }

    private static void checkReflectionControls(ReflectionTechnology mode, boolean ssr, boolean distance,
                                                boolean surfaces) {
        require(ssr == (mode == ReflectionTechnology.SSR || mode == ReflectionTechnology.HYBRID)
                        && distance == (mode == ReflectionTechnology.GEOMETRY || mode == ReflectionTechnology.HYBRID)
                        && surfaces == (mode != ReflectionTechnology.OFF),
                "Wrong pending reflection control availability for " + mode);
    }

    @SuppressWarnings("unchecked")
    private static void testStandaloneFrameRatePresetSyncAndNativeSwitch() throws Exception {
        var stageQuality = MetallumSettingsOptions.class.getDeclaredMethod("stageGraphicsPreset",
                com.metallum.client.gui.SettingsDraft.class, GraphicsPreset.class);
        stageQuality.setAccessible(true);
        var preview = MetallumSettingsOptions.class.getDeclaredMethod("previewGraphicsPreset",
                com.metallum.client.gui.SettingsDraft.class, GraphicsPreset.class);
        preview.setAccessible(true);
        GraphicsPreset.apply(GraphicsPreset.HIGH);
        QuickVisualStyle.apply(QuickVisualStyle.REALISTIC);
        var draft = MetallumSettingsOptions.create();
        draft.reset();
        var quality = (com.metallum.client.gui.SettingsDraft.EnumOption<GraphicsPreset>)
                draft.getOption(Identifier.parse("metallum:graphics_preset"));
        var style = (com.metallum.client.gui.SettingsDraft.EnumOption<VisualStyle>)
                draft.getOption(Identifier.parse("metallum:visual_style"));
        var upscaling = (com.metallum.client.gui.SettingsDraft.EnumOption<MetalFxUpscalingMode>)
                draft.getOption(Identifier.parse("metallum:metalfx_upscaling"));
        var minScale = (com.metallum.client.gui.SettingsDraft.IntegerOption)
                draft.getOption(Identifier.parse("metallum:metalfx_minimum_scale"));
        quality.modifyValue(GraphicsPreset.LOW);
        stageQuality.invoke(null, draft, GraphicsPreset.LOW);
        require(upscaling.getValidatedValue() == MetalFxUpscalingMode.SPATIAL
                        && style.getValidatedValue() == VisualStyle.REALISM
                        && MetalFxUpscaling.requestedMode() == MetalFxUpscalingMode.TEMPORAL,
                "Low previews Spatial without writing before Apply or modifying style");
        draft.applyAllOptions();
        require(GraphicsPreset.detect() == GraphicsPreset.LOW
                        && MetalFxUpscaling.requestedMode() == MetalFxUpscalingMode.SPATIAL,
                "Low applies Spatial");
        quality.modifyValue(GraphicsPreset.HIGH);
        stageQuality.invoke(null, draft, GraphicsPreset.HIGH);
        upscaling.modifyValue(MetalFxUpscalingMode.OFF);
        require(preview.invoke(null, draft, GraphicsPreset.HIGH) == GraphicsPreset.CUSTOM,
                "An upscaler override must preview Custom");
        draft.applyAllOptions();
        require(FrameRateModeSettings.mode() == FrameRateMode.MANUAL && GraphicsPreset.detect() == GraphicsPreset.CUSTOM
                        && MetalFxUpscaling.requestedMode() == MetalFxUpscalingMode.OFF,
                "Explicit Native overrides the staged quality scaler");
        quality.modifyValue(GraphicsPreset.MEDIUM);
        stageQuality.invoke(null, draft, GraphicsPreset.MEDIUM);
        minScale.modifyValue(60);
        require(preview.invoke(null, draft, GraphicsPreset.MEDIUM) == GraphicsPreset.CUSTOM,
                "Changing the floor displays Custom");
        draft.applyAllOptions();
        require(FrameRateModeSettings.mode() == FrameRateMode.MANUAL && GraphicsPreset.detect() == GraphicsPreset.CUSTOM
                        && MetalFxUpscaling.requestedMode() == MetalFxUpscalingMode.TEMPORAL
                        && MetalFxRenderSettings.load().minimumScale() == MetalFxRenderSettings.MinimumScale.P60,
                "Manual minimum must win after applying the tier");
    }

    @SuppressWarnings("unchecked")
    private static void testSettingsAuditRegressions() throws Exception {
        var configDir = net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir();
        GraphicsPreset.apply(GraphicsPreset.LOW);
        var draft = MetallumSettingsOptions.create();
        draft.reset();
        var gi = (com.metallum.client.gui.SettingsDraft.BooleanOption)
                draft.getOption(Identifier.parse("metallum:global_illumination"));
        var water = (SettingsDraft.EnumOption<ReflectionTechnology>)
                draft.getOption(Identifier.parse("metallum:water_reflection_mode"));
        gi.modifyValue(true);
        water.modifyValue(ReflectionTechnology.HYBRID);
        ((SettingsDraft.BooleanOption) draft.getOption(Identifier.parse("metallum:reflection_all_surfaces")))
                .modifyValue(true);
        draft.applyAllOptions();
        RendererConfig.resetForTesting();
        require(RendererConfig.load().lightingPreset() == LightingPreset.PERFORMANCE
                        && RendererConfig.load().globalIllumination().isDynamic()
                        && WaterReflectionConfig.getPersistedMode() == WaterReflectionMode.HYBRID
                        && WaterReflectionConfig.getReflectionSetting() == ReflectionSetting.ALL,
                "Low must survive save and reload with GI and All-Surfaces Hybrid enabled");

        var rendererPath = configDir.resolve("metallum-renderer.properties");
        String old = java.nio.file.Files.readString(rendererPath);
        java.nio.file.Files.writeString(rendererPath, old.replace("frameInterpolation=false", "frameInterpolation=true"));
        RendererConfig.resetForTesting();
        require(!RendererConfig.load().frameInterpolation() && !MetalFxUpscaling.frameInterpolationIntent(true),
                "Reading a legacy true must not admit FI in a regular launch");
        FrameRateModeSettings.setModeFromUi(FrameRateMode.BALANCE);
        MetalFxUpscaling.setMinimumScaleFromAdvancedConfig(50);
        require(FrameRateModeSettings.mode() == FrameRateMode.MANUAL && !MetalFxUpscaling.savedFrameInterpolation(),
                "Changing the minimum scale must keep legacy FI disabled");
        RendererConfig.load().withFrameInterpolation(true).save();
        require(java.nio.file.Files.readString(rendererPath).contains("frameInterpolation=false"),
                "Normal serialization must never write FI=true");

        MetalFxRenderSettings.setMinimumScale(MetalFxRenderSettings.MinimumScale.P40);
        draft.reset();
        var minimum = (com.metallum.client.gui.SettingsDraft.IntegerOption)
                draft.getOption(Identifier.parse("metallum:metalfx_minimum_scale"));
        var choices = MetallumSettingsOptions.class.getDeclaredMethod("minimumScaleChoices", draft.getClass());
        choices.setAccessible(true);
        require(minimum.getValidatedValue() == 50
                        && choices.invoke(null, draft).equals(List.of(50, 55, 60, 65, 70, 75))
                        && MetalFxRenderSettings.MinimumScale.P100.manualTemporalPercent() == 75,
                "Manual Temporal must expose exactly 50–75%, including legacy P40");

        var style = com.metallum.client.gui.style.StyleDraft.defaultsFor(VisualStyle.NATURAL, "Retry");
        var stylePath = com.metallum.client.renderer.style.AppearanceSettings.activeStyleJsonPath();
        var storePath = configDir.resolve(com.metallum.client.renderer.style.AppearancePresetStore.FILE_NAME);
        com.metallum.client.renderer.style.AppearanceSettings.store().saveActive(style.toAppearancePreset());
        byte[] styleBefore = java.nio.file.Files.readAllBytes(storePath);
        var hdrBefore = com.metallum.client.hdr.HdrConfig.load();
        var rendererBefore = RendererConfig.load();
        java.nio.file.Files.createDirectory(stylePath);
        java.nio.file.Files.writeString(stylePath.resolve("occupied"), "keep");
        var registry = com.metallum.client.renderer.style.VisualStyleRegistry.global();
        var repository = new com.metallum.client.gui.style.FilePresetRepository(
                registry, configDir.resolve("styles"), null);
        var session = new com.metallum.client.gui.style.StyleEditSession(
                repository, com.metallum.client.gui.style.StyleEditSession.DEFAULT_BRIDGE);
        session.updateDraft(session.draft().withHdrStrength(1.2f));
        var editorType = Class.forName("com.metallum.client.gui.StylePresetEditor");
        var constructor = editorType.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object editor = constructor.newInstance();
        var sessionField = editorType.getDeclaredField("session");
        sessionField.setAccessible(true);
        sessionField.set(editor, session);
        var commit = editorType.getDeclaredMethod("commit", Runnable.class);
        commit.setAccessible(true);
        Runnable close = () -> { throw new AssertionError("A failed style save must not close the screen"); };
        require(Boolean.FALSE.equals(commit.invoke(editor, close))
                        && session.hasSessionChanges() && session.draft().hdrStrength() == 1.2f
                        && java.util.Arrays.equals(styleBefore, java.nio.file.Files.readAllBytes(storePath))
                        && com.metallum.client.hdr.HdrConfig.load().equals(hdrBefore)
                        && RendererConfig.load().equals(rendererBefore),
                "A failed style save must keep the editor open, retain the draft and roll back disk writes");
        QuickVisualStyle.apply(QuickVisualStyle.OVERCAST);
        require(java.util.Arrays.equals(styleBefore, Files.readAllBytes(storePath))
                        && RendererConfig.load().equals(rendererBefore),
                "Quick selection must roll back the first file when clearing the second fails");

        Files.delete(stylePath.resolve("occupied"));
        Files.delete(stylePath);
        Files.writeString(stylePath, "previous active style");
        var hdrPath = configDir.resolve(HdrConfig.FILE_NAME);
        byte[] hdrBytes = Files.readAllBytes(hdrPath);
        var sssPath = configDir.resolve(ThinSssConfig.FILE_NAME);
        float originalStrength = ThinSssConfig.requestedStrength();
        Files.writeString(sssPath, "strength=" + originalStrength + "\nenabled=true\n");
        byte[] sssBytes = Files.readAllBytes(sssPath);
        // Fail the final atomic rename after the style, HDR and thin-SSS writes.
        Files.delete(rendererPath);
        Files.createDirectory(rendererPath);
        Files.writeString(rendererPath.resolve("occupied"), "keep");
        session.updateDraft(session.draft().withThinSssStrength(originalStrength == 0.5f ? 0.75f : 0.5f));
        require(Boolean.FALSE.equals(commit.invoke(editor, close))
                        && Files.readString(stylePath).equals("previous active style")
                        && java.util.Arrays.equals(styleBefore, Files.readAllBytes(storePath))
                        && java.util.Arrays.equals(hdrBytes, Files.readAllBytes(hdrPath))
                        && java.util.Arrays.equals(sssBytes, Files.readAllBytes(sssPath))
                        && ThinSssConfig.requestedStrength() == originalStrength
                        && RendererConfig.load().equals(rendererBefore),
                "A failed renderer save must preserve the old active selection and all dependent files");
        session.rollback();
    }

    private static void testDistantReceiverRestart() throws Exception {
        var restart = com.metallum.client.restart.SettingsRestart.class;
        Field initial = restart.getDeclaredField("initialSettings");
        initial.setAccessible(true);
        try (IsolatedLoaderConfig fixture = new IsolatedLoaderConfig()) {
            initial.set(null, null);
            var config = RendererConfig.defaults().withImprovedLighting(true)
                    .withLightingPreset(LightingPreset.BALANCED)
                    .withGlobalIllumination(GlobalIlluminationMode.DYNAMIC);
            config.save();
            WaterReflectionConfig.setReflectionSetting(ReflectionSetting.WATER_ONLY);
            com.metallum.client.restart.SettingsRestart.captureInitialSettings();
            require(!com.metallum.client.restart.SettingsRestart.isPending(),
                    "unchanged shader policy must not offer restart");
            WaterReflectionConfig.setReflectionSetting(ReflectionSetting.WATER_SSR);
            WaterReflectionConfig.resetForTesting();
            require(WaterReflectionConfig.getReflectionSetting() == ReflectionSetting.WATER_SSR
                            && com.metallum.client.restart.SettingsRestart.isPending(),
                    "Screen-only water changes the geometry capture policy");
            WaterReflectionConfig.setAllSurfaces(true);
            require(com.metallum.client.restart.SettingsRestart.isPending(),
                    "All-surface SSR also needs a restart when launched with geometry");
            WaterReflectionConfig.setTechnology(ReflectionTechnology.GEOMETRY);
            WaterReflectionConfig.setDistance(ReflectionDistance.MEDIUM);
            require(!com.metallum.client.restart.SettingsRestart.isPending(),
                    "Geometry needs the same layout as Hybrid at any ray distance");
            WaterReflectionConfig.setTechnology(ReflectionTechnology.HYBRID);
            WaterReflectionConfig.setSsrQuality(SsrQuality.HIGH);
            require(!com.metallum.client.restart.SettingsRestart.isPending(),
                    "Both hybrid scopes must share geometry capture");
            config.withGlobalIllumination(GlobalIlluminationMode.OFF).save();
            require(com.metallum.client.restart.SettingsRestart.isPending(),
                    "changing Dynamic GI must offer restart for the shader change");
            config.save();
            require(!com.metallum.client.restart.SettingsRestart.isPending(),
                    "reverting the selection must clear the restart offer");
        } finally {
            initial.set(null, null);
            RendererConfig.resetForTesting();
        }
    }

    private static void testModularOverlaySettings() throws Exception {
        try (IsolatedLoaderConfig fixture = new IsolatedLoaderConfig()) {
            OverlaySettings.resetForTesting();
            require(!OverlaySettings.load().anyEnabled()
                            && !MetalFxUpscaling.isResolutionOverlayEnabled()
                            && MetalFxUpscaling.resolutionOverlayMode() == ResolutionOverlayMode.OFF,
                    "Overlay defaults to completely disabled");

            java.nio.file.Path overlayPath = net.fabricmc.loader.api.FabricLoader.getInstance()
                    .getConfigDir().resolve("metallum-overlay.properties");
            Files.writeString(overlayPath, "overlay_mode=fps_only\n", StandardCharsets.UTF_8);
            OverlaySettings.resetForTesting();
            require(OverlaySettings.load().equals(OverlaySettings.FPS_ONLY)
                            && MetalFxUpscaling.resolutionOverlayMode() == ResolutionOverlayMode.FPS_ONLY,
                    "Legacy fps_only config must migrate to FPS-only modular settings");

            Files.writeString(overlayPath, "overlay_mode=full\n", StandardCharsets.UTF_8);
            OverlaySettings.resetForTesting();
            require(OverlaySettings.load().equals(OverlaySettings.FULL)
                            && MetalFxUpscaling.resolutionOverlayMode() == ResolutionOverlayMode.FULL,
                    "Legacy full config must migrate to all overlay modules enabled");

            OverlaySettings custom = OverlaySettings.OFF.withResolution(true).withFrameTimings(true);
            OverlaySettings.save(custom);
            OverlaySettings.resetForTesting();
            require(OverlaySettings.load().equals(custom)
                            && OverlaySettings.load().anyEnabled()
                            && OverlaySettings.load().needsTimingHistory()
                            && MetalFxUpscaling.isResolutionOverlayEnabled(),
                    "Modular overlay toggles must persist independently across reload");

            MetalFxUpscaling.setResolutionOverlayEnabled(false);
            require(!OverlaySettings.load().anyEnabled() && !MetalFxUpscaling.isResolutionOverlayEnabled(),
                    "Disabling overlay via compatibility hook must turn off all overlay modules");
        } finally {
            OverlaySettings.resetForTesting();
        }
    }

    @SuppressWarnings("unchecked")
    private static void testDynamicOptionDependencies() throws Exception {
        try (IsolatedLoaderConfig fixture = new IsolatedLoaderConfig()) {
            ConfigBuilderImpl builder = new ConfigBuilderImpl(
                    ignored -> new ConfigManager.ModMetadata("Metallum", "test"), "metallum");
            MetallumSodiumConfig.registerAdvancedConfig(builder);
            Config config = new Config(List.copyOf(builder.build()));

            IntegerOption outputResolution = (IntegerOption) config.getOption(
                    Identifier.fromNamespaceAndPath("metallum", "metalfx_output_resolution"));
            require(!outputResolution.isEnabled()
                            && outputResolution.getSteppedValidator().min() == 0
                            && outputResolution.getSteppedValidator().max() == 0,
                    "Native-only world resolution must be a disabled slider with one valid index");

            Option graphicsPreset = config.getOption(
                    Identifier.fromNamespaceAndPath("metallum", "graphics_preset"));
            Option lightingPreset = config.getOption(
                    Identifier.fromNamespaceAndPath("metallum", "lighting_preset"));
            Option globalIllumination = config.getOption(
                    Identifier.fromNamespaceAndPath("metallum", "global_illumination"));

            require(graphicsPreset.isEnabled() && lightingPreset.isEnabled() && globalIllumination.isEnabled(),
                    "Graphics preset and lighting controls must remain enabled");

            var technology = (EnumOption<ReflectionTechnology>) config.getOption(Identifier.parse("metallum:water_reflection_mode"));
            var ssr = config.getOption(Identifier.parse("metallum:ssr_quality"));
            var distance = config.getOption(Identifier.parse("metallum:reflection_distance"));
            var surfaces = config.getOption(Identifier.parse("metallum:reflection_all_surfaces"));
            for (var mode : ReflectionTechnology.values()) {
                technology.modifyValue(mode);
                checkReflectionControls(mode, ssr.isEnabled(), distance.isEnabled(), surfaces.isEnabled());
            }

            EnumOption<MetalFxUpscalingMode> upscaling = (EnumOption<MetalFxUpscalingMode>) config.getOption(
                    Identifier.fromNamespaceAndPath("metallum", "metalfx_upscaling"));
            Option minScale = config.getOption(
                    Identifier.fromNamespaceAndPath("metallum", "metalfx_minimum_scale"));
            Option targetFps = config.getOption(
                    Identifier.fromNamespaceAndPath("metallum", "metalfx_target_frame_rate"));
            Option fpsLimit = config.getOption(Identifier.fromNamespaceAndPath("metallum", "metalfx_fps_limit"));

            upscaling.modifyValue(MetalFxUpscalingMode.OFF);
            require(!minScale.isEnabled(),
                    "Upscaling-dependent controls must disable immediately when Upscaling is Off");
            require(targetFps.isEnabled() && fpsLimit.isEnabled(),
                    "The FPS limiter and its target must remain available when upscaling is Off");
            upscaling.modifyValue(MetalFxUpscalingMode.SPATIAL);
            require(minScale.isEnabled() && targetFps.isEnabled(),
                    "Upscaling-dependent controls must enable immediately for Spatial");
            upscaling.modifyValue(MetalFxUpscalingMode.TEMPORAL);
            require(minScale.isEnabled() && targetFps.isEnabled(),
                    "Upscaling-dependent controls must enable immediately for Temporal");
        }
    }

    @SuppressWarnings("unchecked")
    private static void testSavedDetailsSurviveQuickSettingsRefresh() throws Exception {
        try (IsolatedLoaderConfig fixture = new IsolatedLoaderConfig()) {
            WaterReflectionConfig.resetForTesting();
            GraphicsPreset.apply(GraphicsPreset.LOW);
            FrameRateModeSettings.setModeFromUi(FrameRateMode.NO_GENERATION);

            ConfigBuilderImpl quickBuilder = new ConfigBuilderImpl(
                    ignored -> new ConfigManager.ModMetadata("Metallum", "test"), "metallum");
            new MetallumSodiumConfig().registerConfigLate(quickBuilder);
            Config quick = new Config(List.copyOf(quickBuilder.build()));
            EnumOption<QuickGraphicsPreset> quality = (EnumOption<QuickGraphicsPreset>) quick.getOption(
                    Identifier.fromNamespaceAndPath("metallum", "graphics_preset"));
            require(quality.getAppliedValue() == QuickGraphicsPreset.LOW
                            && !quality.isValueAllowed(QuickGraphicsPreset.CUSTOM),
                    "The quick page must start with a cached Low choice");

            ConfigBuilderImpl detailsBuilder = new ConfigBuilderImpl(
                    ignored -> new ConfigManager.ModMetadata("Metallum", "test"), "metallum");
            MetallumSodiumConfig.registerAdvancedConfig(detailsBuilder);
            Config details = new Config(List.copyOf(detailsBuilder.build()));
            EnumOption<ReflectionTechnology> water = (EnumOption<ReflectionTechnology>) details.getOption(
                    Identifier.fromNamespaceAndPath("metallum", "water_reflection_mode"));
            EnumOption<MetalFxUpscalingMode> scaler = (EnumOption<MetalFxUpscalingMode>) details.getOption(
                    Identifier.parse("metallum:metalfx_upscaling"));
            water.modifyValue(ReflectionTechnology.HYBRID);
            scaler.modifyValue(MetalFxUpscalingMode.OFF);
            details.applyAllOptions();
            require(WaterReflectionConfig.getPersistedMode() == WaterReflectionMode.HYBRID
                            && WaterReflectionConfig.getReflectionSetting() == ReflectionSetting.ALL,
                    "The detailed page must save Hybrid before refreshing Sodium");

            MetallumSodiumConfig.resynchronizeCoupledSodiumBindings(quick);
            WaterReflectionConfig.resetForTesting();
            require(WaterReflectionConfig.getPersistedMode() == WaterReflectionMode.HYBRID
                            && quality.getAppliedValue() == QuickGraphicsPreset.CUSTOM,
                    "Refreshing the quick page must keep Hybrid on disk and display Custom");
            require(FrameRateModeSettings.mode() == FrameRateMode.MANUAL
                            && Files.readString(net.fabricmc.loader.api.FabricLoader.getInstance()
                                    .getConfigDir().resolve("metallum-frame-rate.properties")).contains("mode=MANUAL"),
                    "Refreshing the quick page must preserve Manual pacing on disk and in the UI");
        } finally {
            WaterReflectionConfig.resetForTesting();
        }
    }

    /** Standalone JVM has no loader paths: provide real isolated storage, then restore it. */
    private static final class IsolatedLoaderConfig implements AutoCloseable {
        private final Object loader = net.fabricmc.loader.api.FabricLoader.getInstance();
        private final Field configDir = loader.getClass().getDeclaredField("configDir");
        private final Field gameDir = loader.getClass().getDeclaredField("gameDir");
        private final Object originalConfigDir;
        private final Object originalGameDir;
        private final java.nio.file.Path temporary;

        IsolatedLoaderConfig() throws Exception {
            configDir.setAccessible(true); gameDir.setAccessible(true);
            originalConfigDir = configDir.get(loader); originalGameDir = gameDir.get(loader);
            temporary = java.nio.file.Files.createTempDirectory("metallum-quick-options-");
            java.nio.file.Path config = java.nio.file.Files.createDirectory(temporary.resolve("config"));
            configDir.set(loader, config); gameDir.set(loader, temporary);
        }
        @Override public void close() throws Exception {
            try {
                configDir.set(loader, originalConfigDir); gameDir.set(loader, originalGameDir);
            } finally {
                // Only files below this fixture's freshly created directory are removed.
                try (var paths = java.nio.file.Files.walk(temporary)) {
                    for (java.nio.file.Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList())
                        java.nio.file.Files.delete(path);
                }
            }
        }
    }

    /** Production registration must not leak detailed options into Sodium. */
    @SuppressWarnings("unchecked")
    private static void testQuickSurface() throws Exception {
        ConfigBuilderImpl builder = new ConfigBuilderImpl(
                ignored -> new ConfigManager.ModMetadata("Metallum", "test"), "metallum");
        new MetallumSodiumConfig().registerConfigLate(builder);
        List<ModOptions> built = new ArrayList<>(builder.build());
        require(built.size() == 1 && built.getFirst().pages().size() == 1,
                "Sodium must have exactly one Metallum page");
        OptionPage page = (OptionPage) built.getFirst().pages().getFirst();
        require(page.groups().size() == 1 && page.groups().getFirst().options().size() == 2,
                "Sodium quick settings must expose only graphics and style");
        RendererConfig original = RendererConfig.load();
        require(FrameRateModeSettings.mode() == FrameRateMode.BALANCE
                        && original.improvedLighting()
                        && original.visualStyle() == VisualStyle.REALISM
                        && GraphicsPreset.detect() == GraphicsPreset.MEDIUM
                        && !FrameRateModeSettings.mode().requestsFrameInterpolation(true),
                "A fresh profile must start with Natural, Medium and Balance without frame generation");
        FrameRateModeSettings.setModeFromUi(FrameRateMode.MANUAL);
        WaterReflectionConfig.setMode(WaterReflectionMode.HYBRID);
        RendererConfig sentinel = new RendererConfig(true, LightingPreset.ULTRA, false, true,
                VisualStyle.NATURAL, GlobalIlluminationMode.DYNAMIC, true);
        sentinel.save();
        try {
            Config config = new Config(built);
            EnumOption<QuickGraphicsPreset> quality = (EnumOption<QuickGraphicsPreset>) config.getOption(
                    Identifier.fromNamespaceAndPath("metallum", "graphics_preset"));
            EnumOption<QuickVisualStyle> quickStyle = (EnumOption<QuickVisualStyle>) config.getOption(
                    Identifier.fromNamespaceAndPath("metallum", "visual_style"));
            require(config.getOption(Identifier.fromNamespaceAndPath("metallum", "celestial_god_rays")) == null,
                    "Celestial God Rays must be hidden from the Sodium quick settings surface");
            require(config.getOption(Identifier.parse("metallum:frame_rate_profile")) == null,
                    "The quick page must not expose a separate pacing preset");
            require(quality.getEnumClass() == QuickGraphicsPreset.class,
                    "Quick quality must use names without changing persistent enums");
            require(QuickGraphicsPreset.fromGraphicsPreset(GraphicsPreset.MEDIUM) == QuickGraphicsPreset.MEDIUM
                            && QuickGraphicsPreset.fromGraphicsPreset(GraphicsPreset.HIGH) == QuickGraphicsPreset.HIGH,
                    "The quick selector must preserve full quality-tier identity");
            require(RendererConfig.load().equals(sentinel) && RendererConfig.load().celestialGodRays(),
                    "Opening Sodium rewrote advanced configuration or the hidden God Rays preference");
            require(quality.isValueAllowed(QuickGraphicsPreset.CUSTOM)
                            && quality.getAppliedValue() == QuickGraphicsPreset.CUSTOM
                            && quality.isValueAllowed(QuickGraphicsPreset.ULTRA),
                    "Mixed Ultra settings must remain Custom while offering the full Ultra tier");
            require(QuickVisualStyle.fromStyle(VisualStyle.NATURAL, false) == QuickVisualStyle.REALISTIC
                            && !quickStyle.isValueAllowed(QuickVisualStyle.NATURAL)
                            && QuickVisualStyle.allowedValues().size() == 5
                            && QuickVisualStyle.fromStyle(VisualStyle.REALISM, true) == QuickVisualStyle.CUSTOM
                            && QuickVisualStyle.fromStyle(VisualStyle.TWILIGHT, false) == QuickVisualStyle.OVERCAST
                            && QuickVisualStyle.DARK.translationKey().equals(QuickVisualStyle.OVERCAST.translationKey())
                            && !quickStyle.isValueAllowed(QuickVisualStyle.DARK)
                            && QuickGraphicsPreset.STANDART.legacy() == GraphicsPreset.MEDIUM
                            && !quality.isValueAllowed(QuickGraphicsPreset.STANDART),
                    "Four selectable styles plus Custom, with old Natural mapped to the new Natural");
            for (QuickGraphicsPreset value : new QuickGraphicsPreset[]{QuickGraphicsPreset.LOW,
                    QuickGraphicsPreset.MEDIUM, QuickGraphicsPreset.HIGH, QuickGraphicsPreset.ULTRA}) {
                sentinel.save();
                quality.modifyValue(value); config.applyAllOptions();
                RendererConfig updated = RendererConfig.load();
                LightingPreset expectedBudget = switch (value) {
                    case LOW -> LightingPreset.PERFORMANCE;
                    case MEDIUM -> LightingPreset.BALANCED;
                    case HIGH -> LightingPreset.HIGH;
                    case ULTRA -> LightingPreset.ULTRA;
                    case CUSTOM -> throw new AssertionError("Custom is display-only");
                    case STANDART -> LightingPreset.BALANCED;
                };
                GlobalIlluminationMode expectedGi = value == QuickGraphicsPreset.LOW || value == QuickGraphicsPreset.MEDIUM
                        ? GlobalIlluminationMode.OFF : GlobalIlluminationMode.DYNAMIC;
                RendererConfig expected = sentinel.withLightingPreset(expectedBudget).withGlobalIllumination(expectedGi)
                        .withCelestialGodRays(true)
                        .withDynamicShadows(value != QuickGraphicsPreset.LOW)
                        .withHeatHaze(value != QuickGraphicsPreset.LOW);
                require(updated.equals(expected),
                        "Quick Apply did not preserve independent style/frame choices or apply the quality mapping");
                WaterReflectionMode expectedWater = switch (value) {
                    case LOW -> WaterReflectionMode.OFF;
                    case MEDIUM, HIGH, ULTRA, STANDART -> WaterReflectionMode.HYBRID;
                    case CUSTOM -> throw new AssertionError("Custom is display-only");
                };
                ReflectionSetting expectedReflectionSetting = switch (value) {
                    case LOW -> ReflectionSetting.OFF;
                    case MEDIUM, STANDART, HIGH, ULTRA -> ReflectionSetting.ALL;
                    case CUSTOM -> throw new AssertionError("Custom is display-only");
                };
                require(WaterReflectionConfig.getPersistedMode() == expectedWater
                                && WaterReflectionConfig.getReflectionSetting() == expectedReflectionSetting,
                        "Quick Apply did not apply the deterministic reflection tier");
                require(quality.getAppliedValue() == value && FrameRateModeSettings.mode() == value.legacy().quality().profile()
                                && !MetalFxUpscaling.frameInterpolationIntent(true),
                        "Quick Apply must select the tier's adaptive scaler without enabling FI");
                require(!quality.isValueAllowed(QuickGraphicsPreset.CUSTOM),
                        "Apply must keep the display-only Custom value out of active choices");
            }
            RendererConfig advancedOffBase = sentinel.withImprovedLighting(false)
                    .withLightingPreset(LightingPreset.BALANCED)
                    .withGlobalIllumination(GlobalIlluminationMode.OFF);
            for (QuickGraphicsPreset value : new QuickGraphicsPreset[]{QuickGraphicsPreset.LOW,
                    QuickGraphicsPreset.MEDIUM, QuickGraphicsPreset.HIGH, QuickGraphicsPreset.ULTRA}) {
                advancedOffBase.save();
                quality.modifyValue(value);
                config.applyAllOptions();
                RendererConfig updated = RendererConfig.load();
                LightingPreset expectedBudget = switch (value) {
                    case LOW -> LightingPreset.PERFORMANCE;
                    case MEDIUM -> LightingPreset.BALANCED;
                    case HIGH -> LightingPreset.HIGH;
                    case ULTRA -> LightingPreset.ULTRA;
                    default -> throw new AssertionError("Only selectable quick tiers are tested");
                };
                GlobalIlluminationMode expectedGi = value == QuickGraphicsPreset.LOW || value == QuickGraphicsPreset.MEDIUM
                        ? GlobalIlluminationMode.OFF : GlobalIlluminationMode.DYNAMIC;
                RendererConfig expected = advancedOffBase.withImprovedLighting(true)
                        .withLightingPreset(expectedBudget).withGlobalIllumination(expectedGi)
                        .withCelestialGodRays(true)
                        .withDynamicShadows(value != QuickGraphicsPreset.LOW)
                        .withHeatHaze(value != QuickGraphicsPreset.LOW);
                require(updated.equals(expected),
                        "Quick tier changed Advanced Lighting outside its GI prerequisite or lost orthogonal settings");
                require(QuickGraphicsPreset.detect() == value,
                        "Quick tier was not reflected as active after applying its Advanced Lighting policy");
            }
            RendererConfig disabled = RendererConfig.load().withImprovedLighting(false);
            disabled.save();
            config.invalidateGlobalRebuildDependents();
            config.resetAllOptionsFromBindings();
            require(quality.getAppliedValue() == QuickGraphicsPreset.CUSTOM
                            && quality.isValueAllowed(QuickGraphicsPreset.CUSTOM)
                            && RendererConfig.load().equals(disabled),
                    "Disabled Advanced Lighting must keep its accurate Custom display without a write");
            QuickVisualStyle.apply(QuickVisualStyle.CUSTOM);
            require(RendererConfig.load().visualStyle() == VisualStyle.NATURAL,
                    "Custom display choice must not overwrite Natural");

            java.nio.file.Path modePath = net.fabricmc.loader.api.FabricLoader.getInstance()
                    .getConfigDir().resolve("metallum-frame-rate.properties");
            Method resetModeForTesting = FrameRateModeSettings.class.getDeclaredMethod("resetForTesting");
            resetModeForTesting.setAccessible(true);
            for (FrameRateMode retired : java.util.List.of(FrameRateMode.STABLE_FPS, FrameRateMode.MAXIMUM_SMOOTHNESS)) {
                Files.writeString(modePath, "schemaVersion=1\nmode=" + retired.name() + "\n", StandardCharsets.UTF_8);
                resetModeForTesting.invoke(null);
                require(FrameRateModeSettings.mode() == FrameRateMode.NO_GENERATION,
                        "Saved " + retired + " must migrate to Dynamic Resolution");
                java.util.Properties migrated = new java.util.Properties();
                try (var reader = Files.newBufferedReader(modePath, StandardCharsets.UTF_8)) {
                    migrated.load(reader);
                }
                require("NO_GENERATION".equals(migrated.getProperty("mode")),
                        "Legacy " + retired + " migration must persist the replacement");
            }
            require(GraphicsPreset.parse("performance") == GraphicsPreset.PERFORMANCE
                            && GraphicsPreset.parse("balanced") == GraphicsPreset.BALANCED
                            && GraphicsPreset.parse("custom") == GraphicsPreset.CUSTOM,
                    "Legacy quality names must retain their parsing contract");
            require(VisualStyle.parse("natural") == VisualStyle.NATURAL
                            && VisualStyle.parse("twilight") == VisualStyle.TWILIGHT,
                    "Legacy style serialization must remain unchanged");
        } finally {
            FrameRateModeSettings.setModeFromUi(FrameRateMode.MANUAL);
            original.save();
        }
    }

    /** Exercises both pages through actual Sodium Apply hooks and production quick binding. */
    @SuppressWarnings("unchecked")
    private static void testQualityApplyResynchronization(
            final EnumOption<?> registeredQuick, final EnumOption<?> registeredDetailed
    ) {
        RendererConfig original = RendererConfig.load();
        RendererConfig sentinel = new RendererConfig(true, LightingPreset.ULTRA, false, true,
                VisualStyle.REALISM, GlobalIlluminationMode.DYNAMIC, false);
        sentinel.save();
        try {
            boolean[] unrelated = {false};
            ConfigBuilderImpl builder = new ConfigBuilderImpl(
                    ignored -> new ConfigManager.ModMetadata("Quality coupling", "test"), "quality_coupling");
            builder.registerOwnModOptions().setName("Quality coupling")
                    .addPage(builder.createOptionPage().setName(Component.literal("Quick"))
                            .addOptionGroup(builder.createOptionGroup().setName(Component.literal("Quick"))
                                    .addOption(builder.createEnumOption(
                                                    Identifier.fromNamespaceAndPath("quality_coupling", "quick"), GraphicsPreset.class)
                                            .setStorageHandler(() -> { })
                                            .setName(Component.literal("Quick"))
                                            .setTooltip(Component.literal("Quick"))
                                            .setElementNameProvider(preset -> Component.translatable(preset.translationKey()))
                                            .setDefaultValue(GraphicsPreset.BALANCED)
                                            .setBinding(GraphicsPreset::apply, GraphicsPreset::detect)
                                            .setApplyHook(registeredQuick.getApplyHook()))))
                    .addPage(builder.createOptionPage().setName(Component.literal("Details"))
                            .addOptionGroup(builder.createOptionGroup().setName(Component.literal("Details"))
                                    .addOption(builder.createEnumOption(
                                                    Identifier.fromNamespaceAndPath("quality_coupling", "detailed"), LightingPreset.class)
                                            .setStorageHandler(() -> { })
                                            .setName(Component.literal("Detailed"))
                                            .setTooltip(Component.literal("Detailed"))
                                            .setElementNameProvider(preset -> Component.literal(preset.name()))
                                            .setDefaultValue(LightingPreset.BALANCED)
                                            .setBinding(value -> {
                                                // Match the production detail binding: Low owns reflections Off,
                                                // and a Performance budget forces GI Off.
                                                if (value == LightingPreset.PERFORMANCE) {
                                                    WaterReflectionConfig.setMode(WaterReflectionMode.OFF);
                                                }
                                                MetallumSettingsOptions.applyLightingPresetSelection(
                                                        RendererConfig.load(), value
                                                ).save();
                                            }, () -> RendererConfig.load().lightingPreset())
                                            .setApplyHook(registeredDetailed.getApplyHook()))
                                    .addOption(builder.createBooleanOption(
                                                    Identifier.fromNamespaceAndPath("quality_coupling", "unrelated"))
                                            .setStorageHandler(() -> { })
                                            .setName(Component.literal("Unrelated"))
                                            .setTooltip(Component.literal("Unrelated"))
                                            .setDefaultValue(false)
                                            .setBinding(value -> unrelated[0] = value, () -> unrelated[0]))));
            Config state = new Config(new ArrayList<>(builder.build()));
            EnumOption<GraphicsPreset> quick = (EnumOption<GraphicsPreset>) state.getOption(
                    Identifier.fromNamespaceAndPath("quality_coupling", "quick"));
            EnumOption<LightingPreset> detailed = (EnumOption<LightingPreset>) state.getOption(
                    Identifier.fromNamespaceAndPath("quality_coupling", "detailed"));
            BooleanOption separate = (BooleanOption) state.getOption(
                    Identifier.fromNamespaceAndPath("quality_coupling", "unrelated"));
            for (LightingPreset quality : LightingPreset.values()) {
                detailed.modifyValue(quality);
                state.applyAllOptions();
                GraphicsPreset expectedQuick = GraphicsPreset.detect(RendererConfig.load());
                require(quick.getAppliedValue() == expectedQuick
                                && detailed.getAppliedValue() == quality && !state.anyOptionChanged(),
                        "Detailed Apply left Quick quality or pending state stale for " + quality);
            }
            for (GraphicsPreset quality : new GraphicsPreset[]{GraphicsPreset.LOW,
                    GraphicsPreset.MEDIUM, GraphicsPreset.HIGH, GraphicsPreset.ULTRA}) {
                quick.modifyValue(quality);
                state.applyAllOptions();
                LightingPreset expectedBudget = switch (quality) {
                    case LOW -> LightingPreset.PERFORMANCE;
                    case MEDIUM -> LightingPreset.BALANCED;
                    case HIGH -> LightingPreset.HIGH;
                    case ULTRA -> LightingPreset.ULTRA;
                    case CUSTOM -> throw new AssertionError("Custom is display-only");
                    case PERFORMANCE -> LightingPreset.PERFORMANCE;
                    case BALANCED -> LightingPreset.BALANCED;
                };
                require(detailed.getAppliedValue() == expectedBudget
                                && quick.getAppliedValue() == quality && !state.anyOptionChanged(),
                        "Quick Apply left detailed quality or pending state stale for " + quality);
            }
            quick.modifyValue(GraphicsPreset.LOW);
            separate.modifyValue(true);
            state.applyAllOptions();
            require(unrelated[0] && detailed.getAppliedValue() == LightingPreset.PERFORMANCE
                            && !state.anyOptionChanged(),
                    "Quality resync silently discarded another option in the same Apply");
            RendererConfig selected = RendererConfig.load();
            require(selected.equals(sentinel.withLightingPreset(LightingPreset.PERFORMANCE)
                            .withGlobalIllumination(GlobalIlluminationMode.OFF).withDynamicShadows(false)
                            .withCelestialGodRays(true).withHeatHaze(false)),
                    "Quality UI coupling modified FI, appearance or diagnostic sentinels");
        } finally {
            original.save();
        }
    }

    private static void testAppearancePreservesQuality() {
        AppearancePreset look = new AppearancePreset("Saved natural look", VisualStyle.NATURAL,
                1.2f, 0.15f, 0.5f);
        for (LightingPreset quality : LightingPreset.values()) {
            RendererConfig current = new RendererConfig(true, quality, true, true,
                    VisualStyle.REALISM, GlobalIlluminationMode.DYNAMIC, false);
            RendererConfig selected = MetallumSettingsOptions.applyVisualStyleSelection(current, look.style());
            require(selected.visualStyle() == VisualStyle.NATURAL
                            && selected.withVisualStyle(current.visualStyle()).equals(current),
                    "Loading appearance changed lighting/GI/FI/diagnostic policy for " + quality);
            require(AdvancedLightingLayout.maxLightsForPreset(selected.lightingPreset())
                            == AdvancedLightingLayout.maxLightsForPreset(current.lightingPreset()),
                    "Loading appearance changed the light cap");
            require(SunShadowLayout.forPreset(selected.lightingPreset()).equals(
                            SunShadowLayout.forPreset(current.lightingPreset())),
                    "Loading appearance changed shadow range or budget");
        }
        HdrConfig currentHdr = new HdrConfig(HdrMode.OFF, HdrSourceEncoding.LINEAR,
                0.8f, 0.2f, true, true);
        HdrConfig selectedHdr = MetallumSettingsOptions.applyAppearanceHdrSelection(currentHdr, look);
        require(selectedHdr.equals(new HdrConfig(currentHdr.mode(), currentHdr.sourceEncoding(),
                        look.hdrStrength(), look.bloomStrength(), true, true)),
                "Loading appearance changed output admission, encoding or diagnostic/experiment flags");

        // Production loader intentionally excludes all reconstruction/performance setters.
        // This checks the actual entrypoint alongside immutable state-preservation assertions.
        try {
            String source = java.nio.file.Files.readString(java.nio.file.Path.of(
                    System.getProperty("metallum.tests.sourceRoot", "."),
                    "src/main/java/com/metallum/client/gui/MetallumSettingsOptions.java"));
            String loader = source.substring(source.indexOf("static void loadAppearancePreset("),
                    source.indexOf("private static void setLightingPreset("));
            require(!loader.contains("MetalFx") && !loader.contains("GraphicsPreset")
                            && !loader.contains("withLightingPreset") && !loader.contains("withGlobalIllumination")
                            && !loader.contains("withFrameInterpolation") && !loader.contains("WaterReflection"),
                    "Appearance loader changed scaling, FI, GI, reflections or lighting policy");
        } catch (java.io.IOException missingSource) {
            throw new AssertionError("Appearance policy source audit could not read the current loader", missingSource);
        }
    }

    private static void testCoupledApplyResynchronization() {
        boolean[] persisted = {false, false, false};
        ConfigBuilderImpl builder = new ConfigBuilderImpl(
                ignored -> new ConfigManager.ModMetadata("Coupled test", "test"),
                "coupled_test"
        );
        builder.registerOwnModOptions()
                .setName("Coupled test")
                .addPage(builder.createOptionPage()
                        .setName(Component.literal("Coupled test"))
                        .addOptionGroup(builder.createOptionGroup()
                                .setName(Component.literal("Coupled test"))
                                .addOption(builder.createBooleanOption(Identifier.fromNamespaceAndPath(
                                                "coupled_test", "advanced"
                                        ))
                                        .setStorageHandler(() -> { })
                                        .setName(Component.literal("Advanced"))
                                        .setTooltip(Component.literal("Advanced tooltip"))
                                        .setDefaultValue(false)
                                        .setBinding(value -> {
                                             persisted[0] = value;
                                             if (!value) {
                                                 persisted[1] = false;
                                             }
                                         }, () -> persisted[0])
                                         .setApplyHook(
                                                 MetallumSodiumConfig::resynchronizeCoupledSodiumBindings
                                         ))
                                 .addOption(builder.createBooleanOption(Identifier.fromNamespaceAndPath(
                                                 "coupled_test", "gi"
                                         ))
                                         .setStorageHandler(() -> { })
                                         .setName(Component.literal("GI"))
                                         .setTooltip(Component.literal("GI tooltip"))
                                         .setDefaultValue(false)
                                         .setBinding(value -> {
                                             persisted[1] = value;
                                             if (value) {
                                                 persisted[0] = true;
                                                 persisted[2] = false;
                                             }
                                         }, () -> persisted[1])
                                         .setApplyHook(
                                                 MetallumSodiumConfig::resynchronizeCoupledSodiumBindings
                                         ))
                                 .addOption(builder.createBooleanOption(Identifier.fromNamespaceAndPath(
                                                 "coupled_test", "debug"
                                         ))
                                         .setStorageHandler(() -> { })
                                         .setName(Component.literal("Debug"))
                                         .setTooltip(Component.literal("Debug tooltip"))
                                         .setDefaultValue(false)
                                         .setBinding(value -> {
                                             persisted[2] = value;
                                             if (value) {
                                                 persisted[1] = false;
                                             }
                                         }, () -> persisted[2])
                                         .setApplyHook(
                                                 MetallumSodiumConfig::resynchronizeCoupledSodiumBindings
                                         ))));

        Config config = new Config(new ArrayList<>(builder.build()));
        BooleanOption advanced = (BooleanOption) config.getOption(
                Identifier.fromNamespaceAndPath("coupled_test", "advanced")
        );
        BooleanOption gi = (BooleanOption) config.getOption(
                Identifier.fromNamespaceAndPath("coupled_test", "gi")
        );
        BooleanOption debug = (BooleanOption) config.getOption(
                Identifier.fromNamespaceAndPath("coupled_test", "debug")
        );

        gi.modifyValue(true);
        config.applyAllOptions();
        require(persisted[0] && persisted[1] && !persisted[2]
                        && Boolean.TRUE.equals(advanced.getAppliedValue())
                        && Boolean.TRUE.equals(gi.getAppliedValue())
                        && Boolean.FALSE.equals(debug.getAppliedValue())
                        && !config.anyOptionChanged(),
                "GI Apply left Sodium controls stale after enabling its prerequisite");

        debug.modifyValue(true);
        config.applyAllOptions();
        require(persisted[0] && !persisted[1] && persisted[2]
                        && Boolean.TRUE.equals(advanced.getAppliedValue())
                        && Boolean.FALSE.equals(gi.getAppliedValue())
                        && Boolean.TRUE.equals(debug.getAppliedValue())
                        && !config.anyOptionChanged(),
                "G4 Apply left the mutually exclusive GI control stale");

        gi.modifyValue(true);
        config.applyAllOptions();
        advanced.modifyValue(false);
        config.applyAllOptions();
        require(!persisted[0] && !persisted[1] && !persisted[2]
                        && Boolean.FALSE.equals(advanced.getAppliedValue())
                        && Boolean.FALSE.equals(gi.getAppliedValue())
                        && Boolean.FALSE.equals(debug.getAppliedValue())
                        && !config.anyOptionChanged(),
                "Advanced Apply left the dependent GI control stale after disabling it");
    }

    private static void testIndependentMetalFxControls() throws Exception {
        try (IsolatedLoaderConfig fixture = new IsolatedLoaderConfig()) {
            ConfigBuilderImpl builder = new ConfigBuilderImpl(
                    ignored -> new ConfigManager.ModMetadata("Metallum", "test"), "metallum");
            MetallumSodiumConfig.registerAdvancedConfig(builder);
            Config config = new Config(List.copyOf(builder.build()));
            @SuppressWarnings("unchecked")
            EnumOption<MetalFxUpscalingMode> upscaler = (EnumOption<MetalFxUpscalingMode>) config.getOption(
                    Identifier.fromNamespaceAndPath("metallum", "metalfx_upscaling"));
            IntegerOption minScale = (IntegerOption) config.getOption(
                    Identifier.fromNamespaceAndPath("metallum", "metalfx_minimum_scale"));
            require(config.getOption(Identifier.fromNamespaceAndPath("metallum", "metalfx_fi")) == null,
                    "FI toggle must not exist in settings");

            upscaler.modifyValue(MetalFxUpscalingMode.TEMPORAL);
            minScale.modifyValue(60);
            config.applyAllOptions();
            require(MetalFxUpscaling.requestedMode() == MetalFxUpscalingMode.TEMPORAL
                            && !MetalFxUpscaling.savedFrameInterpolation()
                            && MetalFxRenderSettings.load().minimumScale() == MetalFxRenderSettings.MinimumScale.P60,
                    "Manual Temporal and Minimum Scale must persist cleanly without FI");
            upscaler.modifyValue(MetalFxUpscalingMode.OFF);
            config.applyAllOptions();
            require(MetalFxUpscaling.requestedMode() == MetalFxUpscalingMode.OFF,
                    "Selecting Off must restore Native rendering");
        }
    }

    @SuppressWarnings("unchecked")
    private static void verifySettingsScreenLayoutContracts() throws Exception {
        Field pairedField = MetallumSettingsScreen.class.getDeclaredField("PAIRED_OPTIONS");
        pairedField.setAccessible(true);
        var paired = (java.util.Map<String, String>) pairedField.get(null);
        require("hdr_enabled".equals(paired.get("lighting_preset"))
                        && "global_illumination".equals(paired.get("dynamic_shadows"))
                        && "thin_material_sss".equals(paired.get("god_rays"))
                        && "reflection_all_surfaces".equals(paired.get("water_reflection_mode")),
                "Lighting and reflection paired rows must match the expected layout");

        Field sliderEnumsField = MetallumSettingsScreen.class.getDeclaredField("SLIDER_ENUM_OPTIONS");
        sliderEnumsField.setAccessible(true);
        var sliderEnums = (java.util.Set<String>) sliderEnumsField.get(null);
        require(sliderEnums.contains("ssr_quality") && sliderEnums.contains("reflection_distance"),
                "Both SSR quality and Geometry range must render as sliders");

        Field sectionField = MetallumSettingsScreen.class.getDeclaredField("SECTION_HEADER_BEFORE");
        sectionField.setAccessible(true);
        var sections = (java.util.Map<String, String>) sectionField.get(null);
        require("metallum.options.section.lighting".equals(sections.get("lighting_preset"))
                        && "metallum.options.group.metalfx".equals(sections.get("metalfx_output_resolution")),
                "Lighting and Smoothness & Resolution section headers must align with the merged layout");

        var draft = MetallumSettingsOptions.create();
        var graphicsOptions = draft.pages().get(1).groups().get(0).options();
        List<String> paths = graphicsOptions.stream().map(o -> o.id().getPath()).toList();
        require(paths.subList(0, 7).equals(List.of(
                        "lighting_preset", "hdr_enabled", "dynamic_shadows", "global_illumination",
                        "god_rays", "thin_material_sss", "heat_haze")),
                "Lighting must include Heat Haze after the God Rays and SSS row");
        int techIndex = paths.indexOf("water_reflection_mode");
        int surfacesIndex = paths.indexOf("reflection_all_surfaces");
        require(techIndex >= 0 && surfacesIndex == techIndex + 1,
                "reflection_all_surfaces must immediately follow water_reflection_mode to share one row");
    }

    private static Option findOption(
            final List<OptionPage> pages,
            final Field idField,
            final String path
    ) throws IllegalAccessException {
        Option option = findOptionOrNull(pages, idField, path);
        if (option != null) return option;
        throw new AssertionError("Missing Metallum Sodium option "
                + Identifier.fromNamespaceAndPath("metallum", path));
    }

    private static Option findOptionOrNull(
            final List<OptionPage> pages,
            final Field idField,
            final String path
    ) throws IllegalAccessException {
        Identifier expected = Identifier.fromNamespaceAndPath("metallum", path);
        for (OptionPage page : pages) {
            for (OptionGroup group : page.groups()) {
                for (Option candidate : group.options()) {
                    if (expected.equals(idField.get(candidate))) {
                        return candidate;
                    }
                }
            }
        }
        return null;
    }

    private static void requireRestartBoolean(final Option option, final String name) {
        require(option instanceof BooleanOption,
                "Metallum " + name + " option is missing or has the wrong type");
        require(option.getFlags().contains(OptionFlag.REQUIRES_GAME_RESTART.getId()),
                "Metallum " + name + " must require a full game restart");
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
