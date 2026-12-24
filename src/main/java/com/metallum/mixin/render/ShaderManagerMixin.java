package com.metallum.mixin.render;

import com.metallum.client.hdr.HdrSceneState;
import com.metallum.client.hdr.MetallumMaterialPreflightGate;
import com.metallum.client.hdr.MetallumMaterialShaderPatcher;
import com.metallum.client.hdr.MetallumMaterialState;
import com.metallum.client.hdr.SceneLinearPreflightGate;
import com.metallum.client.hdr.SceneLinearShaderPatcher;
import com.metallum.client.lighting.AdvancedLightingRuntime;
import com.metallum.client.lighting.shader.AdvancedDirectLightingShaderPatcher;
import com.metallum.client.lighting.shader.AdvancedLightingPreflightGate;
import com.metallum.client.metal.render.MetalDevice;
import com.metallum.client.renderer.terrain.TerrainBackendBridge;
import com.metallum.client.renderer.temporal.FrameState;
import com.metallum.client.renderer.temporal.TemporalResetEvents;
import com.mojang.blaze3d.shaders.ShaderType;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.ShaderManager;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.HashMap;
import java.util.Map;

@Mixin(ShaderManager.class)
abstract class ShaderManagerMixin {
    @Inject(
            method = "apply(Lnet/minecraft/client/renderer/ShaderManager$Configs;Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/util/profiling/ProfilerFiller;)V",
            at = @At("HEAD")
    )
    private void metallum$preflightLinearSceneGeneration(
            final ShaderManager.Configs configs,
            final ResourceManager resourceManager,
            final ProfilerFiller profiler,
            final CallbackInfo ci
    ) {
        Map<SceneLinearPreflightGate.ShaderKey, String> sources = new HashMap<>();
        Map<MetallumMaterialPreflightGate.ShaderKey, String> materialSources = new HashMap<>();
        Map<AdvancedDirectLightingShaderPatcher.ShaderKey, String> advancedSources =
                new HashMap<>();
        for (Map.Entry<?, String> entry : shaderSources(configs).entrySet()) {
            Object rawKey = entry.getKey();
            if (!(rawKey instanceof ShaderSourceKeyAccessor accessor)) {
                SceneLinearPreflightGate.beginCandidate(new SceneLinearPreflightGate.Evaluation(
                        false,
                        "could not inspect ShaderManager compilation-cache keys"
                ));
                MetallumMaterialPreflightGate.beginCandidate(new MetallumMaterialPreflightGate.Evaluation(
                        false,
                        "could not inspect ShaderManager compilation-cache keys"
                ));
                AdvancedLightingPreflightGate.beginCandidate(
                        new AdvancedLightingPreflightGate.Evaluation(
                                false,
                                "could not inspect ShaderManager compilation-cache keys"
                        )
                );
                return;
            }
            Identifier id = accessor.metallum$id();
            ShaderType shaderType = accessor.metallum$type();
            SceneLinearShaderPatcher.Stage stage = shaderType == ShaderType.VERTEX
                    ? SceneLinearShaderPatcher.Stage.VERTEX
                    : SceneLinearShaderPatcher.Stage.FRAGMENT;
            sources.put(
                    new SceneLinearPreflightGate.ShaderKey(id.getNamespace(), id.getPath(), stage),
                    entry.getValue()
            );
            materialSources.put(
                    new MetallumMaterialPreflightGate.ShaderKey(
                            id.getNamespace(),
                            id.getPath(),
                            shaderType == ShaderType.VERTEX
                                    ? MetallumMaterialShaderPatcher.Stage.VERTEX
                                    : MetallumMaterialShaderPatcher.Stage.FRAGMENT
                    ),
                    entry.getValue()
            );
            advancedSources.put(
                    new AdvancedDirectLightingShaderPatcher.ShaderKey(
                            id.getNamespace(),
                            id.getPath(),
                            shaderType == ShaderType.VERTEX
                                    ? MetallumMaterialShaderPatcher.Stage.VERTEX
                                    : MetallumMaterialShaderPatcher.Stage.FRAGMENT
                    ),
                    entry.getValue()
            );
        }

        FabricLoader loader = FabricLoader.getInstance();
        SceneLinearPreflightGate.beginCandidate(SceneLinearPreflightGate.evaluate(
                sources,
                HdrSceneState.isRequested(),
                loader.isModLoaded("iris"),
                loader.isModLoaded("sodium")
        ));
        MetallumMaterialPreflightGate.Evaluation materialEvaluation =
                MetallumMaterialPreflightGate.evaluate(
                materialSources,
                MetallumMaterialState.isRequested(),
                loader.isModLoaded("iris"),
                loader.isModLoaded("sodium")
        );
        MetallumMaterialPreflightGate.beginCandidate(materialEvaluation);
        MetalDevice device = MetalDevice.getInstance();
        AdvancedLightingPreflightGate.beginCandidate(AdvancedLightingPreflightGate.evaluate(
                advancedSources,
                AdvancedLightingRuntime.isRequested(),
                materialEvaluation.active(),
                device != null && TerrainBackendBridge.installed()
                        .map(TerrainBackendBridge::usesNativeAdvancedTerrainSources).orElse(false)
        ));
    }

    @Inject(
            method = "apply(Lnet/minecraft/client/renderer/ShaderManager$Configs;Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/util/profiling/ProfilerFiller;)V",
            at = @At("RETURN")
    )
    private void metallum$commitLinearSceneGeneration(
            final ShaderManager.Configs configs,
            final ResourceManager resourceManager,
            final ProfilerFiller profiler,
            final CallbackInfo ci
    ) {
        SceneLinearPreflightGate.commitCandidate();
        MetallumMaterialPreflightGate.Evaluation material =
                MetallumMaterialPreflightGate.commitCandidate();
        if (!material.active()) {
            AdvancedLightingPreflightGate.rejectAdvancedVariant(
                    "Advanced Lighting requires the committed METALLUM material generation: "
                            + material.reason()
            );
        }
        // The Advanced candidate is committed after the block atlas and its material
        // companions have been published, before the reload exposes the new generation.
        TemporalResetEvents.signal(FrameState.HistoryResetReason.RESOURCE_PACK_SHADER_RELOAD);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Map<?, String> shaderSources(final ShaderManager.Configs configs) {
        return (Map) configs.shaderSources();
    }
}
