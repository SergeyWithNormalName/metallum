package com.metallum.client.metal.render;

import com.metallum.Metallum;
import com.metallum.client.gi.receiver.GiReceiverRuntime;
import com.metallum.client.gi.receiver.GiReceiverShaderPatcher;
import com.metallum.client.gi.live.GiLiveReceiverShaderPatcher;
import com.metallum.client.gi.live.GiLiveRuntime;
import com.metallum.client.hdr.HdrSceneState;
import com.metallum.client.hdr.HdrSemanticState;
import com.metallum.client.hdr.HdrShaderFlavor;
import com.metallum.client.hdr.LightmapHdrShaderPatcher;
import com.metallum.client.hdr.MetallumMaterialShaderPatcher;
import com.metallum.client.hdr.SceneLinearShaderPatcher;
import com.metallum.client.hdr.SodiumHdrShaderPatcher;
import com.metallum.client.hdr.VanillaHdrShaderPatcher;
import com.metallum.client.lighting.TerrainEnvironmentSpecialization;
import com.metallum.client.lighting.shader.AdvancedDirectLightingShaderPatcher;
import com.metallum.client.lighting.shader.SparseSolidEraseShaderPatcher;
import com.metallum.client.lighting.shader.ReflectionSourceSpecialization;
import com.metallum.client.lighting.shader.SunShadowSpecialization;
import com.metallum.client.lighting.shader.L8ReactiveShaderPatcher;
import com.metallum.client.lighting.shader.L6TemporalShaderPatcher;
import com.metallum.client.lighting.shader.SunShadowShaderPatcher;
import com.metallum.client.renderer.LightingModel;
import com.metallum.client.renderer.SunShadowLayout;
import com.mojang.blaze3d.shaders.ShaderType;

/** Ordered shader transformations for a device cache key. No device or pipeline ownership. */
final class ShaderFlavorSource {
    private ShaderFlavorSource() {}

    static String prepare(final MetalDevice.ShaderCompilationKey key, final String original) {
        if (key.flavor() == HdrShaderFlavor.SUN_SHADOW) {
            SunShadowShaderPatcher.Result shadow = SunShadowShaderPatcher.patch(
                    key.id().getNamespace(),
                    key.id().getPath(),
                    key.type() == ShaderType.VERTEX
                            ? MetallumMaterialShaderPatcher.Stage.VERTEX
                            : MetallumMaterialShaderPatcher.Stage.FRAGMENT,
                    original
            );
            if (!shadow.success()) {
                throw new IllegalStateException(
                        "Failed to prepare L4 shadow shader " + key.id() + ": "
                                + shadow.failureReason()
                );
            }
            return shadow.source();
        }
        if (key.flavor() == HdrShaderFlavor.METALLUM
                || key.flavor() == HdrShaderFlavor.METALLUM_ADVANCED
                || key.flavor() == HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL
                || key.flavor() == HdrShaderFlavor.METALLUM_ADVANCED_ZERO_SKY
                || key.flavor() == HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY
                || key.flavor() == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE
                || key.flavor() == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY) {
            MetallumMaterialShaderPatcher.Result material = MetallumMaterialShaderPatcher.patch(
                    key.id().getNamespace(),
                    key.id().getPath(),
                    key.type() == ShaderType.VERTEX
                            ? MetallumMaterialShaderPatcher.Stage.VERTEX
                            : MetallumMaterialShaderPatcher.Stage.FRAGMENT,
                    original
            );
            if (!material.success()) {
                throw new IllegalStateException(
                        "Failed to prepare METALLUM material shader " + key.id() + ": "
                                + material.failureReason()
                );
            }
            if (key.flavor() == HdrShaderFlavor.METALLUM) {
                // The compact G5/L8 carrier lives only in position bits ignored by Sodium's
                // standard deinterleave path. Base Metallum therefore needs no decode/restore
                // shim and remains byte-for-byte on its established shader path.
                return material.source();
            }
            TerrainEnvironmentSpecialization specialization =
                    (key.flavor() == HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY
                            || key.flavor() == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY)
                            ? TerrainEnvironmentSpecialization.AMBIENT_ONLY
                            : TerrainEnvironmentSpecialization.FULL;
            boolean vertexReflection = key.defines().flags().contains("METALLUM_VERTEX_REFLECTION")
                    || key.defines().values().containsKey("METALLUM_VERTEX_REFLECTION");
            AdvancedDirectLightingShaderPatcher.Result advanced =
                    AdvancedDirectLightingShaderPatcher.patchForPipeline(
                            key.id().getNamespace(),
                            key.id().getPath(),
                            key.type() == ShaderType.VERTEX
                                    ? MetallumMaterialShaderPatcher.Stage.VERTEX
                                    : MetallumMaterialShaderPatcher.Stage.FRAGMENT,
                            LightingModel.ADVANCED,
                            material.source(),
                            specialization,
                            vertexReflection,
                            key.defines().values().containsKey("METALLUM_HALF_DIFFUSE_PASS_V1")
                    );
            if (!advanced.success()) {
                throw new IllegalStateException(
                        "Failed to prepare METALLUM Advanced shader " + key.id() + ": "
                                + advanced.failureReason()
                );
            }
            String advancedSource = advanced.source();
            if (GiReceiverRuntime.isRequested()
                    && "sodium".equals(key.id().getNamespace())
                    && AdvancedDirectLightingShaderPatcher.SODIUM_TERRAIN_PATH
                    .equals(key.id().getPath())) {
                if (GiLiveRuntime.isRequested()) {
                    GiLiveReceiverShaderPatcher.Result receiver =
                            GiLiveReceiverShaderPatcher.patch(
                                    key.type() == ShaderType.VERTEX
                                            ? GiLiveReceiverShaderPatcher.Stage.VERTEX
                                            : GiLiveReceiverShaderPatcher.Stage.FRAGMENT,
                                    advancedSource
                            );
                    if (!receiver.success()) {
                        throw new IllegalStateException(
                                "Failed to prepare G6 live receiver shader " + key.id() + ": "
                                        + receiver.failureReason()
                        );
                    }
                    advancedSource = receiver.source();
                } else {
                    GiReceiverShaderPatcher.Result receiver = GiReceiverShaderPatcher.patch(
                            key.type() == ShaderType.VERTEX
                                    ? GiReceiverShaderPatcher.Stage.VERTEX
                                    : GiReceiverShaderPatcher.Stage.FRAGMENT,
                            advancedSource
                    );
                    if (!receiver.success()) {
                        throw new IllegalStateException(
                                "Failed to prepare G5 vertex receiver shader " + key.id() + ": "
                                        + receiver.failureReason()
                        );
                    }
                    advancedSource = receiver.source();
                }
            }
            com.metallum.client.material.labpbr.LabPbrShaderPatcher.Result labPbr =
                    com.metallum.client.material.labpbr.LabPbrShaderPatcher.patch(
                            key.id().getNamespace(), key.id().getPath(),
                            key.type() == ShaderType.VERTEX
                                    ? MetallumMaterialShaderPatcher.Stage.VERTEX
                                    : MetallumMaterialShaderPatcher.Stage.FRAGMENT,
                            advancedSource,
                            key.thinSss() && key.flavor() != HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY
                                    && key.flavor() != HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY,
                            key.terrainAuthoredLabPbr());
            if (!labPbr.success()) {
                throw new IllegalStateException("Failed to prepare LabPBR shader " + key.id()
                        + ": " + labPbr.failureReason());
            }
            advancedSource = labPbr.source();
            if (key.terrainSunShadowBudget() != null) {
                SunShadowLayout.Budget budget = key.terrainSunShadowBudget();
                advancedSource = SunShadowSpecialization.apply(
                        advancedSource, budget.cascadeCount(), budget.pcfRadiusTexels() == 0.0f
                );
            }
            if (key.thinSss()) {
                advancedSource = SunShadowSpecialization.filterThinCasters(advancedSource);
            }
            if (key.terrainReflectionOwners() != null) {
                advancedSource = ReflectionSourceSpecialization.apply(advancedSource, key.terrainReflectionOwners());
            }
            if (key.type() == ShaderType.FRAGMENT
                    && key.defines().flags().contains(SparseSolidMissCapture.DEFINE)) {
                advancedSource = AdvancedDirectLightingShaderPatcher.finishSparseSolidLive(advancedSource);
            } else if (key.type() == ShaderType.FRAGMENT
                    && key.defines().flags().contains(SparseSolidEraseShaderPatcher.DEFINE)) {
                advancedSource = SparseSolidEraseShaderPatcher.patch(advancedSource);
            }
            if (key.flavor() == HdrShaderFlavor.METALLUM_ADVANCED_ZERO_SKY) {
                if (key.type() == ShaderType.FRAGMENT) {
                    advancedSource = com.metallum.client.lighting.shader.ZeroSkyCelestialSpecialization.apply(advancedSource);
                    if (advancedSource == null) throw new IllegalStateException("Zero-sky celestial anchors changed");
                }
                return advancedSource;
            }
            if (key.flavor() == HdrShaderFlavor.METALLUM_ADVANCED
                    || key.flavor() == HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY) {
                return advancedSource;
            }
            if (key.flavor() == HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL) {
                L6TemporalShaderPatcher.Result temporal = L6TemporalShaderPatcher.patch(
                        key.id().getNamespace(),
                        key.id().getPath(),
                        key.type() == ShaderType.VERTEX
                                ? MetallumMaterialShaderPatcher.Stage.VERTEX
                                : MetallumMaterialShaderPatcher.Stage.FRAGMENT,
                        advancedSource
                );
                if (!temporal.success()) {
                    throw new IllegalStateException(
                            "Failed to prepare L6 temporal shader " + key.id() + ": "
                                    + temporal.failureReason()
                    );
                }
                return temporal.source();
            }
            L8ReactiveShaderPatcher.Result reactive = L8ReactiveShaderPatcher.patch(
                    key.id().getNamespace(),
                    key.id().getPath(),
                    key.type() == ShaderType.VERTEX
                            ? MetallumMaterialShaderPatcher.Stage.VERTEX
                            : MetallumMaterialShaderPatcher.Stage.FRAGMENT,
                    advancedSource
            );
            if (!reactive.success()) {
                throw new IllegalStateException(
                        "Failed to prepare L8 reactive shader " + key.id() + ": "
                                + reactive.failureReason()
                );
            }
            return reactive.source();
        }

        String patched = original;
        boolean fragment = key.type() == ShaderType.FRAGMENT;
        if (HdrSceneState.isRequested()
                && fragment
                && key.id().getNamespace().equals("minecraft")
                && LightmapHdrShaderPatcher.isTarget(key.id().getPath())) {
            patched = LightmapHdrShaderPatcher.patchFragmentSource(patched);
            if (!LightmapHdrShaderPatcher.isPatched(patched)) {
                throw new IllegalStateException("Failed to prepare scene HDR lightmap shader " + key.id());
            }
        }
        boolean semanticFlavor = MetalDevice.usesSemanticShaderFlavor(key.flavor());
        if (HdrSemanticState.isRequested() && semanticFlavor) {
            if (key.id().getNamespace().equals("sodium")
                    && key.id().getPath().equals("blocks/block_layer_opaque")) {
                patched = key.type() == ShaderType.VERTEX
                        ? SodiumHdrShaderPatcher.patchVertexSource(patched)
                        : SodiumHdrShaderPatcher.patchFragmentSource(patched);
                if (!SodiumHdrShaderPatcher.isPatched(patched)) {
                    throw new IllegalStateException("Failed to prepare semantic HDR shader " + key.id());
                }
            } else if (fragment
                    && key.id().getNamespace().equals("minecraft")
                    && VanillaHdrShaderPatcher.isTarget(key.id().getPath())) {
                patched = VanillaHdrShaderPatcher.patchFragmentSource(key.id().getPath(), patched);
                if (!VanillaHdrShaderPatcher.isPatched(patched)) {
                    throw new IllegalStateException("Failed to prepare semantic HDR shader " + key.id());
                }
            }
        }

        SceneLinearShaderPatcher.Result scene = SceneLinearShaderPatcher.patch(
                key.id().getNamespace(),
                key.id().getPath(),
                key.type() == ShaderType.VERTEX
                        ? SceneLinearShaderPatcher.Stage.VERTEX
                        : SceneLinearShaderPatcher.Stage.FRAGMENT,
                key.flavor(),
                patched
        );
        if (!scene.success()) {
            throw new IllegalStateException(
                    "Failed to prepare " + key.flavor() + " shader " + key.id() + ": "
                            + scene.failureReason()
            );
        }
        return scene.source();
    }
}
