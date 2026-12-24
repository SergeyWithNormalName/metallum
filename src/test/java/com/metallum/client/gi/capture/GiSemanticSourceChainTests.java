package com.metallum.client.gi.capture;

import com.metallum.client.compat.sodium.SodiumGiQuadCapture;
import com.metallum.client.gi.receiver.GiReceiverCompatibility;
import com.metallum.client.gi.semantic.GiSemanticCoordinates;
import com.metallum.client.gi.semantic.GiSemanticMedium;
import com.metallum.client.gi.semantic.GiSemanticPalette;
import com.metallum.client.gi.semantic.GiSemanticProvenance;
import com.metallum.client.gi.semantic.GiSemanticSectionTask;
import com.metallum.client.gi.semantic.GiSemanticWorldToken;
import com.metallum.client.lighting.SurfaceMaterialPolicy;
import com.metallum.mixin.MetallumMixinConfigPlugin;
import com.mojang.blaze3d.platform.NativeImage;
import net.caffeinemc.mods.sodium.api.util.ColorARGB;
import net.caffeinemc.mods.sodium.client.model.quad.ModelQuad;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.material.DefaultMaterials;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;

/** Version-lock, structural-off, atlas-color, and accepted-source chain checks for G2. */
public final class GiSemanticSourceChainTests {
    private GiSemanticSourceChainTests() {
    }

    public static void main(final String[] args) throws Exception {
        validateStructuralGate();
        validatePinnedSodiumMethods();
        validateAcceptedSourceChain();
        validateResourceReloadLifecycle();
        validateNoPrelitInputs();
        validateAtlasColorCopy();
        validateEmissiveSeedChromaticity();
        validateCompleteBlockPalette();
        validateObservedMaterialTint();
        System.out.println("G2 Sodium accepted-output source-chain tests passed");
    }

    private static void validatePinnedSodiumMethods() {
        require(hasDeclaredMethod(
                        net.caffeinemc.mods.sodium.client.world.LevelSlice.class, "prepare", 3),
                "Pinned Sodium LevelSlice.prepare source boundary changed");
        require(hasDeclaredMethod(
                        net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderMeshingTask.class,
                        "execute", 2),
                "Pinned Sodium meshing execute boundary changed");
        require(hasDeclaredMethod(
                        net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer.class,
                        "bufferQuad", 3),
                "Pinned Sodium block buffered-quad boundary changed");
        require(hasDeclaredMethod(
                        net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.DefaultFluidRenderer.class,
                        "writeQuad", 7),
                "Pinned Sodium fluid writeQuad boundary changed");
        require(hasDeclaredMethod(
                        net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegionManager.class,
                        "uploadResults", 2),
                "Pinned Sodium accepted upload boundary changed");
    }

    private static void validateStructuralGate() throws Exception {
        String plugin = source("src/main/java/com/metallum/mixin/MetallumMixinConfigPlugin.java");
        String fabricMetadata = source("src/main/resources/fabric.mod.json");
        require(fabricMetadata.contains(
                        "\"sodium\": \"=" + GiReceiverCompatibility.SODIUM_VERSION + "\""
                ),
                "Fabric metadata Sodium dependency drifted from the exact GI carrier gate");
        require(plugin.contains("METALLUM_GI_G2_CAPTURE"), "G2 explicit environment gate is absent");
        require(plugin.contains("MINECRAFT_EXACT_VERSION = \"26.2\"")
                        && plugin.contains("SODIUM_EXACT_VERSION = \"0.9.1+mc26.2\"")
                        && plugin.contains("FABRIC_RENDERER_API_EXACT_VERSION = \"14.0.1+eec4cc519c\"")
                        && plugin.contains("MIXIN_EXTRAS_EXACT_VERSION = \"0.5.4\""),
                "G2 exact third-party version lock changed");
        require(plugin.contains("GI_G2_CAPTURE_MIXINS.contains(mixinClassName)"),
                "G2 mixins are not controlled as one structural set");
        require(plugin.contains("GiTransportDebugSettings.isEnabled()"),
                "Sodium G4 debug does not structurally enable its required G2 mixins");
        Method persistedDebugGate = MetallumMixinConfigPlugin.class.getDeclaredMethod(
                "persistedGiTransportDebugRequested", boolean.class, boolean.class
        );
        persistedDebugGate.setAccessible(true);
        require(!(boolean) persistedDebugGate.invoke(null, true, true)
                        && (boolean) persistedDebugGate.invoke(null, false, true)
                        && !(boolean) persistedDebugGate.invoke(null, true, false)
                        && !(boolean) persistedDebugGate.invoke(null, false, false),
                "Persisted G4 debug is not isolated from benchmark G2 capture");
        require(plugin.contains(
                        "this.productionGiEnabled && persistedGiTransportDebugEnabled"
                ) && plugin.contains("GiTransportDebugSettings.setEnabled(false)"),
                "Production GI no longer clears a stale persisted G4 debug request");
        require(plugin.contains("RendererConfig.loadForStartupGate()")
                        && plugin.contains("rendererConfig.globalIllumination().isDynamic()")
                        && plugin.contains("this.productionGiEnabled"),
                "Production GI does not structurally enable its startup Sodium mixins");
        int giVersions = plugin.indexOf("private static boolean hasExactGiCaptureVersions()");
        int nextMethod = plugin.indexOf("private static boolean hasExactVersion(", giVersions);
        require(giVersions >= 0 && nextMethod > giVersions
                        && !plugin.substring(giVersions, nextMethod)
                        .contains("FABRIC_RENDERER_API_MOD_ID"),
                "G2 is incorrectly locked to an unrelated Fabric Renderer API build");
        String blockHdr = source("src/main/java/com/metallum/client/compat/sodium/mixin/BlockRendererHdrMixin.java");
        String fluidHdr = source("src/main/java/com/metallum/client/compat/sodium/mixin/DefaultFluidRendererHdrMixin.java");
        require(!blockHdr.contains("GiSemantic") && !fluidHdr.contains("GiSemantic"),
                "Always-applied HDR hot paths contain G2 callbacks");
    }

    private static void validateAcceptedSourceChain() throws Exception {
        String manager = source("src/main/java/com/metallum/client/compat/sodium/mixin/gi/GiSemanticRenderSectionManagerMixin.java");
        String scope = source("src/main/java/com/metallum/client/compat/sodium/mixin/gi/GiSemanticMeshingScopeMixin.java");
        String output = source("src/main/java/com/metallum/client/compat/sodium/mixin/gi/GiSemanticOutputMixin.java");
        String upload = source("src/main/java/com/metallum/client/compat/sodium/mixin/gi/GiSemanticUploadMixin.java");
        String controller = source("src/main/java/com/metallum/client/gi/semantic/GiSemanticController.java");
        require(manager.contains("createRebuildTask") && manager.contains("metallum$setGiSemanticTask")
                        && manager.contains("metallum$setEmptyGiSemanticTask"),
                "G2 task/authoritative-empty reservation is no longer stamped at task creation");
        require(scope.contains("@WrapMethod") && scope.contains("ChunkBuilderMeshingTask")
                        && scope.contains("scope.finish(context.cache.getWorldSlice())")
                        && scope.contains("metallum$isFastRelightOutput"),
                "G2 worker scope is not around the exact full-mesh execute path");
        int reservation = scope.indexOf("controller.reserve(task)");
        require(reservation >= 0
                        && reservation < scope.indexOf("original.call(context, cancellationToken)", reservation),
                "G2 candidate budget is not reserved before worker capture begins");
        require(output.contains("BuiltSectionInfo.EMPTY") && output.contains("destroy()V")
                        && output.contains("discardGiSemanticCandidate"),
                "G2 empty/candidate destruction ownership changed");
        require(upload.contains("uploadResults") && upload.contains("at = @At(\"RETURN\")")
                        && upload.contains("output.section.isDisposed()")
                        && upload.contains("catch (Throwable ignored)"),
                "G2 accepted upload publication is no longer fail-closed");
        require(controller.contains("captureRetries.offer(task.sectionKey(), 0L)")
                        && controller.contains("budgetCaptureRetryCompletions")
                        && manager.contains("pollBudgetCaptureRetry")
                        && manager.contains("deferBudgetCaptureRetry")
                        && manager.contains("RETRY_FRAMES"),
                "temporary G2 candidate-budget misses are not bounded and retried after capacity returns");
    }

    private static void validateResourceReloadLifecycle() throws Exception {
        String reload = source("src/main/java/com/metallum/mixin/gi/GiSemanticLevelExtractorMixin.java");
        String atlas = source("src/main/java/com/metallum/mixin/gi/GiSemanticAtlasMixin.java");
        String manager = source(
                "src/main/java/com/metallum/client/compat/sodium/mixin/gi/GiSemanticRenderSectionManagerMixin.java"
        );
        require(reload.contains("@Mixin(Minecraft.class)")
                        && reload.contains("reloadResourcePacks(ZLnet/minecraft/client/GameLoadCookie;)"
                                + "Ljava/util/concurrent/CompletableFuture;")
                        && reload.contains("PackRepository;reload()V")
                        && reload.contains("shift = At.Shift.BEFORE")
                        && reload.contains("require = 1")
                        && reload.contains("allow = 1")
                        && reload.contains("beginResourceReload("),
                "G2 resource invalidation is not before the actual reload entrypoint");
        require(!reload.contains("LevelExtractor.class")
                        && !reload.contains("onResourceManagerReload"),
                "G2 still invalidates its just-published palette from a late reload callback");
        require(atlas.contains("method = \"upload\"")
                        && atlas.contains("at = @At(\"TAIL\")")
                        && atlas.contains("advanceMaterialAtlasEpoch(GiSemanticPaletteFactory.seeds())"),
                "G2 block-atlas TAIL no longer publishes the complete post-reload palette");
        String tags = source("src/main/java/com/metallum/mixin/gi/GiSemanticTagsMixin.java");
        require(tags.contains("@Mixin(ClientPacketListener.class)")
                        && tags.contains("method = \"handleLogin\"")
                        && tags.contains("PacketUtils;ensureRunningOnSameThread")
                        && tags.contains("shift = At.Shift.AFTER")
                        && tags.contains("require = 1, allow = 1")
                        && tags.contains("method = \"handleUpdateTags\", at = @At(\"RETURN\")")
                        && tags.contains("refreshMaterialTags(GiSemanticPaletteFactory.seeds())")
                        && tags.contains("minecraft.levelExtractor.allChanged()"),
                "tag-dependent material keys are not refreshed before login capture and live remesh");
        require(manager.contains("getCameraEntity()")
                        && manager.contains("openWorld(")
                        && manager.contains("camera.getX()")
                        && manager.contains("camera.getY()")
                        && manager.contains("camera.getZ()")
                        && manager.contains("camera.level() == level")
                        && manager.contains("Double.isFinite(camera.getX())")
                        && manager.contains("Double.isFinite(camera.getY())")
                        && manager.contains("Double.isFinite(camera.getZ())"),
                "G2 manager open no longer seeds the pre-frame camera clipmap");
    }

    private static void validateNoPrelitInputs() throws Exception {
        String capture = source("src/main/java/com/metallum/client/gi/capture/GiSemanticCaptureScope.java")
                + source("src/main/java/com/metallum/client/compat/sodium/SodiumGiQuadCapture.java")
                + source("src/main/java/com/metallum/client/compat/sodium/mixin/gi/GiSemanticBlockRendererMixin.java")
                + source("src/main/java/com/metallum/client/compat/sodium/mixin/gi/GiSemanticFluidRendererMixin.java");
        require(!capture.contains("getBrightness(")
                        && !capture.contains("getRawBrightness(")
                        && !capture.contains("QuadLightData")
                        && !capture.contains("getLight("),
                "G2 source chain reads pre-lit vanilla/Sodium lighting");
        require(!capture.contains("exact ? emission : 0"),
                "Non-emissive-flag light sources lost their state emission");
        String blockObserver = source(
                "src/main/java/com/metallum/client/compat/sodium/mixin/gi/GiSemanticBlockRendererMixin.java"
        );
        int pendingFlush = blockObserver.indexOf("if (this.metallum$giPendingBase != null)");
        int nextOverlayLookup = blockObserver.indexOf(
                "EmissiveTextureRegistry.overlayFor(sprite, state.getLightEmission())",
                pendingFlush
        );
        require(pendingFlush >= 0 && nextOverlayLookup > pendingFlush
                        && blockObserver.substring(pendingFlush, nextOverlayLookup)
                        .contains("metallum$flushPendingBase()"),
                "A non-matching quad can overwrite the prior pending emissive base");
        require(!source("src/main/java/com/metallum/client/gi/semantic/GiSemanticSectionCandidate.java")
                        .contains("TextureAtlasSprite"),
                "G2 candidate retains an atlas sprite");
    }

    private static void validateAtlasColorCopy() {
        try (NativeImage asymmetric = new NativeImage(1, 1, false)) {
            asymmetric.setPixel(0, 0, ARGB.color(255, 240, 16, 32));
            GiSemanticSpriteColorAtlas.LinearRgb copied = GiSemanticSpriteColorAtlas.average(asymmetric);
            require(copied.red() > copied.blue() * 8.0F && copied.blue() > copied.green(),
                    "NativeImage ARGB red/blue decoding changed");
        }
        try (NativeImage gray = new NativeImage(1, 1, false)) {
            gray.setPixel(0, 0, ARGB.color(255, 128, 128, 128));
            GiSemanticSpriteColorAtlas.LinearRgb copied = GiSemanticSpriteColorAtlas.average(gray);
            require(copied.red() > 0.20F && copied.red() < 0.23F,
                    "White vertex tint no longer preserves gray sprite albedo");
        }
        NativeImage closed = new NativeImage(1, 1, false);
        closed.close();
        require(GiSemanticSpriteColorAtlas.average(closed) == null,
                "A closed sprite image must allow the block-color fallback");
        try (NativeImage cutout = new NativeImage(2, 1, false)) {
            cutout.setPixel(0, 0, ARGB.color(255, 0, 255, 0));
            cutout.setPixel(1, 0, ARGB.color(0, 255, 0, 255));
            GiSemanticSpriteColorAtlas.LinearRgb copied = GiSemanticSpriteColorAtlas.average(cutout);
            require(copied.red() == 0.0F && copied.green() == 1.0F && copied.blue() == 0.0F,
                    "A transparent texel tinted the visible green material");
        }
    }

    private static void validateEmissiveSeedChromaticity() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        BlockState torchState = Blocks.TORCH.defaultBlockState();
        GiSemanticPalette.Seed torch = GiSemanticPaletteFactory.seed(
                torchState, SurfaceMaterialPolicy.forTerrain(torchState, false),
                GiSemanticMedium.OPAQUE
        );
        require(torch.emissionRed() > torch.emissionGreen() * 3.0F
                        && torch.emissionGreen() > torch.emissionBlue() * 3.0F
                        && torch.emissionIntensity() > 0.0F,
                "seed-only torch emission became neutral instead of warm scene-linear RGB");

        BlockState lavaState = Blocks.LAVA.defaultBlockState();
        GiSemanticPalette.Seed lava = GiSemanticPaletteFactory.seed(
                lavaState, SurfaceMaterialPolicy.forTerrain(lavaState, true),
                GiSemanticMedium.WATER
        );
        require(lava.emissionRed() > lava.emissionGreen() * 8.0F
                        && lava.emissionGreen() > lava.emissionBlue() * 8.0F
                        && lava.emissionIntensity() == 1.0F,
                "seed-only lava emission lost its orange-red source chromaticity");
    }

    private static void validateObservedMaterialTint() {
        GiSemanticSectionTask task = new GiSemanticSectionTask(
                new GiSemanticWorldToken(1, 1, 1, "minecraft:overworld"),
                1, 1, GiSemanticCoordinates.sectionKey(2, 4, -3), 1, 1
        );
        BlockPos worldPos = new BlockPos(33, 66, -45);
        ModelQuad quad = new ModelQuad();
        quad.setX(1, 1.0F);
        quad.setX(2, 1.0F);
        quad.setZ(2, 1.0F);
        quad.setZ(3, 1.0F);
        int tint = ARGB.color(255, 235, 96, 23);
        int fluidTintAbgr = ColorARGB.toABGR(tint);
        int[] fluidColors = {fluidTintAbgr, fluidTintAbgr, fluidTintAbgr, fluidTintAbgr};
        for (int vertex = 0; vertex < 4; vertex++) quad.setColor(vertex, tint);
        quad.setTintIndex(0);
        BlockState neutral = wool("white");
        Identifier missingModSprite = Identifier.parse("test_mod:block/missing_sprite");
        try (var scope = GiSemanticCaptureScope.open(task)) {
            GiSemanticQuadSample block = SodiumGiQuadCapture.capture(
                    quad, worldPos, missingModSprite, DefaultMaterials.SOLID,
                    neutral, GiSemanticMedium.OPAQUE, null
            );
            require(block != null && block.localIndex() == (2 << 8 | 3 << 4 | 1)
                            && block.red() > block.green() && block.green() > block.blue() * 5.0F
                            && (block.provenance() & GiSemanticProvenance.MODDED_FALLBACK) != 0,
                    "The missing sprite must preserve occupancy and the ARGB quad tint");
            quad.setTintIndex(-1);
            for (int vertex = 0; vertex < 4; vertex++) quad.setColor(vertex, 0);
            GiSemanticQuadSample fluid = SodiumGiQuadCapture.capture(
                    quad, worldPos, missingModSprite, DefaultMaterials.TRANSLUCENT,
                    neutral, GiSemanticMedium.WATER, fluidColors
            );
            require(fluid != null && fluid.red() == block.red() && fluid.green() == block.green()
                            && fluid.blue() == block.blue()
                            && (fluid.provenance() & GiSemanticProvenance.BIOME_TINTED) != 0,
                    "Fluid source ignores Sodium's mesh tint or reads its ABGR channels in the wrong order");
        }

        var green = GiSemanticPaletteFactory.fallbackAlbedo(wool("green"));
        var yellow = GiSemanticPaletteFactory.fallbackAlbedo(wool("yellow"));
        var blue = GiSemanticPaletteFactory.fallbackAlbedo(wool("blue"));
        var redstone = GiSemanticPaletteFactory.fallbackAlbedo(Blocks.REDSTONE_BLOCK.defaultBlockState());
        require(green.green() > green.red() && green.red() > green.blue()
                        && yellow.red() > yellow.blue() * 3.0F && yellow.green() > yellow.blue() * 3.0F
                        && blue.blue() > blue.green() && blue.blue() > blue.red()
                        && redstone.red() > redstone.green() * 3.0F && redstone.red() > redstone.blue() * 3.0F,
                "Seed-only material coverage lost its wool or redstone color");
    }

    private static BlockState wool(final String color) {
        return BuiltInRegistries.BLOCK.getValue(Identifier.parse("minecraft:" + color + "_wool"))
                .defaultBlockState();
    }

    private static void validateCompleteBlockPalette() {
        GiSemanticPalette palette = GiSemanticPaletteFactory.build(1L, 1L, 1L);
        BlockState greenWool = wool("green");
        String key = GiSemanticPaletteFactory.canonicalKey(
                greenWool, SurfaceMaterialPolicy.forTerrain(greenWool, false),
                GiSemanticMedium.OPAQUE
        );
        var entry = palette.entry(palette.idFor(key));
        require(!palette.isPaletteFallback(key)
                        && Short.toUnsignedInt(entry.albedoGreen()) > Short.toUnsignedInt(entry.albedoRed()),
                "The complete block palette must publish a colored wool fallback");
    }

    private static String source(final String relative) throws Exception {
        return Files.readString(Path.of(System.getProperty("user.dir")).resolve(relative));
    }

    private static boolean hasDeclaredMethod(
            final Class<?> owner,
            final String name,
            final int parameterCount
    ) {
        for (java.lang.reflect.Method method : owner.getDeclaredMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == parameterCount) {
                return true;
            }
        }
        return false;
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) throw new AssertionError(message);
    }
}
