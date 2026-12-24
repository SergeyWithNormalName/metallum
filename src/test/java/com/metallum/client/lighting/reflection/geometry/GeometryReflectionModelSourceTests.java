package com.metallum.client.lighting.reflection.geometry;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.SectionPos;

/** CPU contract for model-source lifecycle, block-atlas material routing, and BVH composition. */
public final class GeometryReflectionModelSourceTests {
    private GeometryReflectionModelSourceTests() { }

    public static void main(String[] args) throws Exception {
        GeometryReflectionModelSamplerPolicyTests.run();
        verifyIntrinsicCapture();
        verifySourceCacheLifecycle();
        verifyOffscreenVisibilitySeparation();
        verifyOffscreenOwnerRetentionExpiry();
        verifyBlockAtlasModelReachesBvh();
        verifyDirectTextureModelReachesBvh();
        verifyBoundedTwoLayerEntityTextureArray();
        verifyMixedDynamicEntityTextureArray();
        verifyMultipartDynamicOwner();
        verifySixteenLayerMaterialBudget();
        verifyResidentSliceModelPose();
        verifyDirectPacketParity();
        verifyEightOwnerTriangleBudget();
        verifyOwnerCoverageAndStableTies();
        verifyEntityTextureArrayShaderRewrite();
        verifyArrayKeepsChestSourcesEnabled();
        if (GeometryReflectionDynamicModels.active()) verifyCurrentPoseWithoutTerrainWorker();
        else verifyModelSourceIsComposedByScene();
        verifyRemovedOwnerInvalidation();
        verifyModelLifecyclePreservesTerrainEpochs();
        verifyIndependentModelShaderContract();
        verifyRuntimeLifecycleHooks();
        System.out.println("GEOMETRY_REFLECTION_MODEL_SOURCE PASS retained-owner/visible-packet-separation 30-frame-owner-expiry block-atlas-BVH owner-invalidation two-layer-array/chest-preservation");
    }

    private static void verifyIntrinsicCapture() throws Exception {
        Class<?> owner = GeometryReflectionModelCapture.class;
        Class<?> node = Class.forName(owner.getName() + "$NodeCapture");
        var ctor = node.getDeclaredConstructors()[0];
        ctor.setAccessible(true);
        Object fastNode = ctor.newInstance(null, null, null, 0, 0, 0, 0.0, 0.0, 0.0, 0, .1f);
        Object slowNode = ctor.newInstance(null, null, null, 0, 0, 0, 0.0, 0.0, 0.0, 0, .1f);
        var discard = owner.getDeclaredField("DISCARD_VERTICES");
        discard.setAccessible(true);
        Object delegate = discard.get(null);
        Class<?> consumerClass = com.metallum.client.compat.sodium.SodiumReflectionVertexCapture.SodiumCapturingConsumer.class;
        var consumerCtor = consumerClass.getDeclaredConstructors()[0];
        consumerCtor.setAccessible(true);
        var fast = (net.caffeinemc.mods.sodium.api.vertex.buffer.VertexBufferWriter) consumerCtor.newInstance(delegate, fastNode);
        var slow = (com.mojang.blaze3d.vertex.VertexConsumer) consumerCtor.newInstance(delegate, slowNode);
        require(fast.canUseIntrinsics(), "isolated capture accepts intrinsic model vertices");
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            long p = stack.nmalloc(4 * net.caffeinemc.mods.sodium.api.vertex.format.common.EntityVertex.STRIDE);
            for (int i = 0; i < 4; i++) {
                float x = i + .25f, y = i + .5f, z = i + .75f, u = i * .2f, v = 1f - u;
                net.caffeinemc.mods.sodium.api.vertex.format.common.EntityVertex.write(p + (long)i * 36,
                        x, y, z, 0xff563412, u, v, 0, 0x00f000a0, 0);
                slow.addVertex(x, y, z).setColor(0xff123456).setUv(u, v).setUv2(160, 240);
            }
            fast.push(stack, p, 4, net.caffeinemc.mods.sodium.api.vertex.format.common.EntityVertex.FORMAT);
        }
        var sink = node.getDeclaredField("sink"); sink.setAccessible(true);
        var finish = sink.getType().getDeclaredMethod("finish"); finish.setAccessible(true);
        List<?> a = (List<?>) finish.invoke(sink.get(fastNode));
        List<?> b = (List<?>) finish.invoke(sink.get(slowNode));
        require(a != null && b != null && java.util.Arrays.deepEquals(a.toArray(), b.toArray()),
                "intrinsic quad positions, RGB, UV, light and triangle winding match scalar capture");
        final int[] forwarded = {0};
        Object writerDelegate = java.lang.reflect.Proxy.newProxyInstance(owner.getClassLoader(),
                new Class<?>[]{com.mojang.blaze3d.vertex.VertexConsumer.class,
                        net.caffeinemc.mods.sodium.api.vertex.buffer.VertexBufferWriter.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("canUseIntrinsics")) return true;
                    if (method.getName().equals("push")) { forwarded[0]++; return null; }
                    return proxy;
                });
        Object unknownNode = ctor.newInstance(null, null, null, 0, 0, 0, 0.0, 0.0, 0.0, 0, .1f);
        var forwarding = (net.caffeinemc.mods.sodium.api.vertex.buffer.VertexBufferWriter)
                consumerCtor.newInstance(writerDelegate, unknownNode);
        require(forwarding.canUseIntrinsics(), "writer delegate keeps its fast path");
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            long bytes = stack.nmalloc(64);
            forwarding.push(stack, bytes, 1, com.mojang.blaze3d.vertex.DefaultVertexFormat.POSITION);
        }
        require(forwarded[0] == 1 && finish.invoke(sink.get(unknownNode)) == null,
                "unknown formats still reach the delegate while capture fails closed");
        Object scalarDelegate = java.lang.reflect.Proxy.newProxyInstance(owner.getClassLoader(),
                new Class<?>[]{com.mojang.blaze3d.vertex.VertexConsumer.class},
                (proxy, method, args) -> proxy);
        Object scalarNode = ctor.newInstance(null, null, null, 0, 0, 0, 0.0, 0.0, 0.0, 0, .1f);
        var scalarWrapper = (net.caffeinemc.mods.sodium.api.vertex.buffer.VertexBufferWriter)
                consumerCtor.newInstance(scalarDelegate, scalarNode);
        require(!scalarWrapper.canUseIntrinsics(), "custom scalar delegate preserves Sodium fallback");
        // The capture stops at its own limit while both delegate paths keep receiving vertices.
        var triangles = sink.getType().getDeclaredField("triangles");
        triangles.setAccessible(true);
        int limit = GeometryReflectionModelCapture.MAX_TRIANGLES_PER_MODEL * 2;
        for (int count : new int[]{limit, limit + 1, limit + 1024}) {
            Object scalarBudgetNode = ctor.newInstance(null, null, null, 0, 0, 0, 0.0, 0.0, 0.0, 0, .1f);
            int[] scalarForwarded = {0};
            var countedDelegate = java.lang.reflect.Proxy.newProxyInstance(owner.getClassLoader(),
                    new Class<?>[]{com.mojang.blaze3d.vertex.VertexConsumer.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("addVertex")) scalarForwarded[0]++;
                        return proxy;
                    });
            var scalarBudget = (com.mojang.blaze3d.vertex.VertexConsumer)
                    consumerCtor.newInstance(countedDelegate, scalarBudgetNode);
            for (int i = 0; i < count; i++) scalarBudget.addVertex(1f, 1f, 1f).setColor(0xffffffff);
            Object captured = sink.get(scalarBudgetNode);
            require((finish.invoke(captured) != null) == (count == limit), "scalar capture must respect the exact limit");
            require(((List<?>) triangles.get(captured)).size() == limit / 2
                            && scalarForwarded[0] == count,
                    "scalar overflow must not rebuild quads or drop delegate vertices");
        }
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var format = net.caffeinemc.mods.sodium.api.vertex.format.common.EntityVertex.FORMAT;
            int stride = format.getVertexSize();
            long vertices = stack.nmalloc((limit + 1) * stride);
            for (int i = 0; i <= limit; i++) {
                net.caffeinemc.mods.sodium.api.vertex.format.common.EntityVertex.write(vertices + (long)i * stride,
                        1f, 1f, 1f, -1, 0.5f, 0.5f, 0, 0, 0);
            }
            Object exactNode = ctor.newInstance(null, null, null, 0, 0, 0, 0.0, 0.0, 0.0, 0, .1f);
            var exact = (net.caffeinemc.mods.sodium.api.vertex.buffer.VertexBufferWriter)
                    consumerCtor.newInstance(writerDelegate, exactNode);
            exact.push(stack, vertices, limit, format);
            require(((List<?>) finish.invoke(sink.get(exactNode))).size() == limit / 2,
                    "a full packed batch must still publish all its triangles");

            Object packedBudgetNode = ctor.newInstance(null, null, null, 0, 0, 0, 0.0, 0.0, 0.0, 0, .1f);
            var packedBudget = (net.caffeinemc.mods.sodium.api.vertex.buffer.VertexBufferWriter)
                    consumerCtor.newInstance(writerDelegate, packedBudgetNode);
            int forwardedBefore = forwarded[0];
            packedBudget.push(stack, vertices, limit + 1, format);
            packedBudget.push(stack, vertices, 4, format);
            Object captured = sink.get(packedBudgetNode);
            require(finish.invoke(captured) == null && ((List<?>) triangles.get(captured)).isEmpty()
                            && forwarded[0] == forwardedBefore + 2,
                    "oversize packed batches must skip decoding while reaching the original writer");
        }
    }

    private static void verifyOffscreenVisibilitySeparation() throws Exception {
        String capture = Files.readString(Path.of(
                "src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryReflectionModelCapture.java"));
        int pruneStart = capture.indexOf("for (var iterator = RETAINED.entrySet().iterator();");
        int currentOwners = capture.indexOf("for (FrameOwner captured : current.owners.values())", pruneStart);
        String pruning = pruneStart < 0 || currentOwners < 0 ? "" : capture.substring(pruneStart, currentOwners);
        require(pruning.contains("ownerExists(current.world, entry.getKey())")
                        && !pruning.contains("lastSeenFrame != current.frame")
                        && capture.contains("filter(owner -> owner.lastSeenFrame == current.frame)"),
                "live CPU owners survive culling, while only current-frame submissions enter the active packet");
        require(capture.contains("pruneExpiredOwners(world, nextFrame)")
                        && capture.contains("MAX_OFFSCREEN_RETENTION_FRAMES = 30")
                        && capture.contains("offscreenRetentionExpired("),
                "offscreen CPU owners expire after a bounded grace period");
        require(capture.contains("missingCurrentPoses()")
                        && !capture.contains("REFRESH_INTERVAL_FRAMES")
                        && !capture.contains("previous.lastSeenFrame = frame"),
                "each published owner must emit current posed vertices every frame before exact geometry reuse");
    }

    private static void verifyOffscreenOwnerRetentionExpiry() {
        require(!GeometryReflectionModelSourceCache.offscreenRetentionExpired(41, 11),
                "an owner can return within the 30-frame retention window");
        require(GeometryReflectionModelSourceCache.offscreenRetentionExpired(42, 11),
                "an owner is retired after 30 complete unseen frames");
        require(!GeometryReflectionModelSourceCache.offscreenRetentionExpired(11, 11)
                        && !GeometryReflectionModelSourceCache.offscreenRetentionExpired(10, 11),
                "the retention check never expires a current or future-seen owner");
    }

    private static void verifySourceCacheLifecycle() {
        GeometryReflectionModelSourceCache cache = new GeometryReflectionModelSourceCache();
        Object world = new Object();
        GeometryReflectionModelCapture.Source source = source("cow-uuid", SectionPos.asLong(0, 0, 0), triangle());
        var first = cache.update(world, 1, List.of(source), 0, 0);
        var unchanged = cache.update(world, 2, List.of(source), 0, 0);
        require(first.revision() > 0 && unchanged.revision() == first.revision(),
                "unchanged owner geometry keeps one source revision");
        var offscreen = cache.update(world, 3, List.of(), 0, 0);
        require(offscreen.revision() > unchanged.revision() && offscreen.sources().isEmpty(),
                "an owner absent from the current render frame is excluded from the active packet");
        var returned = cache.update(world, 4, List.of(source("cow-uuid", SectionPos.asLong(0, 0, 0), triangle())), 0, 0);
        require(returned.revision() > offscreen.revision() && returned.sources().size() == 1,
                "a visible return republishes only after a fresh source arrives");
        var despawned = cache.update(world, 5, List.of(), 0, 0);
        require(despawned.revision() > returned.revision() && despawned.sources().isEmpty(),
                "owner removal revokes the active model source immediately");
        Object nextWorld = new Object();
        var reloaded = cache.update(nextWorld, 6, List.of(), 0, 0);
        require(reloaded.worldIdentity() == nextWorld && reloaded.sources().isEmpty()
                        && reloaded.revision() > despawned.revision(),
                "world reload advances the source epoch and cannot retain old owners");

        GeometryReflectionModelCapture.Source entity = source("visible-uuid", SectionPos.asLong(0, 0, 0), triangle());
        GeometryReflectionModelCapture.Source nonEntity = new GeometryReflectionModelCapture.Source(
                "visible-uuid", "block-entity:test", SectionPos.asLong(0, 0, 0),
                "minecraft:block-atlas", 1, triangle(), null, 0, 0, -1);
        GeometryReflectionModelCapture.Source otherOwner = source("other-uuid", SectionPos.asLong(0, 0, 0), triangle());
        List<GeometryReflectionModelCapture.Source> afterEntityRemoval = GeometryReflectionModelSourceCache.withoutOwner(
                List.of(entity, nonEntity, otherOwner), "visible-uuid", "entity:");
        require(afterEntityRemoval.equals(List.of(nonEntity, otherOwner)),
                "despawn removes only the owner's last published visible source and cannot resurrect retained offscreen sources");

        try {
            String capture = Files.readString(Path.of(
                    "src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryReflectionModelCapture.java"));
            require(capture.contains("GeometryReflectionModelSourceCache.withoutOwner")
                            && capture.contains("latest.worldIdentity() == sourceWorld"),
                    "lifecycle invalidation edits the published packet rather than rebuilding it from all retained owners");
        } catch (Exception failure) {
            throw new AssertionError("model capture lifecycle source is readable", failure);
        }
    }

    private static void verifyBlockAtlasModelReachesBvh() throws Exception {
        long section = SectionPos.asLong(2, 3, 4);
        GeometryReflectionModelCapture.Source model = source("standard-model-owner", section, triangle());
        float[][] compiled = GeometryReflectionModelSourceCompiler.forSection(List.of(model), section,
                1, 2, 3, null, 4);
        require(compiled.length == 1, "one standard model triangle enters the section BVH input");
        require(compiled[0][0] == 17f && compiled[0][1] == 18f && compiled[0][2] == 19f,
                "model-local position is transformed into the existing scene coordinates");
        require(compiled[0][12] == .125f && compiled[0][13] == .25f
                        && compiled[0][27] == GeometryReflectionModelSourceCompiler.MODEL_SOURCE_FLAG
                        && compiled[0][31] == GeometryReflectionModelSourceCompiler.MODEL_SOURCE_FLAG
                        && compiled[0][35] == GeometryReflectionModelSourceCompiler.MODEL_SOURCE_FLAG,
                "sprite-mapped block-atlas UVs remain intact and use the existing block sampler");

        require(GeometryReflectionModelSourceCompiler.forSection(List.of(model), section, 1, 2, 3, null, 0).length == 0,
                "triangle budget exhaustion drops the model source instead of truncating it");

        boolean[] known = new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS];
        float[] packed = GeometryReflectionBvh.build(compiled, 16, 32, 48, known, 7);
        int triangleBase = (int) packed[5];
        int firstTriangle = triangleBase * 4;
        require(packed[6] == 1f && packed[firstTriangle] == 17f
                        && packed[firstTriangle + 12] == .125f
                        && packed[firstTriangle + 27] == GeometryReflectionModelSourceCompiler.MODEL_SOURCE_FLAG,
                "captured model UV/geometry is present in the final BVH packet");

        String shader = Files.readString(Path.of(
                "src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryReflectionShader.java"));
        require(shader.contains("return metallumGeometrySampleV2(uv,du,dv)")
                        && shader.contains("sampleNearest(u_BlockTex")
                        && shader.contains("textureGrad(metallumChestAtlasV1"),
                "flag-zero model material samples the live block atlas while the chest-atlas route remains separate");
    }

    private static void verifyDirectTextureModelReachesBvh() {
        String rendererMixin;
        String captureSource;
        try {
            rendererMixin = Files.readString(Path.of(
                    "src/main/java/com/metallum/mixin/render/GeometryReflectionModelFeatureRendererMixin.java"));
            captureSource = Files.readString(Path.of(
                    "src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryReflectionModelCapture.java"));
        } catch (Exception failure) {
            throw new AssertionError("shared model renderer source is readable", failure);
        }
        require(rendererMixin.contains("@Mixin(ModelFeatureRenderer.class)")
                        && rendererMixin.contains("method = \"prepareModel\"")
                        && rendererMixin.contains("TextureAtlasSprite;wrap")
                        && rendererMixin.contains("Model;renderToBuffer")
                        && rendererMixin.contains("GeometryReflectionModelCapture.wrap(consumer)")
                        && !rendererMixin.contains("EntityType"),
                "capture attaches to the standard model emission seam without a type allowlist");
        require(captureSource.contains("System.getProperty(\"metallum.geometryReflection.models\", \"true\")")
                        && captureSource.contains("compatibleSamplerDescriptors(declaredKey, textureKey)")
                        && captureSource.contains("declaredSampler != null && declaredKey == null")
                        && captureSource.contains("sampler.getAddressModeU()")
                        && captureSource.contains("sampler.getMaxAnisotropy()"),
                "model capture defaults on; null uses the texture sampler, explicit descriptors match fully, and unknown explicit samplers fail closed");
        String compilerSource;
        String gpuResources;
        String encoderSource;
        try {
            compilerSource = Files.readString(Path.of(
                    "src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryReflectionModelSourceCompiler.java"));
            gpuResources = Files.readString(Path.of(
                    "src/main/java/com/metallum/client/metal/render/GeometryReflectionGpuResources.java"));
            encoderSource = Files.readString(Path.of(
                    "src/main/java/com/metallum/client/metal/render/MetalCommandEncoder.java"));
        } catch (Exception failure) {
            throw new AssertionError("material packet and resource lifetime sources are readable", failure);
        }
        require(compilerSource.contains("Objects.equals(selectedDirectTextureId, source.textureId())")
                        && gpuResources.contains("next.modelTextureId()"),
                "one packet material ID is enforced again at BVH composition");
        require(gpuResources.contains("cached.view().texture().isClosed()")
                        && encoderSource.contains("awaitSubmitCompletion(currentSubmitIndex - MAX_SUBMITS_IN_FLIGHT")
                        && encoderSource.contains("destroyQueue.rotate()"),
                "closed borrowed textures fail closed and native release waits behind in-flight submits");
        long section = SectionPos.asLong(2, 3, 4);
        var direct = source("direct-skin", section, "mod:entity/skin", triangle());
        float[][] compiled = GeometryReflectionModelSourceCompiler.forSection(List.of(direct), section,
                1, 2, 3, direct.textureId(), 4);
        require(compiled.length == 1 && compiled[0][12] == .125f && compiled[0][13] == .25f
                        && (int)compiled[0][27] == (ChestReflectionBindingAbi.ATLAS_FLAG | GeometryReflectionModelSourceCompiler.MODEL_SOURCE_FLAG),
                "direct texture UVs reach the BVH unchanged with the borrowed binding-5 flag");
        require(direct.materialSlot() == 0 && "mod:entity/skin".equals(direct.textureId()),
                "one direct texture is pinned as the packet material");
        var otherDirect = source("direct-other", section, "mod:entity/other", translatedTriangle());
        float[][] selectedOnly = GeometryReflectionModelSourceCompiler.forSection(List.of(direct, otherDirect),
                section, 1, 2, 3, direct.textureId(), 4);
        require(selectedOnly.length == 1 && selectedOnly[0][0] == 17f,
                "a second direct texture ID is omitted rather than sampled with the selected packet texture");
        require(GeometryReflectionModelSourceCompiler.forSection(List.of(direct), section, 1, 2, 3, null, 4).length == 0,
                "a direct texture source is excluded if its packet has no matching texture identity");
        require(GeometryReflectionModelMaterialPolicy.supports(64, 64)
                        && !GeometryReflectionModelMaterialPolicy.supports(0, 64)
                        && !GeometryReflectionModelMaterialPolicy.supports(8193, 64),
                "direct texture dimensions have a positive, fixed upper bound");
    }

    private static void verifyBoundedTwoLayerEntityTextureArray() throws Exception {
        long section = SectionPos.asLong(2, 3, 4);
        var zebra = source("owner-z", section, "mod:zebra", triangle());
        var alpha = source("owner-a", section, "mod:alpha", translatedTriangle());
        List<GeometryReflectionEntityTextureArray.Material> selected =
                GeometryReflectionEntityTextureArray.select(List.of(zebra.material(), alpha.material()), 2);
        require(selected.size() == 2 && "mod:alpha".equals(selected.get(0).textureId())
                        && "mod:zebra".equals(selected.get(1).textureId()),
                "two standard model textures with matching dimensions, mips and sampler state receive stable layers");
        int alphaLayer = selected.indexOf(selected.stream().filter(value -> value.textureId().equals("mod:alpha"))
                .findFirst().orElseThrow());
        int zebraLayer = selected.indexOf(selected.stream().filter(value -> value.textureId().equals("mod:zebra"))
                .findFirst().orElseThrow());
        float[][] alphaBefore = alpha.triangleData();
        float[][] zebraBefore = zebra.triangleData();
        float[][] packed = GeometryReflectionModelSourceCompiler.forSection(List.of(
                        alpha.withMaterialSlot(alphaLayer), zebra.withMaterialSlot(zebraLayer)),
                section, 1, 2, 3, selected, true, 4);
        require(packed.length == 2 && (((int)packed[0][27] & GeometryReflectionEntityTextureArray.ARRAY_SOURCE_FLAG) != 0)
                        && GeometryReflectionEntityTextureArray.triangleLayer((int)packed[1][27]) == zebraLayer,
                "the BVH packet tags direct texture triangles with their selected array layer");
        require(java.util.Arrays.deepEquals(alphaBefore, alpha.triangleData())
                        && java.util.Arrays.deepEquals(zebraBefore, zebra.triangleData()),
                "transforms and array tags must leave cached poses unchanged");
        float[][] next = GeometryReflectionModelSourceCompiler.forSection(List.of(
                        alpha.withMaterialSlot(alphaLayer), zebra.withMaterialSlot(zebraLayer)),
                section, 1, 2, 3, selected, true, 4);
        require(java.util.Arrays.deepEquals(packed, next) && packed[0] != next[0] && packed[1] != next[1],
                "reusing a pose must reproduce the same independently owned triangles");
        var incompatible = new GeometryReflectionEntityTextureArray.Material("mod:large", 1024, 64, 1,
                "same", 1, new Object());
        require(GeometryReflectionEntityTextureArray.select(List.of(zebra.material(), incompatible), 2).size() == 1,
                "oversized or shape-incompatible textures are omitted from the fixed two-layer budget");

        require(GeometryReflectionEntityTextureArray.TEXTURE_SLOT == 16
                        && GeometryReflectionEntityTextureArray.SAMPLER_SLOT == 0
                        && ChestReflectionBindingAbi.TEXTURE_SLOT == 5,
                "entity textures use an independent texture slot and sampler slot while chest stays at slot 5");
        String originalMsl = "texture2d_array<float> metallumEntityTextureArrayV1 [[texture(16)]]; "
                + "sampler metallumEntityTextureArrayV1Smplr [[sampler(16)]];";
        String reboundMsl = GeometryReflectionEntityTextureArray.rebindExternalSampler(originalMsl);
        require(reboundMsl.contains("[[texture(16)]]") && reboundMsl.contains("[[sampler(0)]]")
                        && !reboundMsl.contains("[[sampler(16)]]"),
                "MSL keeps the texture at slot 16 and rebinds its sampler independently");
        boolean rejectsCollision = false;
        try {
            GeometryReflectionEntityTextureArray.rebindExternalSampler(originalMsl
                    + " sampler another [[sampler(0)]];");
        } catch (IllegalStateException expected) {
            rejectsCollision = true;
        }
        require(rejectsCollision, "MSL sampler-slot collisions fail closed");

        String shader = Files.readString(Path.of(
                "src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryReflectionShader.java"));
        String capture = Files.readString(Path.of(
                "src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryReflectionModelCapture.java"));
        String scene = Files.readString(Path.of(
                "src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryReflectionScene.java"));
        String uploads = Files.readString(Path.of(
                "src/main/java/com/metallum/client/metal/render/GeometryReflectionGpuResources.java"));
        String encoder = Files.readString(Path.of(
                "src/main/java/com/metallum/client/metal/render/MetalCommandEncoder.java"));
        String chestSources = Files.readString(Path.of(
                "src/main/java/com/metallum/client/lighting/reflection/geometry/ChestReflectionSources.java"));
        int arrayBranch = shader.indexOf("if ((int(flags) & 512) != 0)");
        int directBranch = arrayBranch < 0 ? -1 : shader.indexOf("if ((int(flags) & 8) != 0)", arrayBranch);
        require(shader.contains("layout(binding = 5) uniform sampler2D metallumChestAtlasV1;")
                        && shader.contains("layout(binding = 16) uniform sampler2DArray metallumEntityTextureArrayV1;")
                        && chestSources.contains("directEntityTexturesActive()\n"
                                + "                && !GeometryReflectionModelCapture.entityTextureArrayEnabled()")
                        && arrayBranch >= 0 && directBranch > arrayBranch,
                "array sampling precedes direct-material fallback and keeps chest sources available at slot 5");
        require(uploads.contains("commands.copyTextureToTextureSlice(source.texture(), entityTextureArray, mip, 0, layer)")
                        && uploads.contains("ensureTransparentEntityArray(commands, true)")
                        && arrayUploadEndsBeforeRenderEncoder(encoder),
                "array updates copy mips into layers before render encoders and fail to transparent without changing block bindings");
        require(uploads.contains("GeometryReflectionModelCapture.entityTextureArrayEnabled()")
                        && GeometryReflectionModelCapture.entityTextureArrayEnabled()
                                == (Boolean.parseBoolean(System.getProperty("metallum.geometryReflection.models", "true"))
                                    && Boolean.parseBoolean(System.getProperty("metallum.geometryReflection.entityTextureArray", "true"))),
                "array uploads follow the selected texture-array mode");
        require(!shader.contains("case \"entity-hit\" ->")
                        && !shader.contains("withEntityTextureHitDebug")
                        && !capture.contains("OWNER_DIAGNOSTIC")
                        && !capture.contains("MODEL_SUBMIT_DIAGNOSTIC")
                        && !scene.contains("ENTITY_PACKET_DIAGNOSTIC"),
                "experimental texture arrays remain opt-in and model capture ships without scene-specific diagnostics");
    }

    private static boolean arrayUploadEndsBeforeRenderEncoder(String encoder) {
        int upload = encoder.indexOf("prepareGeometryReflectionEntityTextureArrayUploads(this)");
        int endBlit = upload < 0 ? -1 : encoder.indexOf("endEncoder();", upload);
        int renderEncoder = encoder.indexOf("activeCommandBuffer.makeRenderCommandEncoder", upload);
        return upload >= 0 && endBlit > upload && renderEncoder > endBlit;
    }

    private static void verifyOwnerCoverageAndStableTies() {
        var a0 = material("mod:a", 64, 64);
        var a1 = material("mod:a", 64, 64);
        var a2 = material("mod:a", 64, 64);
        var b0 = material("mod:b", 64, 64);
        var c0 = material("mod:c", 64, 32);
        var c1 = material("mod:c", 64, 32);
        var c2 = material("mod:c", 64, 32);
        var c3 = material("mod:c", 64, 32);
        List<GeometryReflectionEntityTextureArray.Material> owners = List.of(a0, a1, a2, b0, c0, c1, c2, c3);
        List<GeometryReflectionEntityTextureArray.Material> twoLayers =
                GeometryReflectionEntityTextureArray.select(owners, 2);
        require(twoLayers.size() == 2 && twoLayers.get(0).textureId().equals("mod:a")
                        && twoLayers.get(1).textureId().equals("mod:b"),
                "two-layer selection maximizes represented owners before layer count and stable ID tie-breaks");
        List<GeometryReflectionEntityTextureArray.Material> reversed =
                GeometryReflectionEntityTextureArray.select(new java.util.ArrayList<>(owners.reversed()), 2);
        require(reversed.stream().map(GeometryReflectionEntityTextureArray.Material::textureId).toList()
                        .equals(twoLayers.stream().map(GeometryReflectionEntityTextureArray.Material::textureId).toList()),
                "texture selection is independent of renderer submission order");
        List<GeometryReflectionEntityTextureArray.Material> oneLayer =
                GeometryReflectionEntityTextureArray.select(owners, 1);
        require(oneLayer.size() == 1 && oneLayer.get(0).textureId().equals("mod:c"),
                "single-layer fallback keeps the texture with the most owner records");
        List<GeometryReflectionEntityTextureArray.Material> tied = GeometryReflectionEntityTextureArray.select(
                List.of(material("mod:z", 64, 64), material("mod:a", 64, 64),
                        material("mod:z", 64, 64), material("mod:a", 64, 64)), 2);
        require(tied.size() == 2 && tied.get(0).textureId().equals("mod:a")
                        && tied.get(1).textureId().equals("mod:z"),
                "equal owner coverage uses lexicographic texture IDs as a stable tie-break");
        require(GeometryReflectionEntityTextureArray.select(owners, 2, "mod:b").equals(List.of(b0, a0))
                        && GeometryReflectionEntityTextureArray.select(owners, 1, "mod:b").equals(List.of(b0))
                        && GeometryReflectionEntityTextureArray.select(owners, 2, "mod:absent").equals(twoLayers),
                "an eligible local skin keeps slot zero regardless of mob coverage or layer budget");
    }

    private static GeometryReflectionEntityTextureArray.Material material(String id, int width, int height) {
        return new GeometryReflectionEntityTextureArray.Material(id, width, height, 1,
                "linear/repeat/mip", 1, new Object());
    }

    private static void verifyMixedDynamicEntityTextureArray() {
        String sampler = "REPEAT/REPEAT/NEAREST/NEAREST/1/0x0.0p0/Never/temporalMipBias=false";
        var player = new GeometryReflectionEntityTextureArray.Material("player", 64, 64, 1, sampler, 1, new Object());
        var pig = new GeometryReflectionEntityTextureArray.Material("pig", 32, 32, 1, sampler, 1, new Object());
        var sheep = new GeometryReflectionEntityTextureArray.Material("sheep", 64, 32, 1, sampler, 1, new Object());
        var golem = new GeometryReflectionEntityTextureArray.Material("golem", 128, 128, 1, sampler, 1, new Object());
        var wrongSampler = new GeometryReflectionEntityTextureArray.Material("linear", 64, 64, 1,
                sampler.replace("NEAREST", "LINEAR"), 1, new Object());
        var mipmapped = new GeometryReflectionEntityTextureArray.Material("mipped", 64, 64, 2, sampler, 1, new Object());
        var candidates = List.of(sheep, wrongSampler, pig, player, mipmapped, golem);
        var dynamic = GeometryReflectionEntityTextureArray.selectDynamic(candidates, player.textureId());
        require(dynamic.equals(List.of(player, golem, pig, sheep)),
                "four vanilla logical extents coexist and local player retains slot zero");
        require(GeometryReflectionEntityTextureArray.select(candidates, 2, player.textureId()).equals(List.of(player)),
                "legacy selection continues to enforce complete texture shape");
        var otherMips = new GeometryReflectionEntityTextureArray.Material("other-mipped", 64, 64, 2,
                sampler, 1, new Object());
        require(GeometryReflectionEntityTextureArray.selectDynamic(List.of(otherMips, player, mipmapped),
                mipmapped.textureId()).equals(List.of(mipmapped, otherMips)),
                "same-shape mipmapped layers retain hardware sampling");
        for (int layer = 0; layer < dynamic.size(); layer++) {
            int flags = (int) GeometryReflectionEntityTextureArray.markTriangle(triangle()[0], layer)[27];
            require(GeometryReflectionEntityTextureArray.triangleLayer(flags) == layer,
                    "all four texture flags roundtrip through the packed float ABI");
        }

        float[] words = new float[GeometryReflectionBvh.HEADER_VECTORS * 4];
        var packet = new GeometryReflectionDynamicModels.Packet(words, player.textureId(), dynamic);
        GeometryReflectionDynamicModels.writeLayerMetadata(packet, 0b1111, 128, 128);
        require(words[8] == 15 && words[12] == 64 && words[13] == 64 && words[16] == 0
                        && words[20] == 32 && words[21] == 32 && words[24] == 64 && words[25] == 32,
                "the mask and four logical extents fit inside the unused dynamic coverage header");
        GeometryReflectionDynamicModels.writeLayerMetadata(packet, 0b0001, 128, 128);
        require(words[8] == 1 && words[12] == 64 && words[13] == 64 && words[20] == 0 && words[24] == 0,
                "a retained layer uses the bound array extent and masked layers lose their metadata");
        GeometryReflectionDynamicModels.writeLayerMetadata(packet, 0b0001, 64, 64);
        require(words[12] == 0 && words[13] == 0, "full-width layer uses the unchanged hardware sampler");
    }

    private static void verifyMultipartDynamicOwner() {
        long section = SectionPos.asLong(2, 3, 4);
        String sampler = "REPEAT/REPEAT/NEAREST/NEAREST/1/0x0.0p0/Never/temporalMipBias=false";
        var player = directPart("player", "player/skin", section, 64, 64, sampler, triangle());
        var pig = directPart("pig", "pig/skin", section, 32, 32, sampler, triangle());
        var sheep = directPart("sheep", "sheep/skin", section, 64, 32, sampler, triangle());
        var wool = directPart("sheep", "sheep/wool", section, 64, 32, sampler, translatedTriangle());
        var golem = directPart("golem", "golem/skin", section, 128, 128, sampler, triangle());
        var owners = List.of(List.of(player.material()), List.of(pig.material()),
                List.of(sheep.material(), wool.material()));
        var selected = selectDynamicTestMaterials(owners, player.textureId());
        require(selected.equals(List.of(player.material(), pig.material(), sheep.material(), wool.material())),
                "a sheep's base and wool coexist with player and pig within the four-layer cap");

        var sources = List.of(player.withMaterialSlot(0).asLocalPlayer(), pig.withMaterialSlot(1),
                sheep.withMaterialSlot(2), wool.withMaterialSlot(3));
        var frame = new GeometryReflectionModelCapture.Snapshot(8, new Object(), sources, 4, 0, 0, 8);
        var packet = GeometryReflectionDynamicModels.build(frame, 32, 48, 64);
        require(packet != null && packet.packed()[6] == 4f && packet.materials().equals(selected),
                "one same-frame dynamic packet contains both geometry parts of the same owner");
        int mask = 0;
        int first = (int) packet.packed()[5] * 4;
        for (int triangle = 0; triangle < 4; triangle++) {
            int flags = (int) packet.packed()[first + triangle * 36 + 27];
            mask |= 1 << GeometryReflectionEntityTextureArray.triangleLayer(flags);
        }
        require(mask == 15, "all four model triangles carry independently addressable materials");
        require(GeometryReflectionModelSourceCache.withoutOwner(sources, "sheep", "entity:")
                        .equals(sources.subList(0, 2)),
                "despawning the owner revokes its base and wool together");

        var crowded = List.of(List.of(player.material()), List.of(pig.material()), List.of(golem.material()),
                List.of(sheep.material(), wool.material()));
        var expanded = selectDynamicTestMaterials(crowded, player.textureId());
        require(expanded.equals(List.of(player.material(), golem.material(), pig.material(), sheep.material(), wool.material())),
                "five textures retain all owners and the local player stays in slot zero");
        var missingWool = GeometryReflectionDynamicModels.build(frame, 32, 48, 64, selected, 0b0111);
        require(missingWool != null && missingWool.packed()[6] == 2f,
                "a GPU copy miss for wool hides all parts of the same owner while preserving the player and pig");

        var wrongWool = directPart("sheep", "sheep/wool", section, 64, 32,
                sampler.replace("NEAREST", "LINEAR"), triangle());
        var incompatible = List.of(List.of(player.material()), List.of(pig.material()),
                List.of(sheep.material(), wrongWool.material()));
        require(selectDynamicTestMaterials(incompatible, player.textureId())
                        .equals(List.of(player.material(), pig.material())),
                "an incompatible wool sampler cannot publish a bare sheep as a complete owner");
    }

    private static void verifySixteenLayerMaterialBudget() {
        String sampler = "REPEAT/REPEAT/NEAREST/NEAREST/1/0x0.0p0/Never/temporalMipBias=false";
        var player = new GeometryReflectionEntityTextureArray.Material("player", 64, 64, 1, sampler, 1, new Object());
        var small = new ArrayList<GeometryReflectionEntityTextureArray.Material>();
        small.add(player);
        for (int layer = 1; layer < 16; layer++) {
            small.add(new GeometryReflectionEntityTextureArray.Material("small-" + layer, 128, 64, 1,
                    sampler, 1, new Object()));
        }
        var layers = GeometryReflectionEntityTextureArray.selectDynamic(small, player.textureId());
        require(layers.size() == 16 && layers.getFirst().equals(player)
                        && GeometryReflectionEntityTextureArray.dynamicArraySlices(1) == 2
                        && GeometryReflectionEntityTextureArray.dynamicArraySlices(2) == 2
                        && GeometryReflectionEntityTextureArray.dynamicArraySlices(3) == 4
                        && GeometryReflectionEntityTextureArray.dynamicArraySlices(5) == 8
                        && GeometryReflectionEntityTextureArray.dynamicArraySlices(9) == 16
                        && GeometryReflectionEntityTextureArray.dynamicArraySlices(16) == 16,
                "only the dynamic array grows from two physical slices to sixteen");
        int originalFlags = ChestReflectionBindingAbi.ATLAS_FLAG | ChestReflectionBindingAbi.CULL_FLAG
                | GeometryReflectionModelSourceCompiler.MODEL_SOURCE_FLAG
                | GeometryReflectionModelSourceCompiler.LOCAL_PLAYER_SOURCE_FLAG;
        float[] geometry = triangle()[0];
        geometry[27] = geometry[31] = geometry[35] = originalFlags;
        for (int layer = 0; layer < layers.size(); layer++) {
            float[] marked = GeometryReflectionEntityTextureArray.markTriangle(geometry, layer);
            for (int corner = 0; corner < 3; corner++) {
                int flags = (int)marked[27 + 4 * corner];
                require((flags & originalFlags) == originalFlags
                                && GeometryReflectionEntityTextureArray.triangleLayer(flags) == layer,
                        "all 16 layers preserve the triangle, model and local-player flags");
                if (layer < 4) require(flags == (originalFlags | GeometryReflectionEntityTextureArray.ARRAY_SOURCE_FLAG
                                | (layer << GeometryReflectionEntityTextureArray.LAYER_SHIFT)),
                        "the legacy lower layer bits remain byte-for-byte identical");
            }
        }

        if (GeometryReflectionDynamicModels.active()) {
            float[] header = new float[GeometryReflectionBvh.HEADER_VECTORS * 4];
            var packet = new GeometryReflectionDynamicModels.Packet(header, player.textureId(), layers);
            GeometryReflectionDynamicModels.writeLayerMetadata(packet, 0xffff, 128, 128);
            int lastExtent = (GeometryReflectionDynamicModels.LAYER_EXTENT_HEADER_VECTOR + 15) * 4;
            require(header[8] == 65535f && header[12] == 64f && header[13] == 64f
                            && header[lastExtent] == 128f && header[lastExtent + 1] == 64f
                            && lastExtent + 1 < GeometryReflectionBvh.HEADER_VECTORS * 4,
                    "the exact sixteen-bit mask and all extents fit within the existing dynamic header");
        }

        var nearest = new ArrayList<GeometryReflectionEntityTextureArray.Material>();
        for (int i = 0; i < 7; i++) {
            nearest.add(new GeometryReflectionEntityTextureArray.Material("near-" + i, 512, 512, 1,
                    sampler, 1, new Object()));
        }
        var distant = new GeometryReflectionEntityTextureArray.Material("distant", 64, 64, 1,
                sampler, 1, new Object());
        var chosen = selectDynamicTestMaterials(List.of(List.of(player), nearest, List.of(distant)), player.textureId());
        require(chosen.size() == 8 && chosen.containsAll(nearest) && !chosen.contains(distant)
                        && GeometryReflectionEntityTextureArray.dynamicArrayBytes(512, 512, 8, 1)
                                == GeometryReflectionEntityTextureArray.MAX_DYNAMIC_ARRAY_SLOT_BYTES
                        && GeometryReflectionEntityTextureArray.dynamicArrayBytes(512, 512, 8, 2)
                                > GeometryReflectionEntityTextureArray.MAX_DYNAMIC_ARRAY_SLOT_BYTES,
                "actual mip and physical powers of two enforce allocation while a distant mob cannot evict a nearby owner");
    }

    private static void verifyDirectPacketParity() {
        GeometryReflectionBvh.ModelScratch scratch = new GeometryReflectionBvh.ModelScratch();
        java.util.Random random = new java.util.Random(264);
        float[] lastPacket = null, lastExpected = null;
        long section = SectionPos.asLong(-17, 3, 12);
        boolean[] known = new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS];
        for (int count : new int[] {128, 1, 13, 4, 127, 128, 3}) {
            List<GeometryReflectionModelCapture.Source> models = new ArrayList<>();
            for (int layer = 0; layer < 16; layer++) {
                float[][] rows = new float[count][36];
                for (float[] row : rows) {
                    for (int i = 0; i < 36; i++) row[i] = random.nextFloat();
                    row[0] = -0.0f;
                    row[27] = row[31] = row[35] = 3;
                }
                var model = directPart("owner" + layer, "texture" + layer, section, 64, 64, "sampler", rows)
                        .withMaterialSlot(layer);
                models.add(layer == 0 ? model.asLocalPlayer() : model);
            }
            var frame = new GeometryReflectionModelCapture.Snapshot(2, new Object(), models,
                    count * 16, 0, 0, 3);
            var materials = GeometryReflectionDynamicModels.materials(frame);
            // Use the independent, copying section compiler as a reference for flags and layer encoding.
            float[][] compiled = GeometryReflectionModelSourceCompiler.forSection(models, section,
                    -19, 2, 13, materials, true, 2048);
            float[] expected = GeometryReflectionBvh.build(compiled, -304, 32, 208, known, 3);
            float[][] retained = models.getFirst().triangleData();
            var packet = GeometryReflectionDynamicModels.buildForUpload(frame, -304, 32, 208, materials, 0xffff, scratch);
            require(packet != null && scratch.usedFloats() == expected.length
                            && java.util.Arrays.equals(packet.packed(), 0, scratch.usedFloats(), expected, 0, expected.length),
                    "scratch and direct model packing must preserve every node and triangle lane");
            require(java.util.Arrays.deepEquals(retained, models.getFirst().triangleData()),
                    "direct packing must not write into the captured pose");
            require(java.util.Arrays.equals(lastPacket, lastExpected), "scratch must not alias the previous packet");
            lastPacket = GeometryReflectionDynamicModels.build(frame, -304, 32, 208, materials, 0xffff).packed();
            java.util.Arrays.fill(packet.packed(), Float.NaN);
            lastExpected = expected;
        }
    }

    private static void verifyResidentSliceModelPose() {
        long section = SectionPos.asLong(2, 3, 4);
        String sampler = "REPEAT/REPEAT/NEAREST/NEAREST/1/0x0.0p0/Never/temporalMipBias=false";
        var removed = directPart("gone", "old/skin", section, 64, 64, sampler, triangle());
        var player = directPart("player", "player/skin", section, 64, 64, sampler, triangle());
        var sheep = directPart("sheep", "sheep/skin", section, 64, 32, sampler, triangle());
        float[][] posedWool = triangle();
        for (float[] part : posedWool) {
            for (int corner = 0; corner < 3; corner++) part[corner * 4] += 3f;
        }
        var wool = directPart("sheep", "sheep/wool", section, 64, 32, sampler, posedWool);
        var pig = directPart("pig", "pig/skin", section, 32, 32, sampler, triangle());
        var resident = List.of(removed.material(), sheep.material(), wool.material(), player.material());
        // Replace the pose, change the local source request order, and add a texture for which
        // the native array has no writable destination yet.
        var current = new GeometryReflectionModelCapture.Snapshot(9, new Object(),
                List.of(player.withMaterialSlot(0).asLocalPlayer(), pig.withMaterialSlot(1),
                        wool.withMaterialSlot(3), sheep.withMaterialSlot(4)), 4, 0, 0, 9);
        var packet = GeometryReflectionDynamicModels.build(current, 32, 48, 64, resident, 0b1110);
        require(packet != null && packet.packed()[6] == 3f,
                "an unavailable new pig texture leaves all three existing same-frame geometry parts in the packet");
        GeometryReflectionDynamicModels.writeLayerMetadata(packet, 0b1110, 128, 128);
        require(packet.packed()[16] == 64f && packet.packed()[17] == 32f
                        && packet.packed()[24] == 64f && packet.packed()[25] == 64f,
                "logical extents follow the physical wool and player array slices");
        int mask = 0;
        int first = (int)packet.packed()[5] * 4;
        for (int triangle = 0; triangle < 3; triangle++) {
            int start = first + triangle * 36;
            int layer = GeometryReflectionEntityTextureArray.triangleLayer((int)packet.packed()[start + 27]);
            mask |= 1 << layer;
            if (layer == 2) require(packet.packed()[start] == 4f,
                    "compacting wanted slots cannot reuse a previous wool pose");
        }
        require(mask == 0b1110, "every draw flag refers to the physical resident slice");
        var reload = directPart("sheep", "sheep/wool", section, 64, 32, sampler, triangle());
        var reloaded = new GeometryReflectionModelCapture.Snapshot(10, current.worldIdentity(),
                List.of(player.withMaterialSlot(0).asLocalPlayer(), sheep.withMaterialSlot(1),
                        reload.withMaterialSlot(2)), 3, 0, 0, 10);
        var withoutSheep = GeometryReflectionDynamicModels.build(reloaded, 32, 48, 64, resident, 0b1111);
        require(withoutSheep != null && withoutSheep.packed()[6] == 1f,
                "all old resident slices can be ready while a changed wool identity invalidates the entire sheep");
    }

    private static List<GeometryReflectionEntityTextureArray.Material> selectDynamicTestMaterials(
            List<List<GeometryReflectionEntityTextureArray.Material>> materials, String preferred) {
        return GeometryReflectionEntityTextureArray.selectDynamicOwners(materials.stream()
                .map(owner -> new GeometryReflectionEntityTextureArray.OwnerBudget(owner, 1)).toList(), preferred).materials();
    }

    private static void verifyEightOwnerTriangleBudget() {
        String sampler = "REPEAT/REPEAT/NEAREST/NEAREST/1/0x0.0p0/Never/temporalMipBias=false";
        var materials = new ArrayList<GeometryReflectionEntityTextureArray.Material>();
        for (int i = 0; i < 8; i++) {
            materials.add(new GeometryReflectionEntityTextureArray.Material("owner-" + i, 64, 64, 1,
                    sampler, 1, new Object()));
        }
        var ordinary = materials.stream().map(owner ->
                new GeometryReflectionEntityTextureArray.OwnerBudget(List.of(owner), 200)).toList();
        var all = GeometryReflectionEntityTextureArray.selectDynamicOwners(ordinary, materials.getFirst().textureId());
        require(all.ownerMask() == 0xff && all.materials().equals(materials),
                "eight ordinary owners fit their exact materials and geometry under the existing GPU budgets");

        int[] triangles = {144, 512, 512, 512, 512, 100, 200, 250};
        var pressure = new ArrayList<GeometryReflectionEntityTextureArray.OwnerBudget>();
        for (int i = 0; i < triangles.length; i++) {
            pressure.add(new GeometryReflectionEntityTextureArray.OwnerBudget(List.of(materials.get(i)), triangles[i]));
        }
        var closest = GeometryReflectionEntityTextureArray.selectDynamicOwners(pressure, materials.getFirst().textureId());
        require(closest.ownerMask() == 0b01101111
                        && closest.materials().equals(List.of(materials.get(0), materials.get(1), materials.get(2),
                                materials.get(3), materials.get(5), materials.get(6)))
                        && GeometryReflectionModelCapture.MAX_TRIANGLES_PER_FRAME == 2048,
                "a budget miss skips a whole owner and keeps the player plus the nearest owners that fit");
    }

    private static GeometryReflectionModelCapture.Source directPart(String owner, String texture, long section,
            int width, int height, String sampler, float[][] triangles) {
        return new GeometryReflectionModelCapture.Source(owner, "entity:" + owner, section, "entity", 8,
                triangles, texture, width, height, 1, sampler, 1, new Object(), -1);
    }

    private static void verifyEntityTextureArrayShaderRewrite() throws Exception {
        var templateField = GeometryReflectionShader.class.getDeclaredField("QUERY");
        templateField.setAccessible(true);
        String template = (String) templateField.get(null);
        String rewritten = GeometryReflectionShader.withEntityTextureArray(template, true);
        String arrayBranch = "if ((int(flags) & 512) != 0)";
        String chestBranch = "if ((int(flags) & 8) != 0)";
        int arrayAt = rewritten.indexOf(arrayBranch);
        int chestAt = rewritten.indexOf(chestBranch);
        require(rewritten.contains("layout(binding = 16) uniform sampler2DArray metallumEntityTextureArrayV1;")
                        && arrayAt >= 0 && chestAt > arrayAt
                        && count(rewritten, arrayBranch) == count(rewritten, chestBranch),
                "the actual geometry query gets array sampling before every chest sampling body");
        require(GeometryReflectionShader.withEntityTextureArray(rewritten, true).equals(rewritten),
                "entity-array shader rewriting is idempotent across repeated shader installation");
        require(count(rewritten, "texelFetch(metallumEntityTextureArrayV1,ivec3(texel, layer), 0)") == 2
                        && rewritten.contains("min(ivec2(fract(uv) * vec2(logicalExtent)), logicalExtent - 1)")
                        && rewritten.contains("textureGrad(metallumEntityTextureArrayV1,vec3(uv, float(layer)),du,dv)")
                        && rewritten.contains("textureLod(metallumEntityTextureArrayV1,vec3(uv, float(layer)),0.0)"),
                "both samplers address the original padded-layer texel and retain hardware sampling for exact extents");
    }

    private static int count(String text, String needle) {
        return text.split(java.util.regex.Pattern.quote(needle), -1).length - 1;
    }

    private static void verifyCurrentPoseWithoutTerrainWorker() throws Exception {
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        scene.suspend();
        Object world = new Object();
        long left = SectionPos.asLong(-1, 2, 0);
        long right = SectionPos.asLong(0, 2, 0);
        var workerPaused = new java.util.concurrent.CountDownLatch(1);
        var releaseWorker = new java.util.concurrent.CountDownLatch(1);
        try {
            scene.camera(world, 0, 32, 0);
            scene.beforeSourceBuildCompletionForTests = () -> {
                workerPaused.countDown();
                try {
                    releaseWorker.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            };
            scene.knownEmpty(world, SectionPos.asLong(0, 2, 1));
            require(workerPaused.await(5, java.util.concurrent.TimeUnit.SECONDS), "terrain build pauses");
            long terrainGeneration = scene.generation();

            float[][] leftTriangles = triangle();
            for (int corner = 0; corner < 3; corner++) leftTriangles[0][corner * 4] += 14f;
            var playerBefore = source("local-player", left, "mod:skin/player", leftTriangles).asLocalPlayer();
            var playerAfter = source("local-player", right, "mod:skin/player", triangle()).asLocalPlayer();
            var before = new GeometryReflectionModelCapture.Snapshot(101, world, List.of(playerBefore), 1, 0, 0, 101);
            var after = new GeometryReflectionModelCapture.Snapshot(102, world, List.of(playerAfter), 1, 0, 0, 102);
            scene.modelSources(before);
            var beforePacket = GeometryReflectionDynamicModels.build(before, -64, 0, -64);
            scene.modelSources(after);
            var afterPacket = GeometryReflectionDynamicModels.build(after, -64, 0, -64);
            require(scene.generation() == terrainGeneration && workerPaused.getCount() == 0 && releaseWorker.getCount() == 1,
                    "moving the player updates independently of blocked terrain work");
            require(beforePacket != null && afterPacket != null && beforePacket.packed()[6] == 1
                            && afterPacket.packed()[6] == 1,
                    "the current owner is present exactly once without a terrain page for either owner section");
            int beforeStart = (int) beforePacket.packed()[5] * 4;
            int afterStart = (int) afterPacket.packed()[5] * 4;
            require(beforePacket.packed()[beforeStart] == 63f && afterPacket.packed()[afterStart] == 65f
                            && afterPacket.packed()[afterStart + 1] == 34f,
                    "crossing a section boundary publishes precisely the current world pose in packet coordinates");
            var rebasedPacket = GeometryReflectionDynamicModels.build(after, -48, 16, -64);
            int rebasedStart = (int) rebasedPacket.packed()[5] * 4;
            require(rebasedPacket.packed()[0] == -48f && rebasedPacket.packed()[1] == 16f
                            && rebasedPacket.packed()[6] == 1f
                            && rebasedPacket.packed()[rebasedStart] - 48f == afterPacket.packed()[afterStart] - 64f
                            && rebasedPacket.packed()[rebasedStart + 1] + 16f == afterPacket.packed()[afterStart + 1],
                    "rebasing terrain storage preserves the same posed world-space vertices without duplication");
            int playerFlags = GeometryReflectionModelSourceCompiler.LOCAL_PLAYER_SOURCE_FLAG
                    | GeometryReflectionEntityTextureArray.ARRAY_SOURCE_FLAG;
            require(((int) afterPacket.packed()[afterStart + 27] & playerFlags) == playerFlags
                            && afterPacket.materials().getFirst().textureId().equals("mod:skin/player"),
                    "the moving triangle retains local-player identity and its own skin");
            var removed = new GeometryReflectionModelCapture.Snapshot(103, world, List.of(), 0, 0, 0, 103);
            scene.modelSources(removed);
            require(GeometryReflectionDynamicModels.build(removed, -64, 0, -64) == null
                            && scene.generation() == terrainGeneration,
                    "removal publishes an empty model layer while terrain remains unchanged");
        } finally {
            scene.beforeSourceBuildCompletionForTests = null;
            releaseWorker.countDown();
            scene.suspend();
            scene.worker.submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    private static void verifyIndependentModelShaderContract() throws Exception {
        String shader = Files.readString(Path.of(
                "src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryReflectionShader.java"));
        String gpu = Files.readString(Path.of(
                "src/main/java/com/metallum/client/metal/render/GeometryReflectionGpuResources.java"));
        int skip = shader.indexOf("if ((modelMask & modelBit) != 0) continue;");
        int unknown = shader.indexOf("if ((sourceFlags & 32) != 0)", skip);
        int sampling = shader.indexOf("metallumGeometrySourceSampleV3(uvLight.xy", skip);
        require(skip >= 0 && unknown > skip && sampling > unknown,
                "suppression skips model records before unknown blockers and texture sampling");
        require(gpu.contains("modelSuppressionMask==currentModelSuppressionMask")
                        && gpu.contains("guardSlots.findWritableSlot(currentGuard)")
                        && gpu.contains("guardSlots.retire(retired)")
                        && gpu.contains("|| currentModelSuppressionMask != 0")
                        && gpu.contains("scene.presentedModelSuppressionMask(currentGeneration)"),
                "suppression changes use retired guard slots and revoke unsupported laboratory captures");
    }

    private static void verifyRemovedOwnerInvalidation() {
        long section = SectionPos.asLong(0, 0, 0);
        var oldSource = source("owner", section, triangle());
        var movedSource = source("owner", section, translatedTriangle());
        require(!GeometryReflectionScene.removedModelOwner(List.of(oldSource), List.of(movedSource)),
                "geometry refresh for a still-live owner is not treated as despawn");
        require(GeometryReflectionScene.removedModelOwner(List.of(oldSource), List.of()),
                "owner disappearance triggers immediate presentation invalidation");
    }

    private static void verifyModelLifecyclePreservesTerrainEpochs() throws Exception {
        String scene = Files.readString(Path.of(
                "src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryReflectionScene.java"));
        require(scene.contains("clearPresentation(reason == HardInvalidationReason.MODEL_SOURCE_LIFECYCLE)")
                        && scene.contains("if (!preserveTerrainProvenance)")
                        && scene.contains("sourceEpochs.clear(); sourceMutationCauses.clear();"),
                "model-owner invalidation revokes the presented packet while preserving accepted terrain epochs");
    }

    private static void verifyArrayKeepsChestSourcesEnabled() throws Exception {
        String scene = Files.readString(Path.of(
                "src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryReflectionScene.java"));
        String chests = Files.readString(Path.of(
                "src/main/java/com/metallum/client/lighting/reflection/geometry/ChestReflectionSources.java"));
        require(scene.contains("if (nextDirectMode && !GeometryReflectionModelCapture.entityTextureArrayEnabled())")
                        && chests.contains("directEntityTexturesActive()\n"
                                + "                && !GeometryReflectionModelCapture.entityTextureArrayEnabled()"),
                "the array path keeps chest source capture active while legacy binding-5 mode suspends it");
    }

    private static void verifyRuntimeLifecycleHooks() throws Exception {
        String entityMixin = Files.readString(Path.of("src/main/java/com/metallum/mixin/render/EntityMixin.java"));
        String levelMixin = Files.readString(Path.of("src/main/java/com/metallum/mixin/render/LevelRendererMixin.java"));
        String mixinConfig = Files.readString(Path.of("src/main/resources/metallum.mixins.json"));
        String reloadMixin = Files.readString(Path.of(
                "src/main/java/com/metallum/mixin/lighting/GeometryReflectionReloadMixin.java"));
        String capture = Files.readString(Path.of(
                "src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryReflectionModelCapture.java"));
        require(entityMixin.contains("method = \"remove\"")
                        && entityMixin.contains("GeometryReflectionModelCapture.invalidateEntity")
                        && capture.contains("level.getEntity(uuid)")
                        && capture.contains("ownerExists(current.world, entry.getKey())"),
                "despawn, world identity and loaded entity existence retire owners independently of render submissions");
        String dispatcherMixin = Files.readString(Path.of(
                "src/main/java/com/metallum/mixin/render/GeometryReflectionFeatureDispatcherMixin.java"));
        int beginCapture = dispatcherMixin.indexOf("GeometryReflectionModelCapture.beginFrame(submits, camera.pos)");
        int endCapture = dispatcherMixin.indexOf("GeometryReflectionModelCapture.endFrame()");
        require(dispatcherMixin.contains("@Mixin(LevelRenderer.class)")
                        && dispatcherMixin.contains("@WrapOperation(method = \"render\"")
                        && dispatcherMixin.contains("FeatureRenderDispatcher;prepareFrame(")
                        && dispatcherMixin.contains("finally")
                        && dispatcherMixin.contains("level.getEntities(minecraft.player, field,")
                        && dispatcherMixin.contains("dispatcher.extractEntity(entity, tick)")
                        && dispatcherMixin.contains("GeometryReflectionModelCapture.missingCurrentPoses()")
                        && !dispatcherMixin.contains("@Mixin(FeatureRenderDispatcher.class)")
                        && beginCapture >= 0 && endCapture > beginCapture
                        && mixinConfig.contains("render.GeometryReflectionFeatureDispatcherMixin")
                        && !levelMixin.contains("GeometryReflectionModelCapture.beginFrame(")
                        && !levelMixin.contains("GeometryReflectionModelCapture.endFrame()")
                        && reloadMixin.contains("GeometryReflectionModelCapture.invalidateForReload()"),
                "world-only capture encloses vanilla model emission without hand/screen overwrite, and reload retires stale sources");
    }

    private static void verifyModelSourceIsComposedByScene() throws Exception {
        String gpuResources = Files.readString(Path.of(
                "src/main/java/com/metallum/client/metal/render/GeometryReflectionGpuResources.java"));
        int materialPublish = gpuResources.indexOf("modelTextureIds[free] = next.modelTextureId();");
        int packetPublish = gpuResources.indexOf("current = free; currentGeneration = next.generation();");
        require(materialPublish >= 0 && packetPublish > materialPublish
                        && gpuResources.contains("resolveBoundMaterial()")
                        && gpuResources.contains("material.valid()"),
                "direct texture identity follows its free packet slot and missing textures fail closed");
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        scene.suspend();
        Object world = new Object();
        long section = SectionPos.asLong(0, 0, 0);
        try {
            scene.camera(world, 0, 0, 0);
            GeometryReflectionModelCapture.Source model = source("scene-owner", section,
                    "mod:entity/skin", triangle());
            scene.modelSources(new GeometryReflectionModelCapture.Snapshot(1, world,
                    List.of(model), 1, 0, 0, 1));
            scene.knownEmpty(world, section);
            long deadline = System.nanoTime() + 5_000_000_000L;
            GeometryReflectionScene.Snapshot packet = null;
            while (System.nanoTime() < deadline) {
                packet = scene.uploadable();
                if (packet != null && packet.generation() == scene.generation()) break;
                Thread.sleep(1);
            }
            require(packet != null && packet.generation() == scene.generation()
                            && packet.outputTriangles() == 1 && packet.sourceTriangles() == 1
                            && "mod:entity/skin".equals(packet.modelTextureId()),
                    "the asynchronous scene builder includes the generic model alongside its accepted section");
            int first = (int) packet.packed()[5] * 4;
            require(packet.packed()[first + 12] == .125f
                            && ((int)packet.packed()[first + 27] & (ChestReflectionBindingAbi.ATLAS_FLAG
                                | GeometryReflectionModelSourceCompiler.MODEL_SOURCE_FLAG))
                                == (ChestReflectionBindingAbi.ATLAS_FLAG | GeometryReflectionModelSourceCompiler.MODEL_SOURCE_FLAG),
                    "final scene packet preserves direct UV and binding-5 material route");
            require(scene.acknowledgePresentation(packet), "generic model scene packet receives an atomic CPU ACK");
            float[][] movedTriangles = triangle();
            for (float[] tri : movedTriangles) for (int corner = 0; corner < 3; corner++) tri[corner * 4] += .25f;
            var movedModel = source("scene-owner", section, "mod:entity/skin", movedTriangles);
            scene.modelSources(new GeometryReflectionModelCapture.Snapshot(2, world,
                    List.of(movedModel), 1, 0, 0, 2));
            if (GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL
                    && GeometryReflectionModelCapture.entityTextureArrayEnabled())
                require(scene.presentationValid(packet.generation()) && scene.presentedModelSuppressionMask(packet.generation()) == 0,
                        "pose-only revision keeps acknowledged models visible until replacement");
            long movedDeadline = System.nanoTime() + 2_000_000_000L;
            GeometryReflectionScene.Snapshot moved = null;
            while (System.nanoTime() < movedDeadline) {
                moved = scene.uploadable();
                if (moved != null && moved.generation() == scene.generation()) break;
                Thread.sleep(1);
            }
            require(moved != null && moved.generation() == scene.generation()
                            && moved.generation() > packet.generation(),
                    "moving a model rebuilds a new packet after an acknowledged terrain packet");
            int movedFirst = (int) moved.packed()[5] * 4;
            require(Math.abs(moved.packed()[movedFirst] - packet.packed()[first] - .25f) < .0001f,
                    "rebuilt packet contains the moved model's actual geometry");
            require(scene.acknowledgePresentation(moved), "moved packet receives presentation ACK");
            GeometryReflectionRegionalProtection previousGuard = scene.regionalProtection(moved.generation());
            scene.modelSources(new GeometryReflectionModelCapture.Snapshot(3, world,
                    List.of(), 0, 0, 0, 3));
            if (GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL
                    && GeometryReflectionModelCapture.entityTextureArrayEnabled()) {
                require(scene.presentationValid(moved.generation()) && scene.presentedModelSuppressionMask(moved.generation()) != 0,
                        "owner removal hides obsolete models while retaining the certified terrain packet");
                require(!scene.regionalModelDecisionCurrent(previousGuard, moved.generation(), 0),
                        "guard captured before owner removal cannot certify an unsuppressed layer");
            } else {
                require(!scene.presentationValid(moved.generation()),
                        "legacy model removal hard-invalidates its shared material packet");
            }
        } finally {
            scene.suspend();
        }
    }

    private static GeometryReflectionModelCapture.Source source(String owner, long section, float[][] triangles) {
        return source(owner, section, TextureAtlas.LOCATION_BLOCKS.toString(), triangles);
    }

    private static GeometryReflectionModelCapture.Source source(String owner, long section,
            String atlas, float[][] triangles) {
        if (!TextureAtlas.LOCATION_BLOCKS.toString().equals(atlas))
        {
            float[][] textured = new float[triangles.length][];
            for (int i = 0; i < triangles.length; i++) {
                textured[i] = triangles[i].clone();
                for (int corner = 0; corner < 3; corner++)
                    textured[i][27 + corner * 4] = ChestReflectionBindingAbi.ATLAS_FLAG;
            }
            return new GeometryReflectionModelCapture.Source(owner, "entity:minecraft:cow", section,
                    "entity", 1, textured, atlas, 64, 64, 0);
        }
        return new GeometryReflectionModelCapture.Source(owner, "entity:minecraft:cow", section,
                atlas, 1, triangles);
    }

    private static float[][] triangle() {
        float[] triangle = new float[36];
        float[][] positions = {{1, 2, 3}, {2, 2, 3}, {1, 3, 3}};
        float[][] uv = {{.125f, .25f}, {.5f, .25f}, {.125f, .75f}};
        for (int corner = 0; corner < 3; corner++) {
            int lane = corner * 4;
            triangle[lane] = positions[corner][0];
            triangle[lane + 1] = positions[corner][1];
            triangle[lane + 2] = positions[corner][2];
            triangle[12 + lane] = uv[corner][0];
            triangle[13 + lane] = uv[corner][1];
            triangle[24 + lane] = 1f;
            triangle[25 + lane] = 1f;
            triangle[26 + lane] = 1f;
            triangle[27 + lane] = 0f;
        }
        triangle[3] = .1f;
        return new float[][] {triangle};
    }

    private static float[][] translatedTriangle() {
        float[][] copy = triangle();
        copy[0][0] += 1f;
        return copy;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
