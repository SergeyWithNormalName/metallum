package com.metallum.client.gui;

import com.metallum.client.lighting.reflection.ReflectionDistance;
import com.metallum.client.lighting.reflection.ReflectionSetting;
import com.metallum.client.lighting.reflection.ReflectionTechnology;
import com.metallum.client.lighting.reflection.SsrQuality;
import com.metallum.client.lighting.reflection.WaterReflectionConfig;
import com.metallum.client.renderer.GraphicsPreset;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.util.Locale;

/** Shared reflection controls. Dependencies always read the pending choice, including in Sodium. */
final class ReflectionOptions {
    private static final Identifier TECHNOLOGY = Identifier.parse("metallum:water_reflection_mode");
    private static final Identifier QUALITY = Identifier.parse("metallum:ssr_quality");
    private static final Identifier DISTANCE = Identifier.parse("metallum:reflection_distance");
    private static final Identifier SURFACES = Identifier.parse("metallum:reflection_all_surfaces");
    private static final GraphicsPreset.Quality DEFAULT = GraphicsPreset.MEDIUM.quality();

    private ReflectionOptions() {}

    static SettingsDraft.EnumOption<ReflectionTechnology> technology(SettingsDraft.Builder builder) {
        return builder.createEnumOption(TECHNOLOGY, ReflectionTechnology.class)
                .setName(Component.translatable("metallum.options.water_reflection_mode.name"))
                .setTooltip(Component.translatable("metallum.options.water_reflection_mode.tooltip"))
                .setElementNameProvider(mode -> {
                    boolean restart = WaterReflectionConfig.isRestartRequiredFor(ReflectionSetting.of(mode, true));
                    return Component.translatable("metallum.options.water_reflection_mode."
                            + mode.name().toLowerCase(Locale.ROOT) + (restart ? ".restart" : ""));
                })
                .setDefaultValue(DEFAULT.reflections().technology())
                .setBinding(WaterReflectionConfig::setTechnology, WaterReflectionConfig::getTechnology)
                .resynchronizeBindingsOnApply();
    }

    static SettingsDraft.EnumOption<SsrQuality> quality(SettingsDraft.Builder builder) {
        return builder.createEnumOption(QUALITY, SsrQuality.class)
                .setName(Component.translatable("metallum.options.ssr_quality.name"))
                .setTooltip(Component.translatable("metallum.options.ssr_quality.tooltip"))
                .setElementNameProvider(value -> Component.translatable(
                        "metallum.options.ssr_quality." + value.name().toLowerCase(Locale.ROOT)))
                .setEnabledProvider(state -> selected(state).usesScreenSpace(), TECHNOLOGY)
                .setDefaultValue(DEFAULT.ssrQuality())
                .setBinding(WaterReflectionConfig::setSsrQuality, WaterReflectionConfig::getSsrQuality)
                .resynchronizeBindingsOnApply();
    }

    static SettingsDraft.EnumOption<ReflectionDistance> distance(SettingsDraft.Builder builder) {
        return builder.createEnumOption(DISTANCE, ReflectionDistance.class)
                .setName(Component.translatable("metallum.options.reflection_distance.name"))
                .setTooltip(Component.translatable("metallum.options.reflection_distance.tooltip"))
                .setElementNameProvider(value -> Component.translatable(
                        "metallum.options.reflection_distance.blocks", value.blocks()))
                .setEnabledProvider(state -> selected(state).usesGeometry(), TECHNOLOGY)
                .setDefaultValue(DEFAULT.reflectionDistance())
                .setBinding(WaterReflectionConfig::setDistance, WaterReflectionConfig::getDistance)
                .resynchronizeBindingsOnApply();
    }

    static SettingsDraft.BooleanOption surfaces(SettingsDraft.Builder builder) {
        return builder.createBooleanOption(SURFACES)
                .setName(Component.translatable("metallum.options.reflection_all_surfaces.name"))
                .setTooltip(Component.translatable("metallum.options.reflection_all_surfaces.tooltip"))
                .setEnabledProvider(state -> selected(state) != ReflectionTechnology.OFF, TECHNOLOGY)
                .setDefaultValue(DEFAULT.reflections().allSurfaces())
                .setBinding(WaterReflectionConfig::setAllSurfaces, WaterReflectionConfig::isPersistedAllSurfaces)
                .resynchronizeBindingsOnApply();
    }

    private static ReflectionTechnology selected(SettingsDraft.Values state) {
        return state.readEnumOption(TECHNOLOGY, ReflectionTechnology.class);
    }

    static void stage(SettingsDraft draft, GraphicsPreset.Quality preset) {
        option(draft, TECHNOLOGY, ReflectionTechnology.class).stagePresetValue(preset.reflections().technology());
        option(draft, QUALITY, SsrQuality.class).stagePresetValue(preset.ssrQuality());
        option(draft, DISTANCE, ReflectionDistance.class).stagePresetValue(preset.reflectionDistance());
        ((SettingsDraft.BooleanOption) draft.getOption(SURFACES)).stagePresetValue(preset.reflections().allSurfaces());
    }

    static boolean matches(SettingsDraft draft, GraphicsPreset.Quality preset) {
        var technology = option(draft, TECHNOLOGY, ReflectionTechnology.class).getValidatedValue();
        boolean allSurfaces = ((SettingsDraft.BooleanOption) draft.getOption(SURFACES)).getValidatedValue();
        return ReflectionSetting.of(technology, allSurfaces) == preset.reflections()
                && preset.matchesReflectionDetail(option(draft, QUALITY, SsrQuality.class).getValidatedValue(),
                        option(draft, DISTANCE, ReflectionDistance.class).getValidatedValue());
    }

    @SuppressWarnings("unchecked")
    private static <E extends Enum<E>> SettingsDraft.EnumOption<E> option(
            SettingsDraft draft, Identifier id, Class<E> type) {
        if (draft.getOption(id) instanceof SettingsDraft.EnumOption<?> option && option.getEnumClass() == type) {
            return (SettingsDraft.EnumOption<E>) option;
        }
        throw new IllegalArgumentException("Unexpected reflection option " + id);
    }
}
