package com.metallum.client.material.labpbr;

import com.metallum.Metallum;
import com.metallum.mixin.render.SpriteContentsImageAccess;
import com.metallum.mixin.material.labpbr.TextureAtlasSpritePaddingAccessor;
import com.metallum.mixin.material.labpbr.TextureAtlasSpriteInvoker;
import com.metallum.mixin.material.labpbr.TextureAtlasSpritesAccessor;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.metadata.animation.AnimationMetadataSection;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import net.minecraft.client.resources.metadata.texture.TextureMetadataSection;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceMetadata;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Owns two GPU block-atlas companions. The atlases reuse the exact stitched block sprite
 * positions, dimensions, padding and mip count, so the block atlas UVs sample their matching
 * material texels. They are rebuilt only during block-atlas resource reloads.
 */
public final class LabPbrAtlasRegistry {
    private static final String PREFIX = "textures/";
    private static final String PNG = ".png";
    private static final Identifier NORMAL_ATLAS_ID = Identifier.fromNamespaceAndPath("metallum", "labpbr_normal");
    private static final Identifier SPECULAR_ATLAS_ID = Identifier.fromNamespaceAndPath("metallum", "labpbr_specular");

    @Nullable private static TextureAtlas normalAtlas;
    @Nullable private static TextureAtlas specularAtlas;
    @Nullable private static AtlasBindings neutralBindings;
    @Nullable private static AtlasBindings materialBindings;
    @Nullable private static GpuTextureView baseTextureView;
    @Nullable private static TextureAtlas lastSourceAtlas;
    private static SpriteLoader.@Nullable Preparations lastSourcePrep;
    private static volatile Set<Identifier> defaultSssSprites = Set.of();
    private static int mappedSprites;
    private static volatile Set<Identifier> authoredEmissionSprites = Set.of();

    public record AtlasBindings(TextureAtlas normal, TextureAtlas specular) {}

    private LabPbrAtlasRegistry() {}

    /** Called from the render-thread tail of TextureAtlas.upload. */
    public static synchronized void onBlockAtlasUploaded(TextureAtlas source, SpriteLoader.Preparations sourcePrep) {
        if (!TextureAtlas.LOCATION_BLOCKS.equals(source.location())) return;
        lastSourceAtlas = source;
        lastSourcePrep = sourcePrep;
        closePublished();
        AtlasBindings neutral = ensureNeutralAtlases();
        baseTextureView = source.getTextureView();
        ResourceManager manager = Minecraft.getInstance().getResourceManager();
        Map<String, Integer> packPriority = packPriority(manager);
        Map<Identifier, TextureAtlasSprite> normalSprites = new HashMap<>();
        Map<Identifier, TextureAtlasSprite> specularSprites = new HashMap<>();
        List<SpriteContents> ownedNormalContents = new ArrayList<>();
        List<SpriteContents> ownedSpecularContents = new ArrayList<>();
        Set<Identifier> authoredEmissive = new java.util.HashSet<>();
        TextureAtlas nextNormal = null;
        TextureAtlas nextSpecular = null;
        boolean normalAtlasOwnsContents = false;
        boolean specularAtlasOwnsContents = false;
        Map<Identifier, Sidecar> loadedNormals = new HashMap<>();
        Map<Identifier, Sidecar> loadedSpeculars = new HashMap<>();
        // A declaration belongs to a pack. Read it once per reload, including failures.
        Map<String, Boolean> packFormats = new HashMap<>();
        int mapped = 0;
        Set<Identifier> sssFallbacks = ThinSssConfig.activeForThisRun()
                ? defaultSssSprites : Set.of();
        int fallbackCount = 0;
        try {
            // Decode only existing maps first; a vanilla reload needs no per-sprite
            // neutral images or mip chains beyond the persistent 1x1 binding pair.
            for (Map.Entry<Identifier, TextureAtlasSprite> entry : sourcePrep.regions().entrySet()) {
                Identifier baseId = entry.getKey();
                TextureAtlasSprite base = entry.getValue();
                Resource baseResource = manager.getResource(textureResourceId(baseId)).orElse(null);
                Sidecar normal = loadSidecar(manager, baseId, "_n", base, baseResource, packPriority, packFormats);
                if (normal != null) {
                    loadedNormals.put(baseId, normal);
                    ownedNormalContents.add(normal.contents());
                }
                Sidecar specular = loadSidecar(manager, baseId, "_s", base, baseResource, packPriority, packFormats);
                if (specular != null) {
                    loadedSpeculars.put(baseId, specular);
                    ownedSpecularContents.add(specular.contents());
                    if (containsAuthoredEmission(specular.contents())) authoredEmissive.add(baseId);
                }
                if (normal != null || specular != null) mapped++;
            }
            for (Identifier id : sourcePrep.regions().keySet()) {
                if (sssFallbacks.contains(id) && !loadedSpeculars.containsKey(id)) fallbackCount++;
            }
            LabPbrAtlasBuildPlan buildPlan = LabPbrAtlasBuildPlan.resolve(
                    mapped, fallbackCount, ThinSssConfig.activeForThisRun());
            long neutralPairBytes = 2L * LabPbrAtlasBuildPlan.estimateRgba8MipBytes(1, 1, 0);
            long normalAtlasBytes = buildPlan.fullNormalAtlas()
                    ? LabPbrAtlasBuildPlan.estimateRgba8MipBytes(
                            sourcePrep.width(), sourcePrep.height(), sourcePrep.mipLevel())
                    : 0L;
            long specularAtlasBytes = buildPlan.fullSpecularAtlas()
                    ? LabPbrAtlasBuildPlan.estimateRgba8MipBytes(
                            sourcePrep.width(), sourcePrep.height(), sourcePrep.mipLevel())
                    : 0L;
            long estimatedPublishedGpuBytes = Math.addExact(
                    neutralPairBytes, Math.addExact(normalAtlasBytes, specularAtlasBytes));
            if (!buildPlan.fullNormalAtlas() && !buildPlan.fullSpecularAtlas()) {
                Metallum.LOGGER.info("LabPBR: no compatible block maps; using neutral bindings and existing material fallback; estimated published RGBA8 companion bytes={}",
                        estimatedPublishedGpuBytes);
                return;
            }
            for (Map.Entry<Identifier, TextureAtlasSprite> entry : sourcePrep.regions().entrySet()) {
                Identifier baseId = entry.getKey();
                TextureAtlasSprite base = entry.getValue();
                Sidecar normal = loadedNormals.get(baseId);
                Sidecar specular = loadedSpeculars.get(baseId);
                boolean hasNormal = normal != null;
                boolean hasSpecular = specular != null;
                int marker = LabPbrFormat.presenceAlpha(hasNormal, hasSpecular);

                if (normal != null) {
                    NativeImage normalImage = ((SpriteContentsImageAccess) (Object) normal.contents())
                            .metallum$getOriginalImage();
                    for (int y = 0; y < normalImage.getHeight(); y++) for (int x = 0; x < normalImage.getWidth(); x++) {
                        normalImage.setPixel(x, y, normalImage.getPixel(x, y) & 0x00ffffff | marker << 24);
                    }
                }

                if (buildPlan.fullNormalAtlas()) {
                    SpriteContents normalContents = hasNormal
                            ? normal.contents()
                            : neutralContents(baseId, base.contents().width(), base.contents().height(), true, marker);
                    if (!hasNormal) ownedNormalContents.add(normalContents);
                    LabPbrMipmaps.generate(normalContents, sourcePrep.mipLevel(), LabPbrMipmaps.Kind.NORMAL);
                    int x = base.getX();
                    int y = base.getY();
                    int padding = ((TextureAtlasSpritePaddingAccessor) (Object) base).metallum$getPadding();
                    normalSprites.put(baseId, TextureAtlasSpriteInvoker.metallum$create(
                            NORMAL_ATLAS_ID, normalContents, sourcePrep.width(), sourcePrep.height(), x, y, padding));
                }
                SpriteContents specularContents = hasSpecular
                        ? specular.contents()
                        : neutralContents(baseId, base.contents().width(), base.contents().height(), false, marker,
                                LabPbrFormat.useDefaultSssFallback(hasSpecular, sssFallbacks.contains(baseId))
                                        ? LabPbrFormat.SSS_LAST_CODE : 0);
                if (!hasSpecular) ownedSpecularContents.add(specularContents);
                if (buildPlan.fullSpecularAtlas()) {
                    if (hasSpecular) {
                        LabPbrMipmaps.generate(specularContents, sourcePrep.mipLevel(), LabPbrMipmaps.Kind.SPECULAR);
                    } else {
                        LabPbrMipmaps.generateNeutralSpecular(specularContents, sourcePrep.mipLevel());
                    }

                    int x = base.getX();
                    int y = base.getY();
                    int padding = ((TextureAtlasSpritePaddingAccessor) (Object) base).metallum$getPadding();
                    specularSprites.put(baseId, TextureAtlasSpriteInvoker.metallum$create(
                            SPECULAR_ATLAS_ID, specularContents, sourcePrep.width(), sourcePrep.height(), x, y, padding));
                }
            }

            if (buildPlan.fullNormalAtlas()) {
                nextNormal = new TextureAtlas(NORMAL_ATLAS_ID);
                nextNormal.upload(preparations(sourcePrep, normalSprites));
                normalAtlasOwnsContents = true;
            }
            if (buildPlan.fullSpecularAtlas()) {
                nextSpecular = new TextureAtlas(SPECULAR_ATLAS_ID);
                nextSpecular.upload(preparations(sourcePrep, specularSprites));
                specularAtlasOwnsContents = true;
            }
            AtlasBindings bindings = nextSpecular == null ? null
                    : new AtlasBindings(nextNormal == null ? neutral.normal() : nextNormal, nextSpecular);
            normalAtlas = nextNormal;
            specularAtlas = nextSpecular;
            materialBindings = bindings;
            mappedSprites = mapped;
            authoredEmissionSprites = Set.copyOf(authoredEmissive);
            Metallum.LOGGER.info("Loaded LabPBR companion atlases for {} mapped sprites and {} default SSS sprites; estimated published RGBA8 companion bytes={} at {}x{} mip {}; normal={}, specular={}, persistent neutral pair={}",
                    mappedSprites, fallbackCount, estimatedPublishedGpuBytes, sourcePrep.width(), sourcePrep.height(),
                    sourcePrep.mipLevel(),
                    normalAtlasBytes, specularAtlasBytes, neutralPairBytes);
        } catch (RuntimeException failure) {
            boolean normalSpritesOwned = atlasHasSprites(nextNormal);
            boolean specularSpritesOwned = atlasHasSprites(nextSpecular);
            if (nextNormal != null) try { nextNormal.close(); } catch (RuntimeException ignored) {}
            if (nextSpecular != null) try { nextSpecular.close(); } catch (RuntimeException ignored) {}
            normalAtlasOwnsContents |= normalSpritesOwned;
            specularAtlasOwnsContents |= specularSpritesOwned;
            if (!normalAtlasOwnsContents) closeContents(ownedNormalContents);
            if (!specularAtlasOwnsContents) closeContents(ownedSpecularContents);
            mappedSprites = 0;
            Metallum.LOGGER.warn("Could not rebuild LabPBR block atlases; material fallback remains active", failure);
        } catch (Error failure) {
            boolean normalSpritesOwned = atlasHasSprites(nextNormal);
            boolean specularSpritesOwned = atlasHasSprites(nextSpecular);
            if (nextNormal != null) try { nextNormal.close(); } catch (RuntimeException ignored) {}
            if (nextSpecular != null) try { nextSpecular.close(); } catch (RuntimeException ignored) {}
            normalAtlasOwnsContents |= normalSpritesOwned;
            specularAtlasOwnsContents |= specularSpritesOwned;
            if (!normalAtlasOwnsContents) closeContents(ownedNormalContents);
            if (!specularAtlasOwnsContents) closeContents(ownedSpecularContents);
            throw failure;
        }
    }

    private static boolean atlasHasSprites(@Nullable TextureAtlas atlas) {
        if (atlas == null) return false;
        List<TextureAtlasSprite> sprites = ((TextureAtlasSpritesAccessor) (Object) atlas).metallum$getSprites();
        return sprites != null && !sprites.isEmpty();
    }

    private static void closeContents(List<SpriteContents> contents) {
        for (SpriteContents value : contents) try { value.close(); } catch (RuntimeException ignored) {}
    }

    private static void clearBlockAtlas() {
        closePublished();
        lastSourceAtlas = null;
        lastSourcePrep = null;
        defaultSssSprites = Set.of();
    }

    /** The neutral bindings belong to the render device and survive block-atlas turnover. */
    public static synchronized void closeDeviceResources() {
        clearBlockAtlas();
        AtlasBindings neutral = neutralBindings;
        neutralBindings = null;
        if (neutral != null) {
            neutral.normal().close();
            neutral.specular().close();
        }
    }

    /** Ignores a late close from an older atlas after a newer generation has already uploaded. */
    public static synchronized void onBlockAtlasClosed(TextureAtlas source) {
        if (lastSourceAtlas == source) clearBlockAtlas();
    }

    /** Updates the generation-scoped fallback set without scanning or allocating textures. */
    public static synchronized void setDefaultSssSprites(Set<Identifier> sprites) {
        defaultSssSprites = Set.copyOf(sprites);
    }

    /** Rebuilds current companion atlases from the retained stitch preparation on the render thread. */
    public static synchronized void rebuildForDefaultSssSprites(Set<Identifier> sprites) {
        defaultSssSprites = Set.copyOf(sprites);
        TextureAtlas source = lastSourceAtlas;
        SpriteLoader.Preparations prep = lastSourcePrep;
        if (source != null && prep != null && ThinSssConfig.activeForThisRun()) {
            onBlockAtlasUploaded(source, prep);
        }
    }

    /** Called immediately after the real block atlas advances its animation clocks. */
    public static void tickBlockAtlasAnimations() {
        TextureAtlas normal = normalAtlas;
        TextureAtlas specular = specularAtlas;
        if (normal != null) normal.cycleAnimationFrames();
        if (specular != null) specular.cycleAnimationFrames();
    }

    @Nullable public static GpuTextureView baseTextureView() { return baseTextureView; }
    private static boolean matchesBase(@Nullable GpuTextureView view) {
        GpuTextureView expected = baseTextureView;
        return view != null && expected != null && view.texture() == expected.texture();
    }
    /** A draw uses one complete pair. A missing or stale generation samples neutral blue=0. */
    public static AtlasBindings bindingsFor(@Nullable GpuTextureView base) {
        AtlasBindings material = materialBindings;
        if (material != null && matchesBase(base)) return material;
        AtlasBindings neutral = neutralBindings;
        if (neutral == null) throw new IllegalStateException("LabPBR device bindings are not initialized");
        return neutral;
    }
    public static int mappedSpriteCount() { return mappedSprites; }
    /** Safe for Sodium worker threads: reads one immutable snapshot published on atlas reload. */
    public static boolean hasAuthoredEmission(Identifier sprite) {
        return authoredEmissionSprites.contains(sprite);
    }
    public static Set<Identifier> authoredEmissionSprites() { return authoredEmissionSprites; }
    private static void closePublished() {
        TextureAtlas oldNormal = normalAtlas;
        TextureAtlas oldSpecular = specularAtlas;
        normalAtlas = null;
        specularAtlas = null;
        materialBindings = null;
        baseTextureView = null;
        mappedSprites = 0;
        authoredEmissionSprites = Set.of();
        if (oldNormal != null) oldNormal.close();
        if (oldSpecular != null) oldSpecular.close();
    }

    private static AtlasBindings ensureNeutralAtlases() {
        if (neutralBindings != null) return neutralBindings;
        TextureAtlas nextNormal = null;
        TextureAtlas nextSpecular = null;
        try {
            nextNormal = singleSpriteAtlas(Identifier.fromNamespaceAndPath("metallum", "labpbr_neutral_normal"),
                    neutralContents(MissingTextureAtlasSprite.getLocation(), 1, 1, true, 0));
            nextSpecular = singleSpriteAtlas(Identifier.fromNamespaceAndPath("metallum", "labpbr_neutral_specular"),
                    neutralContents(MissingTextureAtlasSprite.getLocation(), 1, 1, false, 0));
            neutralBindings = new AtlasBindings(nextNormal, nextSpecular);
            return neutralBindings;
        } catch (RuntimeException | Error failure) {
            if (nextNormal != null) try { nextNormal.close(); } catch (RuntimeException ignored) {}
            if (nextSpecular != null) try { nextSpecular.close(); } catch (RuntimeException ignored) {}
            throw failure;
        }
    }

    private static TextureAtlas singleSpriteAtlas(Identifier atlasId, SpriteContents contents) {
        TextureAtlas atlas = new TextureAtlas(atlasId);
        TextureAtlasSprite sprite = TextureAtlasSpriteInvoker.metallum$create(atlasId, contents, 1, 1, 0, 0, 0);
        SpriteLoader.Preparations preparation = new SpriteLoader.Preparations(1, 1, 0, sprite,
                Map.of(contents.name(), sprite), CompletableFuture.completedFuture(null));
        try {
            atlas.upload(preparation);
            return atlas;
        } catch (RuntimeException failure) {
            boolean ownsContents = atlasHasSprites(atlas);
            atlas.close();
            if (!ownsContents) contents.close();
            throw failure;
        } catch (Error failure) {
            boolean ownsContents = atlasHasSprites(atlas);
            atlas.close();
            if (!ownsContents) contents.close();
            throw failure;
        }
    }

    private static SpriteLoader.Preparations preparations(
            SpriteLoader.Preparations source, Map<Identifier, TextureAtlasSprite> regions) {
        TextureAtlasSprite missing = regions.get(MissingTextureAtlasSprite.getLocation());
        if (missing == null) throw new IllegalStateException("LabPBR companion atlas is missing the required missing-texture sprite");
        return new SpriteLoader.Preparations(source.width(), source.height(), source.mipLevel(), missing,
                Map.copyOf(regions), CompletableFuture.completedFuture(null));
    }

    private static boolean containsAuthoredEmission(SpriteContents contents) {
        NativeImage image = ((SpriteContentsImageAccess) (Object) contents).metallum$getOriginalImage();
        for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
            int emission = image.getPixel(x, y) >>> 24 & 0xff;
            if (emission >= 1 && emission <= 254) return true;
        }
        return false;
    }

    private static SpriteContents neutralContents(Identifier id, int width, int height, boolean normal, int marker) {
        return neutralContents(id, width, height, normal, marker, 0);
    }

    private static SpriteContents neutralContents(
            Identifier id, int width, int height, boolean normal, int marker, int sssBlue) {
        NativeImage image = new NativeImage(NativeImage.Format.RGBA, width, height, true);
        int pixel = normal
                ? (marker << 24) | (128 << 16) | (128 << 8) | 255
                : (255 << 24) | (sssBlue & 0xff); // 255 remains the no-emission sentinel; B carries only SSS fallback.
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) image.setPixel(x, y, pixel);
        return new SpriteContents(id, new FrameSize(width, height), image);
    }

    @Nullable
    private static Sidecar loadSidecar(ResourceManager manager, Identifier baseId, String suffix,
                                       TextureAtlasSprite base, @Nullable Resource baseResource,
                                       Map<String, Integer> packPriority, Map<String, Boolean> packFormats) {
        Identifier mapId = baseId.withPath(baseId.getPath() + suffix);
        Resource resource = manager.getResource(textureResourceId(mapId)).orElse(null);
        if (resource == null || baseResource == null
                || !LabPbrFormat.hasAtLeastBasePriority(baseResource.sourcePackId(), resource.sourcePackId(),
                packPriority.getOrDefault(baseResource.sourcePackId(), -1),
                packPriority.getOrDefault(resource.sourcePackId(), -1))
                || !packFormats.computeIfAbsent(resource.sourcePackId(), id -> acceptsPackFormat(manager, id))) return null;

        NativeImage image = null;
        try (InputStream stream = resource.open()) {
            image = NativeImage.read(stream);
            ResourceMetadata metadata = resource.metadata();
            Optional<AnimationMetadataSection> animation = metadata.getSection(AnimationMetadataSection.TYPE);
            Optional<AnimationMetadataSection> baseAnimation = baseResource.metadata().getSection(AnimationMetadataSection.TYPE);
            Optional<TextureMetadataSection> texture = metadata.getSection(TextureMetadataSection.TYPE);
            int imageWidth = image.getWidth();
            int imageHeight = image.getHeight();
            NativeImage baseImage = ((SpriteContentsImageAccess) (Object) base.contents()).metallum$getOriginalImage();
            FrameSize baseFrame = baseAnimation.isPresent()
                    ? baseAnimation.get().calculateFrameSize(baseImage.getWidth(), baseImage.getHeight())
                    : new FrameSize(baseImage.getWidth(), baseImage.getHeight());
            NativeImage alignedImage;
            if (baseAnimation.isEmpty()) {
                if (animation.isPresent()) return null;
                alignedImage = LabPbrTextureResampler.resizeStatic(image, baseFrame.width(), baseFrame.height());
                animation = Optional.empty();
            } else {
                int targetColumns = baseImage.getWidth() / baseFrame.width();
                int targetRows = baseImage.getHeight() / baseFrame.height();
                if (animation.isPresent()) {
                    AnimationMetadataSection mapAnimation = animation.get();
                    AnimationMetadataSection baseSequence = baseAnimation.get();
                    if (!sameAnimationSequence(mapAnimation, baseSequence)) return null;
                    FrameSize sourceFrame = mapAnimation.calculateFrameSize(imageWidth, imageHeight);
                    alignedImage = LabPbrTextureResampler.remapFrames(image, sourceFrame.width(), sourceFrame.height(),
                            baseFrame.width(), baseFrame.height(), targetColumns, targetRows);
                } else if (LabPbrTextureResampler.isProportionalSheet(
                        imageWidth, imageHeight, baseImage.getWidth(), baseImage.getHeight(), targetColumns, targetRows)) {
                    int sourceFrameWidth = imageWidth / targetColumns;
                    int sourceFrameHeight = imageHeight / targetRows;
                    alignedImage = LabPbrTextureResampler.remapFrames(image, sourceFrameWidth, sourceFrameHeight,
                            baseFrame.width(), baseFrame.height(), targetColumns, targetRows);
                } else {
                    // No animation metadata and no proportional sheet geometry means one static
                    // material image; scale it once and repeat it for each base frame.
                    alignedImage = LabPbrTextureResampler.repeatStatic(image, baseFrame.width(), baseFrame.height(),
                            targetColumns, targetRows);
                }
                animation = baseAnimation;
            }
            NativeImage decodedImage = image;
            image = alignedImage;
            decodedImage.close();
            FrameSize frame = baseFrame;
            // Linear interpolation between encoded material IDs can invent a metal code or
            // change the 255 no-emission sentinel. Companion maps therefore step between the
            // exact base animation frames, while retaining its frame indices and durations.
            if (animation.isPresent() && animation.get().interpolatedFrames()) {
                AnimationMetadataSection sourceAnimation = animation.get();
                animation = Optional.of(new AnimationMetadataSection(sourceAnimation.frames(),
                        sourceAnimation.frameWidth(), sourceAnimation.frameHeight(),
                        sourceAnimation.defaultFrameTime(), false));
            }
            if ("_n".equals(suffix)) {
                int marker = LabPbrFormat.NORMAL_PRESENT;
                for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                    image.setPixel(x, y, image.getPixel(x, y) & 0x00ffffff | marker << 24);
                }
            }
            SpriteContents contents = new SpriteContents(mapId, frame, image, animation, List.of(), texture);
            image = null;
            return new Sidecar(contents);
        } catch (IOException | RuntimeException failure) {
            Metallum.LOGGER.warn("Could not read LabPBR sidecar {}", mapId, failure);
            return null;
        } finally {
            if (image != null) image.close();
        }
    }

    private static boolean sameAnimationSequence(AnimationMetadataSection map, AnimationMetadataSection base) {
        return map.defaultFrameTime() == base.defaultFrameTime() && map.frames().equals(base.frames());
    }

    private static boolean acceptsPackFormat(ResourceManager manager, String sourcePackId) {
        Identifier propertiesId = Identifier.fromNamespaceAndPath("minecraft", "optifine/texture.properties");
        Resource propertiesResource = manager.getResourceStack(propertiesId).stream()
                .filter(r -> sourcePackId.equals(r.sourcePackId())).findFirst().orElse(null);
        return propertiesResource == null || readPackFormat(propertiesResource, sourcePackId);
    }

    static boolean readPackFormat(Resource propertiesResource, String sourcePackId) {
        Properties properties = new Properties();
        try (var reader = propertiesResource.openAsReader()) {
            properties.load(reader);
        } catch (IOException | IllegalArgumentException failure) {
            Metallum.LOGGER.warn("Could not read LabPBR declaration from pack {}", sourcePackId, failure);
            return false;
        }
        return LabPbrFormat.acceptsTextureProperties(properties);
    }

    private static Map<String, Integer> packPriority(ResourceManager manager) {
        Map<String, Integer> result = new HashMap<>();
        List<PackResources> packs = manager.listPacks().toList();
        for (int i = 0; i < packs.size(); i++) result.put(packs.get(i).packId(), i);
        return result;
    }

    private static Identifier textureResourceId(Identifier spriteId) {
        return spriteId.withPath(PREFIX + spriteId.getPath() + PNG);
    }

    private record Sidecar(SpriteContents contents) {}
}
