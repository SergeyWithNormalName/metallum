package com.metallum.client.renderer.style;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.metallum.Metallum;
import com.metallum.client.material.labpbr.ThinSssConfig;

import java.util.Locale;
import java.util.Objects;

/**
 * Schema-v1 JSON codec for visual styles and user presets.
 *
 * <p>Supports {@code extends} inheritance, sparse delta serialization against a resolved parent,
 * {@code [r, g, b]} linear-float colors as well as {@code "#RRGGBB"} hex colors, fault-tolerant
 * loading of third-party packs, and backward compatibility with legacy flat preset JSONs.</p>
 */
public final class VisualStyleJsonCodec {
    public static final int SCHEMA_VERSION = 1;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Gson COMPACT_GSON = new GsonBuilder().disableHtmlEscaping().create();

    private VisualStyleJsonCodec() {
    }

    /** Unresolved parsed JSON document prior to {@code extends} inheritance resolution. */
    public record RawStyleDocument(
            String id,
            String name,
            String nameKey,
            String parentId,
            JsonObject root,
            boolean legacyFlatFormat
    ) {
        public RawStyleDocument(
                final String id,
                final String name,
                final String parentId,
                final JsonObject root,
                final boolean legacyFlatFormat
        ) {
            this(id, name, null, parentId, root, legacyFlatFormat);
        }
    }

    public static RawStyleDocument parseRaw(final String json, final String fallbackId) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("Style JSON is empty");
        }
        JsonElement parsed = JsonParser.parseString(json);
        if (!parsed.isJsonObject()) {
            throw new IllegalArgumentException("Style JSON root must be an object");
        }
        JsonObject obj = parsed.getAsJsonObject();
        int schema = readInt(obj, "schemaVersion", SCHEMA_VERSION);
        if (schema != SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported style schemaVersion: " + schema);
        }

        // Legacy flat preset compatibility (Phase 1 FilePresetRepository format)
        if (obj.has("baseStyle") && !obj.has("id")) {
            String base = readString(obj, "baseStyle", "realism").strip().toLowerCase(Locale.ROOT);
            String name = readString(obj, "name", "Custom Style").strip();
            if (name.isEmpty() || name.length() > AppearancePreset.MAX_NAME_LENGTH
                    || name.codePoints().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("Invalid style name");
            }
            JsonObject normalized = new JsonObject();
            normalized.addProperty("schemaVersion", SCHEMA_VERSION);
            String id = fallbackId != null ? fallbackId : ("custom:" + slug(name));
            normalized.addProperty("id", id);
            normalized.addProperty("name", name);
            normalized.addProperty("extends", "metallum:" + base);

            JsonObject atmo = new JsonObject();
            if (obj.has("fogStart")) atmo.add("fogDistanceStartRatio", obj.get("fogStart"));
            if (obj.has("nightCoolness")) atmo.add("nightCoolWeight", obj.get("nightCoolness"));
            if (!atmo.isEmpty()) normalized.add("atmosphere", atmo);

            JsonObject post = new JsonObject();
            if (obj.has("hdrStrength")) post.add("hdrStrength", obj.get("hdrStrength"));
            if (obj.has("bloomStrength")) post.add("bloomStrength", obj.get("bloomStrength"));
            if (obj.has("godRayIntensity")) post.add("godRayIntensity", obj.get("godRayIntensity"));
            if (obj.has("sunsetWarmth")) post.add("sunsetWarmth", obj.get("sunsetWarmth"));
            if (obj.has("thinSssStrength")) post.add("thinSssUserStrength", obj.get("thinSssStrength"));
            if (!post.isEmpty()) normalized.add("postProcess", post);

            return new RawStyleDocument(id, name, "metallum:" + base, normalized, true);
        }

        String id = readString(obj, "id", fallbackId);
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Missing style id");
        }
        String name = readString(obj, "name", id).strip();
        if (name.isEmpty() || name.length() > AppearancePreset.MAX_NAME_LENGTH
                || name.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid style name: " + name);
        }
        String nameKey = obj.has("nameKey") && !obj.get("nameKey").isJsonNull()
                ? readString(obj, "nameKey", null)
                : null;
        String parentId = obj.has("extends") && !obj.get("extends").isJsonNull()
                ? readString(obj, "extends", null)
                : null;
        return new RawStyleDocument(
                id.strip(),
                name,
                nameKey != null && !nameKey.isBlank() ? nameKey.strip() : null,
                parentId != null ? parentId.strip() : null,
                obj,
                false
        );
    }

    /**
     * Resolves a {@link RawStyleDocument} on top of a resolved parent {@link VisualStyleDefinition}.
     * In lenient mode, malformed fields log a warning and fall back to the parent's value.
     */
    public static VisualStyleDefinition resolveAgainstParent(
            final RawStyleDocument raw,
            final VisualStyleDefinition parent,
            final VisualStyleDefinition.SourceLayer layer,
            final java.nio.file.Path userPath,
            final boolean lenient
    ) {
        Objects.requireNonNull(raw, "raw");
        Objects.requireNonNull(parent, "parent");
        JsonObject root = raw.root();

        CelestialLightingProfile baseCel = parent.profile().celestialLighting();
        JsonObject celObj = optObject(root, "celestial", raw.id(), lenient);
        LinearColor normalSun = readColor(celObj, "normalSunColor", baseCel.normalSunColor(), raw.id(), lenient);
        LinearColor horizonSun = readColor(celObj, "horizonSunColor", baseCel.horizonSunColor(), raw.id(), lenient);
        float sunMinAlt = readFloat(celObj, "sunTransitionMinAltitude", baseCel.sunTransitionMinAltitude(), 0.0f, 1.0f, raw.id(), lenient);
        float sunMaxAlt = readFloat(celObj, "sunTransitionMaxAltitude", baseCel.sunTransitionMaxAltitude(), 0.0f, 1.0f, raw.id(), lenient);
        if (sunMaxAlt < sunMinAlt) {
            if (!lenient) throw new IllegalArgumentException("sunTransitionMaxAltitude < sunTransitionMinAltitude");
            Metallum.LOGGER.warn("Style '{}': sunTransitionMaxAltitude < sunTransitionMinAltitude; clamping", raw.id());
            sunMaxAlt = sunMinAlt;
        }
        float sunIntensity = readFloat(celObj, "sunIntensityScale", baseCel.sunIntensityScale(), 0.0f, 10.0f, raw.id(), lenient);
        LinearColor moonColor = readColor(celObj, "moonColor", baseCel.moonColor(), raw.id(), lenient);
        float moonIntensity = readFloat(celObj, "moonIntensityScale", baseCel.moonIntensityScale(), 0.0f, 10.0f, raw.id(), lenient);
        float moonFloor = readFloat(celObj, "moonPhaseFloor", baseCel.moonPhaseFloor(), 0.0f, 1.0f, raw.id(), lenient);
        float moonResponse = readFloat(celObj, "moonPhaseResponse", baseCel.moonPhaseResponse(), 0.0f, 5.0f, raw.id(), lenient);
        LinearColor daySky = readColor(celObj, "daySkyTint", baseCel.daySkyTint(), raw.id(), lenient);
        LinearColor sunsetSky = readColor(celObj, "sunsetSkyTint", baseCel.sunsetSkyTint(), raw.id(), lenient);
        LinearColor nightSky = readColor(celObj, "nightSkyTint", baseCel.nightSkyTint(), raw.id(), lenient);
        float skyIntensity = readFloat(celObj, "skyIntensityScale", baseCel.skyIntensityScale(), 0.0f, 10.0f, raw.id(), lenient);
        LinearColor dayAmbient = readColor(celObj, "dayAmbientTint", baseCel.dayAmbientTint(), raw.id(), lenient);
        LinearColor nightAmbient = readColor(celObj, "nightAmbientTint", baseCel.nightAmbientTint(), raw.id(), lenient);
        float ambientIntensity = readFloat(celObj, "ambientIntensityScale", baseCel.ambientIntensityScale(), 0.0f, 10.0f, raw.id(), lenient);
        float sunPathRotation = readFloat(celObj, "sunPathRotation", baseCel.sunPathRotation(),
                CelestialLightingProfile.MIN_SUN_PATH_ROTATION, CelestialLightingProfile.MAX_SUN_PATH_ROTATION, raw.id(), lenient);
        CelestialLightingProfile celestial = new CelestialLightingProfile(
                normalSun, horizonSun, sunMinAlt, sunMaxAlt, sunIntensity,
                moonColor, moonIntensity, moonFloor, moonResponse,
                daySky, sunsetSky, nightSky, skyIntensity,
                dayAmbient, nightAmbient, ambientIntensity, sunPathRotation
        );

        AtmosphereProfile baseAtmo = parent.profile().atmosphere();
        JsonObject atmoObj = optObject(root, "atmosphere", raw.id(), lenient);
        float fogStart = readFloat(atmoObj, "fogDistanceStartRatio", baseAtmo.fogDistanceStartRatio(), 0.01f, 1.0f, raw.id(), lenient);
        float sunsetWeight = readFloat(atmoObj, "sunsetAtmosphereWeight", baseAtmo.sunsetAtmosphereWeight(), 0.0f, 1.0f, raw.id(), lenient);
        float nightCool = readFloat(atmoObj, "nightCoolWeight", baseAtmo.nightCoolWeight(), 0.0f, 1.0f, raw.id(), lenient);
        float rainDist = readFloat(atmoObj, "rainDistanceScale", baseAtmo.rainDistanceScale(), 0.0f, 1.0f, raw.id(), lenient);
        float thunderDist = readFloat(atmoObj, "thunderDistanceScale", baseAtmo.thunderDistanceScale(), 0.0f, 1.0f, raw.id(), lenient);
        float weatherDark = readFloat(atmoObj, "weatherDarkeningScale", baseAtmo.weatherDarkeningScale(), 0.0f, 1.0f, raw.id(), lenient);
        float dayAtmoWeight = readFloat(atmoObj, "dayAtmosphereWeight", baseAtmo.dayAtmosphereWeight(), 0.0f, 1.0f, raw.id(), lenient);
        LinearColor dayAtmoTint = readColor(atmoObj, "dayAtmosphereTint", baseAtmo.dayAtmosphereTint(), raw.id(), lenient);
        AtmosphereProfile atmosphere = new AtmosphereProfile(
                fogStart, sunsetWeight, nightCool, rainDist, thunderDist, weatherDark, dayAtmoWeight, dayAtmoTint,
                readFloat(atmoObj, "mistDensity", baseAtmo.mistDensity(), 0.0f, 1.0f, raw.id(), lenient)
        );

        CloudStyleProfile baseClouds = parent.profile().clouds();
        JsonObject cloudsObj = optObject(root, "clouds", raw.id(), lenient);
        CloudStyleProfile clouds = new CloudStyleProfile(
                readFloat(cloudsObj, "thickness", baseClouds.thickness(), 0.0f, 1.0f, raw.id(), lenient),
                readFloat(cloudsObj, "softness", baseClouds.softness(), 0.0f, 1.0f, raw.id(), lenient),
                readFloat(cloudsObj, "rim", baseClouds.rim(), 0.0f, 1.0f, raw.id(), lenient)
        );

        WaterStyleProfile baseWater = parent.profile().water();
        JsonObject waterObj = optObject(root, "water", raw.id(), lenient);
        boolean enhanced = readBoolean(waterObj, "enhanced", baseWater.enhanced(), raw.id(), lenient);
        boolean preservesPre = readBoolean(waterObj, "preservesPreReflectionAppearance",
                baseWater.preservesPreReflectionAppearance(), raw.id(), lenient);
        float waveStrength = readFloat(waterObj, "waveStrength", baseWater.waveStrength(), 0.0f, 1.0f, raw.id(), lenient);
        float displacementStrength = readFloat(waterObj, "displacementStrength",
                baseWater.displacementStrength(), 0.0f, 1.0f, raw.id(), lenient);
        float reflectionStrength = readFloat(waterObj, "reflectionStrength",
                baseWater.reflectionStrength(), 0.0f, 1.0f, raw.id(), lenient);
        float refractionStrength = readFloat(waterObj, "refractionStrength",
                baseWater.refractionStrength(), 0.0f, 1.0f, raw.id(), lenient);
        float reflectionBodyStrength = readFloat(waterObj, "reflectionBodyStrength",
                baseWater.reflectionBodyStrength(), 0.0f, 1.0f, raw.id(), lenient);
        float causticStrength = readFloat(waterObj, "causticStrength",
                baseWater.causticStrength(), 0.0f, 1.0f, raw.id(), lenient);
        float roughness = readFloat(waterObj, "roughness", baseWater.roughness(), 0.0f, 1.0f, raw.id(), lenient);
        float transmission = readFloat(waterObj, "transmission", baseWater.transmission(), 0.0f, 1.0f, raw.id(), lenient);
        float opticalDepth = readFloat(waterObj, "opticalDepth", baseWater.opticalDepth(), 0.0f, 16.0f, raw.id(), lenient);
        LinearColor absorption = readColor(waterObj, "absorption", baseWater.absorption(), raw.id(), lenient);
        float waveScale = readFloat(waterObj, "waveScale", baseWater.waveScale(),
                WaterStyleProfile.MIN_WAVE_SCALE, WaterStyleProfile.MAX_WAVE_SCALE, raw.id(), lenient);
        float waveSpeed = readFloat(waterObj, "waveSpeed", baseWater.waveSpeed(),
                WaterStyleProfile.MIN_WAVE_SPEED, WaterStyleProfile.MAX_WAVE_SPEED, raw.id(), lenient);
        float skyReflectionStrength = readFloat(waterObj, "skyReflectionStrength",
                baseWater.skyReflectionStrength(), 0.0f, 1.0f, raw.id(), lenient);
        WaterStyleProfile water = WaterStyleProfile.sanitized(
                enhanced, preservesPre, waveStrength, displacementStrength,
                reflectionStrength, refractionStrength, reflectionBodyStrength,
                causticStrength, roughness, transmission, opticalDepth, absorption,
                waveScale, waveSpeed, skyReflectionStrength
        );

        JsonObject lightObj = optObject(root, "lighting", raw.id(), lenient);
        JsonObject materialsObj = optObject(root, "materials", raw.id(), lenient);
        JsonObject mergedLightObj = mergePreferredObject(materialsObj, lightObj);
        float giDiffuse = readFloat(lightObj, "giDiffuseStrength",
                parent.profile().giDiffuseStrength(), 0.0f, VisualStyleProfile.MAX_EFFECT_STRENGTH, raw.id(), lenient);
        float thinSss = readFloat(lightObj, "thinSssStrength",
                parent.profile().thinSssStrength(), 0.0f, VisualStyleProfile.MAX_EFFECT_STRENGTH, raw.id(), lenient);
        LinearColor blocklightColor = readColor(lightObj, "blocklightColor",
                parent.profile().blocklightColor(), raw.id(), lenient);
        float blocklightIntensity = readFloat(lightObj, "blocklightIntensity",
                parent.profile().blocklightIntensity(), 0.0f, VisualStyleProfile.MAX_BLOCKLIGHT_INTENSITY, raw.id(), lenient);
        float giBounceSaturation = readFloat(lightObj, "giBounceSaturation",
                parent.profile().giBounceSaturation(), 0.0f, VisualStyleProfile.MAX_GI_BOUNCE_SATURATION, raw.id(), lenient);
        float emissiveStrength = readFloat(mergedLightObj, "emissiveStrength",
                parent.profile().emissiveStrength(), 0.0f, VisualStyleProfile.MAX_EMISSIVE_STRENGTH, raw.id(), lenient);
        float rainWetnessStrength = readFloat(mergedLightObj, "rainWetnessStrength",
                parent.profile().rainWetnessStrength(), 0.0f, VisualStyleProfile.MAX_RAIN_WETNESS_STRENGTH, raw.id(), lenient);
        float heatHazeStrength = readFloat(lightObj, "heatHazeStrength",
                parent.profile().heatHazeStrength(), 0.0f, 1.0f, raw.id(), lenient);
        float plantSwayStrength = readFloat(lightObj, "plantSwayStrength",
                parent.profile().plantSwayStrength(), 0.0f, VisualStyleProfile.MAX_PLANT_SWAY, raw.id(), lenient);
        float localGodRayStrength = readFloat(lightObj, "localGodRayStrength",
                parent.profile().localGodRayStrength(), 0.0f, VisualStyleProfile.MAX_LOCAL_GOD_RAY_STRENGTH, raw.id(), lenient);

        VisualStyleDefinition.PostProcess basePost = parent.postProcess();
        JsonObject postObj = optObject(root, "postProcess", raw.id(), lenient);
        JsonObject gradingAliasObj = optObject(root, "colorGrading", raw.id(), lenient);
        float hdr = readFloat(postObj, "hdrStrength", basePost.hdrStrength(), 0.0f, 2.0f, raw.id(), lenient);
        float bloom = readFloat(postObj, "bloomStrength", basePost.bloomStrength(), 0.0f, 1.0f, raw.id(), lenient);
        float rays = readFloat(postObj, "godRayIntensity", basePost.godRayIntensity(), 0.0f, 1.0f, raw.id(), lenient);
        float sunsetWarmth = readFloat(postObj, "sunsetWarmth", basePost.sunsetWarmth(), 0.0f, 1.0f, raw.id(), lenient);
        float thinSssUser = readFloat(postObj, "thinSssUserStrength",
                basePost.thinSssUserStrength(), 0.0f, ThinSssConfig.MAX_STRENGTH, raw.id(), lenient);

        ColorGradingProfile baseCg = basePost.colorGrading();
        JsonObject cgObj = mergePreferredObject(gradingAliasObj, postObj);
        String rawTonemap = readStringLenient(cgObj, "tonemapOperator", baseCg.tonemapOperator().serializedName(), raw.id(), lenient);
        TonemapOperator tonemapOp = TonemapOperator.tryParse(rawTonemap).orElseGet(() -> {
            if (!lenient) {
                throw new IllegalArgumentException("Unknown tonemapOperator: " + rawTonemap);
            }
            Metallum.LOGGER.warn("Style '{}': unknown tonemapOperator '{}'; using parent default", raw.id(), rawTonemap);
            return baseCg.tonemapOperator();
        });
        float exposureEv = readFloat(cgObj, "exposureEv", baseCg.exposureEv(),
                ColorGradingProfile.MIN_EXPOSURE_EV, ColorGradingProfile.MAX_EXPOSURE_EV, raw.id(), lenient);
        boolean autoExp = readBoolean(cgObj, "autoExposureEnabled", baseCg.autoExposureEnabled(), raw.id(), lenient);
        float autoMin = readFloat(cgObj, "autoExposureMinEv", baseCg.autoExposureMinEv(),
                ColorGradingProfile.MIN_AUTO_MIN_EV, ColorGradingProfile.MAX_AUTO_MIN_EV, raw.id(), lenient);
        float autoMax = readFloat(cgObj, "autoExposureMaxEv", baseCg.autoExposureMaxEv(),
                ColorGradingProfile.MIN_AUTO_MAX_EV, ColorGradingProfile.MAX_AUTO_MAX_EV, raw.id(), lenient);
        if (autoMax < autoMin) {
            if (!lenient) throw new IllegalArgumentException("autoExposureMaxEv < autoExposureMinEv");
            Metallum.LOGGER.warn("Style '{}': autoExposureMaxEv < autoExposureMinEv; clamping", raw.id());
            autoMax = autoMin;
        }
        float autoSpeed = readFloat(cgObj, "autoExposureSpeed", baseCg.autoExposureSpeed(),
                ColorGradingProfile.MIN_AUTO_SPEED, ColorGradingProfile.MAX_AUTO_SPEED, raw.id(), lenient);
        float contrast = readFloat(cgObj, "contrast", baseCg.contrast(),
                ColorGradingProfile.MIN_CONTRAST, ColorGradingProfile.MAX_CONTRAST, raw.id(), lenient);
        float saturation = readFloat(cgObj, "saturation", baseCg.saturation(),
                ColorGradingProfile.MIN_SATURATION, ColorGradingProfile.MAX_SATURATION, raw.id(), lenient);
        float vibrance = readFloat(cgObj, "vibrance", baseCg.vibrance(),
                ColorGradingProfile.MIN_VIBRANCE, ColorGradingProfile.MAX_VIBRANCE, raw.id(), lenient);
        float wbTemp = readFloat(cgObj, "whiteBalanceTemp", baseCg.whiteBalanceTemp(),
                ColorGradingProfile.MIN_WHITE_BALANCE, ColorGradingProfile.MAX_WHITE_BALANCE, raw.id(), lenient);
        float wbTint = readFloat(cgObj, "whiteBalanceTint", baseCg.whiteBalanceTint(),
                ColorGradingProfile.MIN_WHITE_BALANCE, ColorGradingProfile.MAX_WHITE_BALANCE, raw.id(), lenient);
        float vignette = readFloat(cgObj, "vignetteStrength", baseCg.vignetteStrength(), 0.0f, 1.0f, raw.id(), lenient);
        String lutId = readStringLenient(cgObj, "lutId", baseCg.lutId(), raw.id(), lenient);
        float lutStrength = readFloat(cgObj, "lutStrength", baseCg.lutStrength(), 0.0f, 1.0f, raw.id(), lenient);
        ColorGradingProfile colorGrading = new ColorGradingProfile(
                tonemapOp, exposureEv, autoExp, autoMin, autoMax, autoSpeed,
                contrast, saturation, vibrance, wbTemp, wbTint, vignette, lutId, lutStrength
        );

        StyleContextOverrides overrides = readOverrides(root, parent.overrides(), raw.id(), lenient);

        return new VisualStyleDefinition(
                raw.id(),
                raw.name(),
                raw.nameKey(),
                raw.parentId(),
                layer,
                new VisualStyleProfile(
                        celestial, atmosphere, water, giDiffuse, thinSss,
                        blocklightColor, blocklightIntensity, giBounceSaturation,
                        emissiveStrength, rainWetnessStrength, clouds, localGodRayStrength, plantSwayStrength, heatHazeStrength
                ),
                new VisualStyleDefinition.PostProcess(hdr, bloom, rays, sunsetWarmth, thinSssUser, colorGrading),
                userPath,
                overrides
        );
    }

    /**
     * Serializes a style definition as a pretty-printed sparse JSON delta against {@code parent} (if present).
     * When {@code parent} is null, writes the complete standalone JSON.
     */
    public static String toJson(
            final VisualStyleDefinition definition,
            final VisualStyleDefinition parent
    ) {
        return GSON.toJson(toJsonObject(definition, parent));
    }

    /**
     * Serializes a style definition as compact single-line JSON for share codes.
     */
    public static String toCompactJson(
            final VisualStyleDefinition definition,
            final VisualStyleDefinition parent
    ) {
        return COMPACT_GSON.toJson(toJsonObject(definition, parent));
    }

    private static JsonObject toJsonObject(
            final VisualStyleDefinition definition,
            final VisualStyleDefinition parent
    ) {
        Objects.requireNonNull(definition, "definition");
        VisualStyleDefinition deltaParent = (parent != null && !parent.id().equals(definition.id()))
                ? parent
                : null;
        JsonObject root = new JsonObject();
        root.addProperty("schemaVersion", SCHEMA_VERSION);
        root.addProperty("id", definition.id());
        root.addProperty("name", definition.name());
        if (definition.nameKey() != null) {
            root.addProperty("nameKey", definition.nameKey());
        }
        String extendsId = deltaParent != null ? deltaParent.id() : definition.parentId();
        if (extendsId != null && !extendsId.equals(definition.id())) {
            root.addProperty("extends", extendsId);
        }

        CelestialLightingProfile cel = definition.profile().celestialLighting();
        CelestialLightingProfile pCel = deltaParent != null ? deltaParent.profile().celestialLighting() : null;
        JsonObject celObj = new JsonObject();
        putColorDelta(celObj, "normalSunColor", cel.normalSunColor(), pCel == null ? null : pCel.normalSunColor());
        putColorDelta(celObj, "horizonSunColor", cel.horizonSunColor(), pCel == null ? null : pCel.horizonSunColor());
        putFloatDelta(celObj, "sunTransitionMinAltitude", cel.sunTransitionMinAltitude(), pCel == null ? null : pCel.sunTransitionMinAltitude());
        putFloatDelta(celObj, "sunTransitionMaxAltitude", cel.sunTransitionMaxAltitude(), pCel == null ? null : pCel.sunTransitionMaxAltitude());
        putFloatDelta(celObj, "sunIntensityScale", cel.sunIntensityScale(), pCel == null ? null : pCel.sunIntensityScale());
        putColorDelta(celObj, "moonColor", cel.moonColor(), pCel == null ? null : pCel.moonColor());
        putFloatDelta(celObj, "moonIntensityScale", cel.moonIntensityScale(), pCel == null ? null : pCel.moonIntensityScale());
        putFloatDelta(celObj, "moonPhaseFloor", cel.moonPhaseFloor(), pCel == null ? null : pCel.moonPhaseFloor());
        putFloatDelta(celObj, "moonPhaseResponse", cel.moonPhaseResponse(), pCel == null ? null : pCel.moonPhaseResponse());
        putColorDelta(celObj, "daySkyTint", cel.daySkyTint(), pCel == null ? null : pCel.daySkyTint());
        putColorDelta(celObj, "sunsetSkyTint", cel.sunsetSkyTint(), pCel == null ? null : pCel.sunsetSkyTint());
        putColorDelta(celObj, "nightSkyTint", cel.nightSkyTint(), pCel == null ? null : pCel.nightSkyTint());
        putFloatDelta(celObj, "skyIntensityScale", cel.skyIntensityScale(), pCel == null ? null : pCel.skyIntensityScale());
        putColorDelta(celObj, "dayAmbientTint", cel.dayAmbientTint(), pCel == null ? null : pCel.dayAmbientTint());
        putColorDelta(celObj, "nightAmbientTint", cel.nightAmbientTint(), pCel == null ? null : pCel.nightAmbientTint());
        putFloatDelta(celObj, "ambientIntensityScale", cel.ambientIntensityScale(), pCel == null ? null : pCel.ambientIntensityScale());
        putFloatDelta(celObj, "sunPathRotation", cel.sunPathRotation(), pCel == null ? null : pCel.sunPathRotation());
        if (!celObj.isEmpty()) {
            root.add("celestial", celObj);
        }

        AtmosphereProfile atmo = definition.profile().atmosphere();
        AtmosphereProfile pAtmo = deltaParent != null ? deltaParent.profile().atmosphere() : null;
        JsonObject atmoObj = new JsonObject();
        putFloatDelta(atmoObj, "fogDistanceStartRatio", atmo.fogDistanceStartRatio(), pAtmo == null ? null : pAtmo.fogDistanceStartRatio());
        putFloatDelta(atmoObj, "sunsetAtmosphereWeight", atmo.sunsetAtmosphereWeight(), pAtmo == null ? null : pAtmo.sunsetAtmosphereWeight());
        putFloatDelta(atmoObj, "nightCoolWeight", atmo.nightCoolWeight(), pAtmo == null ? null : pAtmo.nightCoolWeight());
        putFloatDelta(atmoObj, "rainDistanceScale", atmo.rainDistanceScale(), pAtmo == null ? null : pAtmo.rainDistanceScale());
        putFloatDelta(atmoObj, "thunderDistanceScale", atmo.thunderDistanceScale(), pAtmo == null ? null : pAtmo.thunderDistanceScale());
        putFloatDelta(atmoObj, "weatherDarkeningScale", atmo.weatherDarkeningScale(), pAtmo == null ? null : pAtmo.weatherDarkeningScale());
        putFloatDelta(atmoObj, "dayAtmosphereWeight", atmo.dayAtmosphereWeight(), pAtmo == null ? null : pAtmo.dayAtmosphereWeight());
        putFloatDelta(atmoObj, "mistDensity", atmo.mistDensity(), pAtmo == null ? null : pAtmo.mistDensity());
        putColorDelta(atmoObj, "dayAtmosphereTint", atmo.dayAtmosphereTint(), pAtmo == null ? null : pAtmo.dayAtmosphereTint());
        if (!atmoObj.isEmpty()) {
            root.add("atmosphere", atmoObj);
        }

        CloudStyleProfile clouds = definition.profile().clouds();
        CloudStyleProfile pClouds = deltaParent != null ? deltaParent.profile().clouds() : null;
        JsonObject cloudsObj = new JsonObject();
        putFloatDelta(cloudsObj, "thickness", clouds.thickness(), pClouds == null ? null : pClouds.thickness());
        putFloatDelta(cloudsObj, "softness", clouds.softness(), pClouds == null ? null : pClouds.softness());
        putFloatDelta(cloudsObj, "rim", clouds.rim(), pClouds == null ? null : pClouds.rim());
        if (!cloudsObj.isEmpty()) {
            root.add("clouds", cloudsObj);
        }

        WaterStyleProfile water = definition.profile().water();
        WaterStyleProfile pWater = deltaParent != null ? deltaParent.profile().water() : null;
        JsonObject waterObj = new JsonObject();
        putBoolDelta(waterObj, "enhanced", water.enhanced(), pWater == null ? null : pWater.enhanced());
        putBoolDelta(waterObj, "preservesPreReflectionAppearance", water.preservesPreReflectionAppearance(),
                pWater == null ? null : pWater.preservesPreReflectionAppearance());
        putFloatDelta(waterObj, "waveStrength", water.waveStrength(), pWater == null ? null : pWater.waveStrength());
        putFloatDelta(waterObj, "displacementStrength", water.displacementStrength(), pWater == null ? null : pWater.displacementStrength());
        putFloatDelta(waterObj, "reflectionStrength", water.reflectionStrength(), pWater == null ? null : pWater.reflectionStrength());
        putFloatDelta(waterObj, "refractionStrength", water.refractionStrength(), pWater == null ? null : pWater.refractionStrength());
        putFloatDelta(waterObj, "reflectionBodyStrength", water.reflectionBodyStrength(), pWater == null ? null : pWater.reflectionBodyStrength());
        putFloatDelta(waterObj, "causticStrength", water.causticStrength(), pWater == null ? null : pWater.causticStrength());
        putFloatDelta(waterObj, "roughness", water.roughness(), pWater == null ? null : pWater.roughness());
        putFloatDelta(waterObj, "transmission", water.transmission(), pWater == null ? null : pWater.transmission());
        putFloatDelta(waterObj, "opticalDepth", water.opticalDepth(), pWater == null ? null : pWater.opticalDepth());
        putColorDelta(waterObj, "absorption", water.absorption(), pWater == null ? null : pWater.absorption());
        putFloatDelta(waterObj, "waveScale", water.waveScale(), pWater == null ? null : pWater.waveScale());
        putFloatDelta(waterObj, "waveSpeed", water.waveSpeed(), pWater == null ? null : pWater.waveSpeed());
        putFloatDelta(waterObj, "skyReflectionStrength", water.skyReflectionStrength(),
                pWater == null ? null : pWater.skyReflectionStrength());
        if (!waterObj.isEmpty()) {
            root.add("water", waterObj);
        }

        JsonObject lightObj = new JsonObject();
        VisualStyleProfile prof = definition.profile();
        VisualStyleProfile pProf = deltaParent == null ? null : deltaParent.profile();
        putFloatDelta(lightObj, "giDiffuseStrength", prof.giDiffuseStrength(), pProf == null ? null : pProf.giDiffuseStrength());
        putFloatDelta(lightObj, "thinSssStrength", prof.thinSssStrength(), pProf == null ? null : pProf.thinSssStrength());
        putColorDelta(lightObj, "blocklightColor", prof.blocklightColor(), pProf == null ? null : pProf.blocklightColor());
        putFloatDelta(lightObj, "blocklightIntensity", prof.blocklightIntensity(), pProf == null ? null : pProf.blocklightIntensity());
        putFloatDelta(lightObj, "giBounceSaturation", prof.giBounceSaturation(), pProf == null ? null : pProf.giBounceSaturation());
        putFloatDelta(lightObj, "emissiveStrength", prof.emissiveStrength(), pProf == null ? null : pProf.emissiveStrength());
        putFloatDelta(lightObj, "rainWetnessStrength", prof.rainWetnessStrength(), pProf == null ? null : pProf.rainWetnessStrength());
        putFloatDelta(lightObj, "heatHazeStrength", prof.heatHazeStrength(), pProf == null ? null : pProf.heatHazeStrength());
        putFloatDelta(lightObj, "plantSwayStrength", prof.plantSwayStrength(), pProf == null ? null : pProf.plantSwayStrength());
        putFloatDelta(lightObj, "localGodRayStrength", prof.localGodRayStrength(), pProf == null ? null : pProf.localGodRayStrength());
        if (!lightObj.isEmpty()) {
            root.add("lighting", lightObj);
        }

        VisualStyleDefinition.PostProcess post = definition.postProcess();
        VisualStyleDefinition.PostProcess pPost = deltaParent != null ? deltaParent.postProcess() : null;
        JsonObject postObj = new JsonObject();
        putFloatDelta(postObj, "hdrStrength", post.hdrStrength(), pPost == null ? null : pPost.hdrStrength());
        putFloatDelta(postObj, "bloomStrength", post.bloomStrength(), pPost == null ? null : pPost.bloomStrength());
        putFloatDelta(postObj, "godRayIntensity", post.godRayIntensity(), pPost == null ? null : pPost.godRayIntensity());
        putFloatDelta(postObj, "sunsetWarmth", post.sunsetWarmth(), pPost == null ? null : pPost.sunsetWarmth());
        putFloatDelta(postObj, "thinSssUserStrength", post.thinSssUserStrength(), pPost == null ? null : pPost.thinSssUserStrength());

        ColorGradingProfile cg = post.colorGrading();
        ColorGradingProfile pCg = pPost != null ? pPost.colorGrading() : null;
        putStringDelta(postObj, "tonemapOperator", cg.tonemapOperator().serializedName(),
                pCg == null ? null : pCg.tonemapOperator().serializedName());
        putFloatDelta(postObj, "exposureEv", cg.exposureEv(), pCg == null ? null : pCg.exposureEv());
        putBoolDelta(postObj, "autoExposureEnabled", cg.autoExposureEnabled(), pCg == null ? null : pCg.autoExposureEnabled());
        putFloatDelta(postObj, "autoExposureMinEv", cg.autoExposureMinEv(), pCg == null ? null : pCg.autoExposureMinEv());
        putFloatDelta(postObj, "autoExposureMaxEv", cg.autoExposureMaxEv(), pCg == null ? null : pCg.autoExposureMaxEv());
        putFloatDelta(postObj, "autoExposureSpeed", cg.autoExposureSpeed(), pCg == null ? null : pCg.autoExposureSpeed());
        putFloatDelta(postObj, "contrast", cg.contrast(), pCg == null ? null : pCg.contrast());
        putFloatDelta(postObj, "saturation", cg.saturation(), pCg == null ? null : pCg.saturation());
        putFloatDelta(postObj, "vibrance", cg.vibrance(), pCg == null ? null : pCg.vibrance());
        putFloatDelta(postObj, "whiteBalanceTemp", cg.whiteBalanceTemp(), pCg == null ? null : pCg.whiteBalanceTemp());
        putFloatDelta(postObj, "whiteBalanceTint", cg.whiteBalanceTint(), pCg == null ? null : pCg.whiteBalanceTint());
        putFloatDelta(postObj, "vignetteStrength", cg.vignetteStrength(), pCg == null ? null : pCg.vignetteStrength());
        putStringDelta(postObj, "lutId", cg.lutId(), pCg == null ? null : pCg.lutId());
        putFloatDelta(postObj, "lutStrength", cg.lutStrength(), pCg == null ? null : pCg.lutStrength());
        if (!postObj.isEmpty()) {
            root.add("postProcess", postObj);
        }

        JsonObject overridesObj = writeOverridesDelta(
                definition.overrides(),
                deltaParent != null ? deltaParent.overrides() : null
        );
        if (!overridesObj.isEmpty()) {
            root.add("overrides", overridesObj);
        }

        return root;
    }

    private static StyleContextOverrides readOverrides(
            final JsonObject root,
            final StyleContextOverrides parentOverrides,
            final String styleId,
            final boolean lenient
    ) {
        JsonObject overridesObj = optObject(root, "overrides", styleId, lenient);
        StyleContextOverrides base = parentOverrides == null ? StyleContextOverrides.EMPTY : parentOverrides;
        if (overridesObj == null || overridesObj.isEmpty()) {
            return base;
        }
        java.util.EnumMap<StyleContext, ContextOverrideProfile> merged = new java.util.EnumMap<>(StyleContext.class);
        for (StyleContext ctx : StyleContext.values()) {
            ContextOverrideProfile inherited = base.get(ctx);
            JsonObject ctxObj = optObject(overridesObj, ctx.serializedName(), styleId, lenient);
            if (ctxObj == null) {
                if (inherited != null && !inherited.isEmpty()) {
                    merged.put(ctx, inherited);
                }
                continue;
            }
            if (ctxObj.has("enabled") && !readBoolean(ctxObj, "enabled", true, styleId, lenient)) {
                continue;
            }
            ContextOverrideProfile parsed = new ContextOverrideProfile(
                    readNullableColor(ctxObj, "fogColor", inherited != null ? inherited.fogColor() : null, styleId, lenient),
                    readNullableFloat(ctxObj, "fogStartRatio", inherited != null ? inherited.fogStartRatio() : null, 0.05f, 1.0f, styleId, lenient),
                    readNullableFloat(ctxObj, "fogDensityScale", inherited != null ? inherited.fogDensityScale() : null, 0.1f, 4.0f, styleId, lenient),
                    readNullableColor(ctxObj, "ambientTint", inherited != null ? inherited.ambientTint() : null, styleId, lenient),
                    readNullableFloat(ctxObj, "ambientIntensityScale", inherited != null ? inherited.ambientIntensityScale() : null, 0.0f, 3.0f, styleId, lenient),
                    readNullableColor(ctxObj, "blocklightColor", inherited != null ? inherited.blocklightColor() : null, styleId, lenient),
                    readNullableFloat(ctxObj, "blocklightIntensity", inherited != null ? inherited.blocklightIntensity() : null, 0.0f, VisualStyleProfile.MAX_BLOCKLIGHT_INTENSITY, styleId, lenient),
                    readNullableFloat(ctxObj, "giDiffuseStrength", inherited != null ? inherited.giDiffuseStrength() : null, 0.0f, VisualStyleProfile.MAX_EFFECT_STRENGTH, styleId, lenient),
                    readNullableFloat(ctxObj, "exposureOffsetEv", inherited != null ? inherited.exposureOffsetEv() : null, ColorGradingProfile.MIN_EXPOSURE_EV, ColorGradingProfile.MAX_EXPOSURE_EV, styleId, lenient),
                    readNullableString(ctxObj, "lutId", inherited != null ? inherited.lutId() : null, styleId, lenient),
                    readNullableFloat(ctxObj, "lutStrength", inherited != null ? inherited.lutStrength() : null, 0.0f, 1.0f, styleId, lenient),
                    readNullableColor(ctxObj, "underwaterTint", inherited != null ? inherited.underwaterTint() : null, styleId, lenient),
                    readNullableColor(ctxObj, "underwaterAbsorption", inherited != null ? inherited.underwaterAbsorption() : null, styleId, lenient),
                    readNullableFloat(ctxObj, "causticStrength", inherited != null ? inherited.causticStrength() : null, 0.0f, 1.0f, styleId, lenient)
            );
            if (!parsed.isEmpty()) {
                merged.put(ctx, parsed);
            }
        }
        return StyleContextOverrides.of(merged);
    }

    private static JsonObject writeOverridesDelta(
            final StyleContextOverrides current,
            final StyleContextOverrides parent
    ) {
        JsonObject out = new JsonObject();
        StyleContextOverrides curSafe = current == null ? StyleContextOverrides.EMPTY : current;
        for (StyleContext ctx : StyleContext.values()) {
            ContextOverrideProfile curOv = curSafe.get(ctx);
            ContextOverrideProfile parOv = parent == null ? null : parent.get(ctx);
            if ((curOv == null || curOv.isEmpty()) && (parOv == null || parOv.isEmpty())) {
                continue;
            }
            if (curOv == null || curOv.isEmpty()) {
                JsonObject disabled = new JsonObject();
                disabled.addProperty("enabled", false);
                out.add(ctx.serializedName(), disabled);
                continue;
            }
            JsonObject ctxObj = new JsonObject();
            putNullableColorDelta(ctxObj, "fogColor", curOv.fogColor(), parOv == null ? null : parOv.fogColor());
            putNullableFloatDelta(ctxObj, "fogStartRatio", curOv.fogStartRatio(), parOv == null ? null : parOv.fogStartRatio());
            putNullableFloatDelta(ctxObj, "fogDensityScale", curOv.fogDensityScale(), parOv == null ? null : parOv.fogDensityScale());
            putNullableColorDelta(ctxObj, "ambientTint", curOv.ambientTint(), parOv == null ? null : parOv.ambientTint());
            putNullableFloatDelta(ctxObj, "ambientIntensityScale", curOv.ambientIntensityScale(), parOv == null ? null : parOv.ambientIntensityScale());
            putNullableColorDelta(ctxObj, "blocklightColor", curOv.blocklightColor(), parOv == null ? null : parOv.blocklightColor());
            putNullableFloatDelta(ctxObj, "blocklightIntensity", curOv.blocklightIntensity(), parOv == null ? null : parOv.blocklightIntensity());
            putNullableFloatDelta(ctxObj, "giDiffuseStrength", curOv.giDiffuseStrength(), parOv == null ? null : parOv.giDiffuseStrength());
            putNullableFloatDelta(ctxObj, "exposureOffsetEv", curOv.exposureOffsetEv(), parOv == null ? null : parOv.exposureOffsetEv());
            putNullableStringDelta(ctxObj, "lutId", curOv.lutId(), parOv == null ? null : parOv.lutId());
            putNullableFloatDelta(ctxObj, "lutStrength", curOv.lutStrength(), parOv == null ? null : parOv.lutStrength());
            if (ctx.supportsUnderwaterFields()) {
                putNullableColorDelta(ctxObj, "underwaterTint", curOv.underwaterTint(), parOv == null ? null : parOv.underwaterTint());
                putNullableColorDelta(ctxObj, "underwaterAbsorption", curOv.underwaterAbsorption(), parOv == null ? null : parOv.underwaterAbsorption());
                putNullableFloatDelta(ctxObj, "causticStrength", curOv.causticStrength(), parOv == null ? null : parOv.causticStrength());
            }
            if (!ctxObj.isEmpty()) {
                out.add(ctx.serializedName(), ctxObj);
            }
        }
        return out;
    }

    private static LinearColor readNullableColor(
            final JsonObject obj, final String key, final LinearColor fallback, final String styleId, final boolean lenient
    ) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        return readColor(obj, key, fallback != null ? fallback : LinearColor.WHITE, styleId, lenient);
    }

    private static Float readNullableFloat(
            final JsonObject obj, final String key, final Float fallback,
            final float min, final float max, final String styleId, final boolean lenient
    ) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        return readFloat(obj, key, fallback != null ? fallback : min, min, max, styleId, lenient);
    }

    private static String readNullableString(
            final JsonObject obj, final String key, final String fallback, final String styleId, final boolean lenient
    ) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        return readStringLenient(obj, key, fallback, styleId, lenient);
    }

    private static void putNullableColorDelta(
            final JsonObject obj, final String key, final LinearColor val, final LinearColor parentVal
    ) {
        if (val != null && !ContextOverrideProfile.nullableColorEquals(val, parentVal)) {
            JsonArray arr = new JsonArray(3);
            arr.add(val.red());
            arr.add(val.green());
            arr.add(val.blue());
            obj.add(key, arr);
        }
    }

    private static void putNullableFloatDelta(
            final JsonObject obj, final String key, final Float val, final Float parentVal
    ) {
        if (val != null && !ContextOverrideProfile.nullableFloatEquals(val, parentVal)) {
            obj.addProperty(key, val);
        }
    }

    private static void putNullableStringDelta(
            final JsonObject obj, final String key, final String val, final String parentVal
    ) {
        if (val != null && !Objects.equals(val, parentVal)) {
            obj.addProperty(key, val);
        }
    }

    private static void putFloatDelta(final JsonObject obj, final String key, final float val, final Float parentVal) {
        if (parentVal == null || Math.abs(val - parentVal) > 1.0e-5f) {
            obj.addProperty(key, val);
        }
    }

    private static void putBoolDelta(final JsonObject obj, final String key, final boolean val, final Boolean parentVal) {
        if (parentVal == null || val != parentVal) {
            obj.addProperty(key, val);
        }
    }

    private static void putStringDelta(final JsonObject obj, final String key, final String val, final String parentVal) {
        if (parentVal == null || !Objects.equals(val, parentVal)) {
            obj.addProperty(key, val);
        }
    }

    private static JsonObject mergePreferredObject(final JsonObject base, final JsonObject override) {
        if (base == null) return override;
        if (override == null) return base;
        JsonObject merged = new JsonObject();
        for (var entry : base.entrySet()) {
            merged.add(entry.getKey(), entry.getValue());
        }
        for (var entry : override.entrySet()) {
            merged.add(entry.getKey(), entry.getValue());
        }
        return merged;
    }

    private static String readStringLenient(final JsonObject obj, final String key, final String fallback,
                                            final String styleId, final boolean lenient) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            if (!lenient) throw new IllegalArgumentException("Expected string for " + key);
            Metallum.LOGGER.warn("Style '{}': expected string '{}'; using parent default", styleId, key);
            return fallback;
        }
        return el.getAsString();
    }

    private static void putColorDelta(final JsonObject obj, final String key, final LinearColor val, final LinearColor parentVal) {
        if (parentVal == null || !colorEquals(val, parentVal)) {
            JsonArray arr = new JsonArray(3);
            arr.add(val.red());
            arr.add(val.green());
            arr.add(val.blue());
            obj.add(key, arr);
        }
    }

    private static boolean colorEquals(final LinearColor a, final LinearColor b) {
        return Math.abs(a.red() - b.red()) <= 1.0e-5f
                && Math.abs(a.green() - b.green()) <= 1.0e-5f
                && Math.abs(a.blue() - b.blue()) <= 1.0e-5f;
    }

    private static JsonObject optObject(final JsonObject root, final String key, final String styleId, final boolean lenient) {
        if (!root.has(key) || root.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = root.get(key);
        if (!el.isJsonObject()) {
            if (!lenient) throw new IllegalArgumentException("Expected object for " + key);
            Metallum.LOGGER.warn("Style '{}': field '{}' is not an object; ignoring", styleId, key);
            return null;
        }
        return el.getAsJsonObject();
    }

    private static int readInt(final JsonObject obj, final String key, final int fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("Expected integer for " + key);
        }
        return el.getAsInt();
    }

    private static String readString(final JsonObject obj, final String key, final String fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Expected string for " + key);
        }
        return el.getAsString();
    }

    private static boolean readBoolean(final JsonObject obj, final String key, final boolean fallback,
                                       final String styleId, final boolean lenient) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
            if (!lenient) throw new IllegalArgumentException("Expected boolean for " + key);
            Metallum.LOGGER.warn("Style '{}': invalid boolean '{}'; using parent default", styleId, key);
            return fallback;
        }
        return el.getAsBoolean();
    }

    private static float readFloat(final JsonObject obj, final String key, final float fallback,
                                   final float min, final float max, final String styleId, final boolean lenient) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            if (!lenient) throw new IllegalArgumentException("Expected number for " + key);
            Metallum.LOGGER.warn("Style '{}': non-numeric '{}'; using parent default", styleId, key);
            return fallback;
        }
        float val;
        try {
            val = el.getAsFloat();
        } catch (RuntimeException ex) {
            if (!lenient) throw new IllegalArgumentException("Invalid float for " + key, ex);
            Metallum.LOGGER.warn("Style '{}': unparseable '{}'; using parent default", styleId, key);
            return fallback;
        }
        if (!Float.isFinite(val) || val < min || val > max) {
            if (!lenient) throw new IllegalArgumentException(key + " out of range [" + min + ", " + max + "]: " + val);
            Metallum.LOGGER.warn("Style '{}': '{}'={} outside [{}, {}]; using parent default",
                    styleId, key, val, min, max);
            return fallback;
        }
        return val;
    }

    private static LinearColor readColor(final JsonObject obj, final String key, final LinearColor fallback,
                                         final String styleId, final boolean lenient) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        JsonElement el = obj.get(key);
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            String rawHex = el.getAsString().strip();
            String hex = rawHex.startsWith("#") ? rawHex.substring(1) : rawHex;
            if (hex.length() == 6) {
                try {
                    int rgb = Integer.parseInt(hex, 16);
                    return LinearColor.fromSrgb(((rgb >> 16) & 0xFF) / 255.0f,
                            ((rgb >> 8) & 0xFF) / 255.0f, (rgb & 0xFF) / 255.0f);
                } catch (NumberFormatException ignored) {
                }
            }
            if (!lenient) throw new IllegalArgumentException("Invalid hex color for " + key + ": " + rawHex);
            Metallum.LOGGER.warn("Style '{}': invalid hex color '{}'; using parent default", styleId, key);
            return fallback;
        }
        if (el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            if (arr.size() == 3) {
                try {
                    float r = arr.get(0).getAsFloat();
                    float g = arr.get(1).getAsFloat();
                    float b = arr.get(2).getAsFloat();
                    if (Float.isFinite(r) && Float.isFinite(g) && Float.isFinite(b)
                            && r >= 0.0f && g >= 0.0f && b >= 0.0f) {
                        return new LinearColor(r, g, b);
                    }
                } catch (RuntimeException ignored) {
                }
            }
        }
        if (!lenient) throw new IllegalArgumentException("Invalid color for " + key);
        Metallum.LOGGER.warn("Style '{}': invalid color '{}'; using parent default", styleId, key);
        return fallback;
    }

    public static String slug(final String name) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char ch = Character.toLowerCase(name.charAt(i));
            if ((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')) {
                sb.append(ch);
            } else if ((ch == ' ' || ch == '-' || ch == '_') && !sb.isEmpty() && sb.charAt(sb.length() - 1) != '-') {
                sb.append('-');
            }
        }
        while (!sb.isEmpty() && sb.charAt(sb.length() - 1) == '-') {
            sb.setLength(sb.length() - 1);
        }
        return sb.isEmpty() ? "custom-style" : sb.toString();
    }
}
