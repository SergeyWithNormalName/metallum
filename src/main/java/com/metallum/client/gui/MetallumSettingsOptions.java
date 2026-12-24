package com.metallum.client.gui;

import com.metallum.Metallum;

import com.metallum.client.gi.debug.GiTransportDebugSettings;
import com.metallum.client.hdr.HdrConfig;
import com.metallum.client.hdr.HdrMode;
import com.metallum.client.material.labpbr.ThinSssConfig;
import com.metallum.client.material.labpbr.ThinSssMode;
import com.metallum.client.metal.render.MetalDevice;
import com.metallum.client.metalfx.MetalFxRenderSettings;
import com.metallum.client.metalfx.MetalFxUpscaling;
import com.metallum.client.metalfx.MetalFxUpscalingMode;
import com.metallum.client.metalfx.OverlaySettings;
import com.metallum.client.renderer.GlobalIlluminationMode;
import com.metallum.client.renderer.GodRaysMode;
import com.metallum.client.renderer.GraphicsPreset;
import com.metallum.client.renderer.HeatHazeConfig;
import com.metallum.client.renderer.LightingPreset;
import com.metallum.client.renderer.RendererConfig;
import com.metallum.client.renderer.style.AppearancePreset;
import com.metallum.client.renderer.style.VisualStyle;
import com.metallum.client.renderer.style.VisualStyleRuntime;
import com.metallum.client.renderer.interpolation.FrameRateMode;
import com.metallum.client.renderer.interpolation.FrameRateModeSettings;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;


public final class MetallumSettingsOptions {
    private MetallumSettingsOptions() {}

    static void stageGraphicsPreset(final SettingsDraft draft, final GraphicsPreset preset) {
        GraphicsPreset.Quality quality = preset.quality();
        if (quality == null) return;
        draft.stagePresetFrom((SettingsDraft.EnumOption<?>) draft.getOption(id("graphics_preset")));
        setDraftEnum(draft, "lighting_preset", quality.lighting());
        ((SettingsDraft.BooleanOption) draft.getOption(id("dynamic_shadows")))
                .stagePresetValue(quality.dynamicShadows());
        ((SettingsDraft.BooleanOption) draft.getOption(id("global_illumination")))
                .stagePresetValue(quality.gi().isDynamic());
        setDraftEnum(draft, "thin_material_sss", quality.thinSssMode());
        ((SettingsDraft.BooleanOption) draft.getOption(id("heat_haze")))
                .stagePresetValue(quality.heatHaze());
        ReflectionOptions.stage(draft, quality);
        setDraftEnum(draft, "god_rays", quality.rays());
        setDraftEnum(draft, "metalfx_upscaling", quality.scaler());
        ((SettingsDraft.IntegerOption) draft.getOption(id("metalfx_minimum_scale")))
                .stagePresetValue(MetalFxRenderSettings.MinimumScale.AUTO.sliderValue());
    }

    @SuppressWarnings("unchecked")
    private static <E extends Enum<E>> void setDraftEnum(
            final SettingsDraft draft, final String name, final E value
    ) {
        ((SettingsDraft.EnumOption<E>) draft.getOption(id(name))).stagePresetValue(value);
    }

    static GraphicsPreset previewGraphicsPreset(final SettingsDraft draft, final GraphicsPreset selected) {
        GraphicsPreset.Quality quality = selected.quality();
        if (quality == null) return selected;
        if (((SettingsDraft.EnumOption<?>) draft.getOption(id("lighting_preset"))).getValidatedValue()
                        != quality.lighting()
                || ((SettingsDraft.BooleanOption) draft.getOption(id("global_illumination"))).getValidatedValue()
                        != quality.gi().isDynamic()
                || ((SettingsDraft.BooleanOption) draft.getOption(id("dynamic_shadows"))).getValidatedValue()
                        != quality.dynamicShadows()
                || ((SettingsDraft.EnumOption<?>) draft.getOption(id("thin_material_sss"))).getValidatedValue()
                        != quality.thinSssMode()
                || ((SettingsDraft.BooleanOption) draft.getOption(id("heat_haze"))).getValidatedValue()
                        != quality.heatHaze()
                || !ReflectionOptions.matches(draft, quality)
                || ((SettingsDraft.EnumOption<?>) draft.getOption(id("god_rays"))).getValidatedValue()
                        != quality.rays()
                || ((SettingsDraft.EnumOption<?>) draft.getOption(id("metalfx_upscaling"))).getValidatedValue()
                        != quality.scaler()
                || ((SettingsDraft.IntegerOption) draft.getOption(id("metalfx_minimum_scale"))).getValidatedValue()
                        != MetalFxRenderSettings.MinimumScale.AUTO.sliderValue()) {
            return GraphicsPreset.CUSTOM;
        }
        return selected;
    }

    /** Full settings are constructed only for the standalone Metallum screen. */
    public static SettingsDraft create() {
        // Keep slider indices stable while the window is resized.
        final var resolutionChoices = outputResolutionList();
        var builder = new SettingsDraft.Builder();
        builder
            .addPage(builder.createOptionPage()
                .setName(Component.translatable("metallum.options.page"))
                // 1. Основные настройки (Quick Settings / Summary)
                .addOptionGroup(builder.createOptionGroup()
                    .setName(Component.translatable("metallum.options.group.summary"))
                    .addOption(builder.createEnumOption(
                                Identifier.fromNamespaceAndPath("metallum", "graphics_preset"),
                                GraphicsPreset.class
                            )
                            .setName(Component.translatable("metallum.options.graphics_preset.name"))
                            .setTooltip(Component.translatable("metallum.options.graphics_preset.tooltip"))
                            .requiresRestart()
                            .setElementNameProvider(preset -> Component.translatable(preset.translationKey()))
                            .setAllowedValuesProvider(ignored -> GraphicsPreset.selectableValues())
                            .setDefaultValue(GraphicsPreset.MEDIUM)
                            .setBinding(
                                    GraphicsPreset::apply,
                                    GraphicsPreset::detect
                            )
                            .resynchronizeBindingsOnApply()
                    )
                    .addOption(builder.createEnumOption(
                                Identifier.fromNamespaceAndPath("metallum", "visual_style"),
                                VisualStyle.class
                            )
                            .setName(Component.translatable("metallum.options.visual_style.name"))
                            .setTooltip(style -> Component.translatable(
                                    "metallum.options.visual_style.tooltip." + style.persistentName()
                            ))
                            .setElementNameProvider(style -> Component.translatable(
                                    "metallum.options.visual_style." + style.persistentName()
                            ))
                            .setAllowedValuesProvider(ignored -> VisualStyle.selectableValues())
                            .setDefaultValue(VisualStyle.VANILLA)
                            .setBinding(
                                    MetallumSettingsOptions::setVisualStyle,
                                    () -> VisualStyleRuntime.activeStyle().selection()
                            )
                    )
                )
            )
            .addPage(builder.createOptionPage()
                .setName(Component.translatable("metallum.options.page.details"))
                // 2. Графика (Освещение и отражения)
                .addOptionGroup(builder.createOptionGroup()
                    .setName(Component.translatable("metallum.options.group.graphics"))
                    .addOption(builder.createEnumOption(
                                Identifier.fromNamespaceAndPath("metallum", "lighting_preset"),
                                LightingPreset.class
                            )
                            .setName(Component.translatable("metallum.options.lighting_preset.name"))
                            .setTooltip(Component.translatable("metallum.options.lighting_preset.tooltip"))
                            .setAllowedValuesProvider(
                                    ignored -> new LinkedHashSet<>(List.of(LightingPreset.PERFORMANCE,
                                            LightingPreset.BALANCED, LightingPreset.HIGH, LightingPreset.ULTRA))
                            )
                            .setElementNameProvider(preset -> Component.translatable(
                                    "metallum.options.lighting_preset."
                                            + preset.name().toLowerCase(Locale.ROOT)
                            ))
                            .requiresRestart()
                            .setDefaultValue(LightingPreset.BALANCED)
                            .setBinding(
                                    MetallumSettingsOptions::setLightingPreset,
                                    () -> RendererConfig.load().lightingPreset()
                            )
                            .resynchronizeBindingsOnApply()
                    )
                    .addOption(builder.createBooleanOption(Identifier.fromNamespaceAndPath("metallum", "hdr_enabled"))
                            .setName(Component.translatable("metallum.options.hdr_enabled.name"))
                            .setTooltip(Component.translatable("metallum.options.hdr_enabled.tooltip"))
                            .requiresRestart()
                            .setDefaultValue(true)
                            .setBinding(
                                    enabled -> updateConfig(c -> new HdrConfig(enabled ? HdrMode.AUTO : HdrMode.OFF, c.sourceEncoding(), c.hdrStrength(), c.bloomStrength(), c.diagnosticPattern(), c.experimentalFp16())),
                                    () -> getConfig().mode() != HdrMode.OFF
                            )
                    )
                    .addOption(builder.createBooleanOption(id("dynamic_shadows"))
                            .setName(Component.translatable("metallum.options.dynamic_shadows.name"))
                            .setTooltip(Component.translatable("metallum.options.dynamic_shadows.tooltip"))
                            .setDefaultValue(true)
                            .setBinding(enabled -> RendererConfig.load().withDynamicShadows(enabled).save(),
                                    () -> RendererConfig.load().dynamicShadows())
                            .resynchronizeBindingsOnApply()
                    )
                    .addOption(builder.createBooleanOption(Identifier.fromNamespaceAndPath(
                                    "metallum", "global_illumination"
                            ))
                            .setName(Component.translatable("metallum.options.global_illumination.name"))
                            .setTooltip(Component.translatable("metallum.options.global_illumination.tooltip"))
                            .requiresRestart()
                            .setDefaultValue(false)
                            .setBinding(
                                    MetallumSettingsOptions::setGlobalIllumination,
                                    () -> RendererConfig.load().globalIllumination().isDynamic()
                            )
                            .resynchronizeBindingsOnApply()
                    )
                    .addOption(builder.createEnumOption(
                                Identifier.fromNamespaceAndPath("metallum", "god_rays"),
                                GodRaysMode.class
                            )
                            .setName(Component.translatable("metallum.options.god_rays.name"))
                            .setTooltip(Component.translatable("metallum.options.god_rays.tooltip"))
                            .setElementNameProvider(mode -> Component.translatable(mode.translationKey()))
                            .setAllowedValuesProvider(ignored -> GodRaysMode.detect() == GodRaysMode.LOCAL
                                    ? EnumSet.allOf(GodRaysMode.class)
                                    : EnumSet.of(GodRaysMode.OFF, GodRaysMode.SUN, GodRaysMode.ALL))
                            .setDefaultValue(GodRaysMode.SUN)
                            .setBinding(GodRaysMode::apply, GodRaysMode::detect)
                            .resynchronizeBindingsOnApply()
                    )
                    .addOption(builder.createEnumOption(id("thin_material_sss"), ThinSssMode.class)
                            .setName(Component.translatable("metallum.options.thin_material_sss.name"))
                            .setTooltip(Component.translatable("metallum.options.thin_material_sss.tooltip"))
                            .requiresRestart()
                            .setElementNameProvider(mode -> Component.translatable(mode.translationKey()))
                            .setDefaultValue(GraphicsPreset.MEDIUM.quality().thinSssMode())
                            .setBinding(ThinSssConfig::setRequestedMode, ThinSssConfig::requestedMode)
                            .resynchronizeBindingsOnApply()
                    )
                    .addOption(builder.createBooleanOption(id("heat_haze"))
                            .setName(Component.translatable("metallum.options.heat_haze.name"))
                            .setTooltip(Component.translatable("metallum.options.heat_haze.tooltip"))
                            .setDefaultValue(GraphicsPreset.MEDIUM.quality().heatHaze())
                            .setBinding(HeatHazeConfig::setEnabled, HeatHazeConfig::enabled)
                            .resynchronizeBindingsOnApply()
                    )
                    .addOption(ReflectionOptions.technology(builder))
                    .addOption(ReflectionOptions.surfaces(builder))
                    .addOption(ReflectionOptions.quality(builder))
                    .addOption(ReflectionOptions.distance(builder))
                    // 3. Плавность и разрешение (подраздел внутри «Качество графики»)
                    .addOption(builder.createIntegerOption(id("metalfx_output_resolution"))
                            .setName(Component.translatable("metallum.options.metalfx_output_resolution.name"))
                            .setTooltip(Component.translatable("metallum.options.metalfx_output_resolution.tooltip"))
                            .setEnabledProvider(ignored -> resolutionChoices.size() > 1)
                            .setRange(0, resolutionChoices.size() - 1, 1)
                            .setValueFormatter(value -> outputResolutionLabel(outputResolutionAt(resolutionChoices, value)))
                            .setDefaultValue(resolutionChoices.size() - 1)
                            .setBinding(value -> MetalFxRenderSettings.setOutputResolution(outputResolutionAt(resolutionChoices, value)),
                                    () -> visibleOutputResolutionIndex(resolutionChoices))
                    )
                    .addOption(builder.createEnumOption(
                                Identifier.fromNamespaceAndPath("metallum", "metalfx_upscaling"),
                                MetalFxUpscalingMode.class
                            )
                            .setName(Component.translatable("metallum.options.metalfx_upscaling.name"))
                            .setTooltip(MetallumSettingsOptions::upscalingTooltip)
                            .setElementNameProvider(mode -> Component.translatable(mode.translationKey()))
                            .setAllowedValuesProvider(ignored -> EnumSet.of(MetalFxUpscalingMode.OFF,
                                    MetalFxUpscalingMode.SPATIAL, MetalFxUpscalingMode.TEMPORAL))
                            .setDefaultValue(MetalFxUpscalingMode.OFF)
                            .setBinding(
                                    MetalFxUpscaling::setRequestedModeFromAdvancedConfig,
                                    MetallumSettingsOptions::activeUpscalingForUi
                            )
                            .resynchronizeBindingsOnApply()
                    )
                    .addOption(builder.createIntegerOption(
                                Identifier.fromNamespaceAndPath("metallum", "metalfx_minimum_scale")
                            )
                            .setName(Component.translatable("metallum.options.metalfx_minimum_scale.name"))
                            .setTooltip(Component.translatable("metallum.options.metalfx_minimum_scale.tooltip"))
                            .setEnabledProvider(
                                    MetallumSettingsOptions::isUpscalingEnabled,
                                    id("metalfx_upscaling")
                            )
                            .setRange(35, 100, 5)
                            .setValueFormatter(value -> value == 35
                                    ? Component.translatable("metallum.options.metalfx_minimum_scale.auto")
                                    : Component.literal(value + "%"))
                            .setDefaultValue(35)
                            .setBinding(MetalFxUpscaling::setMinimumScaleFromAdvancedConfig,
                                    MetallumSettingsOptions::activeMinimumScaleForUi)
                            .resynchronizeBindingsOnApply()
                    )
                    .addOption(builder.createIntegerOption(id("metalfx_target_frame_rate"))
                            .setName(Component.translatable("metallum.options.metalfx_target_frame_rate.name"))
                            .setTooltip(Component.translatable("metallum.options.metalfx_target_frame_rate.tooltip"))
                            .setRange(1, MetalFxRenderSettings.MAX_TARGET_FPS, 1)
                            .setValueFormatter(value -> Component.literal(value + " FPS"))
                            .setDefaultValue(120)
                            .setBinding(MetalFxRenderSettings::setTargetFps,
                                    () -> MetalFxRenderSettings.load().targetFps())
                    )
                    .addOption(builder.createBooleanOption(id("metalfx_fps_limit"))
                            .setName(Component.translatable("metallum.options.metalfx_fps_limit.name"))
                            .setTooltip(Component.translatable("metallum.options.metalfx_fps_limit.tooltip"))
                            .setDefaultValue(false)
                            .setBinding(MetalFxRenderSettings::setFpsLimitEnabled,
                                    MetalFxRenderSettings::isFpsLimitEnabled)
                    )
                    .addOption(builder.createBooleanOption(
                                Identifier.fromNamespaceAndPath("metallum", "overlay_fps")
                            )
                            .setName(Component.translatable("metallum.options.overlay_fps.name"))
                            .setTooltip(Component.translatable("metallum.options.overlay_fps.tooltip"))
                            .setDefaultValue(false)
                            .setBinding(
                                    enabled -> OverlaySettings.save(OverlaySettings.load().withFps(enabled)),
                                    () -> OverlaySettings.load().fps()
                            )
                    )
                    .addOption(builder.createBooleanOption(
                                Identifier.fromNamespaceAndPath("metallum", "overlay_resolution")
                            )
                            .setName(Component.translatable("metallum.options.overlay_resolution.name"))
                            .setTooltip(Component.translatable("metallum.options.overlay_resolution.tooltip"))
                            .setDefaultValue(false)
                            .setBinding(
                                    enabled -> OverlaySettings.save(OverlaySettings.load().withResolution(enabled)),
                                    () -> OverlaySettings.load().resolution()
                            )
                    )
                    .addOption(builder.createBooleanOption(
                                Identifier.fromNamespaceAndPath("metallum", "overlay_frame_timings")
                            )
                            .setName(Component.translatable("metallum.options.overlay_frame_timings.name"))
                            .setTooltip(Component.translatable("metallum.options.overlay_frame_timings.tooltip"))
                            .setDefaultValue(false)
                            .setBinding(
                                    enabled -> OverlaySettings.save(OverlaySettings.load().withFrameTimings(enabled)),
                                    () -> OverlaySettings.load().frameTimings()
                            )
                    )
                    .addOption(builder.createBooleanOption(
                                Identifier.fromNamespaceAndPath("metallum", "overlay_frame_graphs")
                            )
                            .setName(Component.translatable("metallum.options.overlay_frame_graphs.name"))
                            .setTooltip(Component.translatable("metallum.options.overlay_frame_graphs.tooltip"))
                            .setDefaultValue(false)
                            .setBinding(
                                    enabled -> OverlaySettings.save(OverlaySettings.load().withFrameGraphs(enabled)),
                                    () -> OverlaySettings.load().frameGraphs()
                            )
                    )
                    .addOption(builder.createBooleanOption(
                                Identifier.fromNamespaceAndPath("metallum", "overlay_presentation_details")
                            )
                            .setName(Component.translatable("metallum.options.overlay_presentation_details.name"))
                            .setTooltip(Component.translatable("metallum.options.overlay_presentation_details.tooltip"))
                            .setDefaultValue(false)
                            .setBinding(
                                    enabled -> OverlaySettings.save(OverlaySettings.load().withPresentationDetails(enabled)),
                                    () -> OverlaySettings.load().presentationDetails()
                            )
                    )
                )
                // 4. Стиль (Style & Appearance Presets)
                .addOptionGroup(builder.createOptionGroup()
                    .setName(Component.translatable("metallum.options.group.style"))
                    .addOption(builder.createExternalButtonOption(
                                    Identifier.fromNamespaceAndPath("metallum", "appearance_presets")
                            )
                            .setName(Component.translatable("metallum.options.appearance_presets.name"))
                            .setTooltip(Component.translatable("metallum.options.appearance_presets.tooltip"))
                            .setScreenConsumer(parent -> Minecraft.getInstance().gui.setScreen(
                                    new AppearancePresetScreen(parent)
                            ))
                    )
                )
            );
        return builder.build();
    }

    private static Identifier id(final String path) {
        return Identifier.fromNamespaceAndPath("metallum", path);
    }

    private static EnumSet<MetalFxRenderSettings.OutputResolution> outputResolutionChoices() {
        Minecraft minecraft = Minecraft.getInstance();
        var window = minecraft == null ? null : minecraft.getWindow();
        return window == null ? EnumSet.of(MetalFxRenderSettings.OutputResolution.NATIVE)
                : MetalFxRenderSettings.OutputResolution.choicesFor(window.getWidth(), window.getHeight());
    }

    private static Component outputResolutionLabel(final MetalFxRenderSettings.OutputResolution resolution) {
        if (resolution == MetalFxRenderSettings.OutputResolution.NATIVE) {
            return Component.translatable("metallum.options.metalfx_output_resolution.native");
        }
        var window = Minecraft.getInstance().getWindow();
        return Component.literal(resolution.label(window.getWidth(), window.getHeight()));
    }

    private static List<MetalFxRenderSettings.OutputResolution> outputResolutionList() {
        var choices = new ArrayList<>(outputResolutionChoices());
        choices.remove(MetalFxRenderSettings.OutputResolution.NATIVE);
        choices.add(MetalFxRenderSettings.OutputResolution.NATIVE);
        return choices;
    }

    private static MetalFxRenderSettings.OutputResolution outputResolutionAt(
            final List<MetalFxRenderSettings.OutputResolution> choices, final int index) {
        return choices.get(Math.max(0, Math.min(index, choices.size() - 1)));
    }

    private static int visibleOutputResolutionIndex(final List<MetalFxRenderSettings.OutputResolution> choices) {
        int index = choices.indexOf(MetalFxRenderSettings.load().outputResolution());
        return index >= 0 ? index : choices.size() - 1;
    }

    private static boolean isUpscalingEnabled(final SettingsDraft.Values state) {
        return state.readEnumOption(id("metalfx_upscaling"), MetalFxUpscalingMode.class) != MetalFxUpscalingMode.OFF;
    }

    private static Component upscalingTooltip(final MetalFxUpscalingMode mode) {
        Component description = Component.translatable("metallum.options.metalfx_upscaling.tooltip."
                + mode.upscalerOnly().name().toLowerCase(Locale.ROOT));
        if (FrameRateModeSettings.mode() == FrameRateMode.MANUAL) return description;
        return Component.empty()
                .append(description)
                .append(Component.literal("\n"))
                .append(Component.translatable(
                        "metallum.options.metalfx_upscaling.profile_override_note"));
    }

    private static MetalFxUpscalingMode activeUpscalingForUi() {
        return switch (FrameRateModeSettings.mode()) {
            case BALANCE -> MetalFxUpscalingMode.TEMPORAL;
            case NO_GENERATION, MAXIMUM_SMOOTHNESS -> MetalFxUpscalingMode.SPATIAL;
            case MANUAL, STABLE_FPS -> MetalFxUpscaling.requestedMode().upscalerOnly();
        };
    }

    static List<Integer> minimumScaleChoices(final SettingsDraft draft) {
        var scaler = (SettingsDraft.EnumOption<?>) draft.getOption(id("metalfx_upscaling"));
        if (scaler.getValidatedValue() == MetalFxUpscalingMode.TEMPORAL) {
            var tier = (SettingsDraft.EnumOption<?>) draft.getOption(id("graphics_preset"));
            return tier.getValidatedValue() == GraphicsPreset.CUSTOM
                    ? List.of(50, 55, 60, 65, 70, 75) : List.of(35, 50, 55, 60, 65, 70, 75);
        }
        return List.of(35, 40, 45, 50, 55, 60, 65, 70, 75, 80, 85, 90, 95, 100);
    }

    private static int activeMinimumScaleForUi() {
        return switch (FrameRateModeSettings.mode()) {
            case BALANCE, NO_GENERATION, MAXIMUM_SMOOTHNESS ->
                    MetalFxRenderSettings.MinimumScale.AUTO.sliderValue();
            case MANUAL, STABLE_FPS -> {
                var scale = MetalFxRenderSettings.load().minimumScale();
                yield activeUpscalingForUi() == MetalFxUpscalingMode.TEMPORAL
                        ? scale.manualTemporalPercent() : scale.sliderValue();
            }
        };
    }

    static HdrConfig getConfig() {
        MetalDevice device = MetalDevice.getInstance();
        return device != null ? device.hdrConfig() : HdrConfig.load();
    }

    static void setVisualStyle(final VisualStyle style) {
        if (VisualStyleRuntime.activeStyle() == style) return;
        try {
            com.metallum.client.renderer.style.AppearanceSettings.selectBuiltIn(
                    applyVisualStyleSelection(RendererConfig.load(), style));
        } catch (java.io.IOException exception) {
            Metallum.LOGGER.warn("Unable to save visual style; preserving applied appearance", exception);
            return;
        }
        VisualStyleRuntime.setStyle(style);
    }

    public static RendererConfig applyVisualStyleSelection(final RendererConfig current, final VisualStyle style) {
        return current.withVisualStyle(style);
    }

    public static HdrConfig applyAppearanceHdrSelection(final HdrConfig current, final AppearancePreset preset) {
        return new HdrConfig(current.mode(), current.sourceEncoding(), preset.hdrStrength(),
                preset.bloomStrength(), current.diagnosticPattern(), current.experimentalFp16());
    }

    static void loadAppearancePreset(final AppearancePreset preset) throws java.io.IOException {
        // Persist before applying so an unavailable file cannot silently lose the user's work.
        com.metallum.client.renderer.style.AppearanceSettings.store().saveActive(preset);
        VisualStyleRuntime.setAppearance(preset.style(), preset.customization());
        applyVisualStyleSelection(RendererConfig.load(), preset.style()).save();
        updateConfig(current -> applyAppearanceHdrSelection(current, preset));
        com.metallum.client.lighting.GodRayVisibilityDiagnostic.setIntensity(preset.godRayIntensity());
        ThinSssConfig.setRequestedStrength(preset.thinSssStrength());
    }

    private static void setLightingPreset(final LightingPreset preset) {
        // Changing only the shadow budget must preserve an implicit SSS default on restart.
        ThinSssConfig.setRequestedMode(ThinSssConfig.requestedMode());
        applyLightingPresetSelection(RendererConfig.load(), preset).save();
    }

    public static RendererConfig applyLightingPresetSelection(
            final RendererConfig current,
            final LightingPreset preset
    ) {
        return current.withLightingPreset(preset);
    }

    private static void setGlobalIllumination(final boolean enabled) {
        if (enabled) {
            GiTransportDebugSettings.setEnabled(false);
        }
        applyGlobalIlluminationSelection(RendererConfig.load(), enabled).save();
    }

    public static RendererConfig applyImprovedLightingSelection(
            final RendererConfig current,
            final boolean enabled
    ) {
        RendererConfig updated = current.withImprovedLighting(enabled);
        return enabled
                ? updated
                : updated.withGlobalIllumination(GlobalIlluminationMode.OFF);
    }

    public static RendererConfig applyGlobalIlluminationSelection(
            final RendererConfig current,
            final boolean enabled
    ) {
        return applyGlobalIlluminationSelection(current,
                enabled ? GlobalIlluminationMode.DYNAMIC : GlobalIlluminationMode.OFF);
    }

    public static RendererConfig applyGlobalIlluminationSelection(
            final RendererConfig current,
            final GlobalIlluminationMode mode
    ) {
        RendererConfig updated = current.withGlobalIllumination(mode);
        return mode.isDynamic() ? updated.withImprovedLighting(true) : updated;
    }

    static void updateConfig(java.util.function.Function<HdrConfig, HdrConfig> updater) {
        MetalDevice device = MetalDevice.getInstance();
        HdrConfig current = device != null ? device.hdrConfig() : HdrConfig.load();
        HdrConfig updated = updater.apply(current);
        if (device != null) {
            device.updateHdrConfig(updated);
        } else {
            updated.save();
        }
    }
}
