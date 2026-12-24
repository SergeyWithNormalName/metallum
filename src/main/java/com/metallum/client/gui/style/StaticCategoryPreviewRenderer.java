package com.metallum.client.gui.style;

import com.metallum.client.renderer.style.AtmosphereProfile;
import com.metallum.client.renderer.style.CelestialLightingProfile;
import com.metallum.client.renderer.style.ColorGradingProfile;
import com.metallum.client.renderer.style.ContextOverrideProfile;
import com.metallum.client.renderer.style.CubeLut;
import com.metallum.client.renderer.style.LinearColor;
import com.metallum.client.renderer.style.LutRegistry;
import com.metallum.client.renderer.style.StyleContext;
import com.metallum.client.renderer.style.VisualStyleProfile;
import com.metallum.client.renderer.style.WaterStyleProfile;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * MVP preview renderer displaying category- and condition-specific 16:9 PNG scenes
 * overlaid with lightweight live atmospheric/lighting tint feedback from the active {@link StyleDraft}.
 */
public final class StaticCategoryPreviewRenderer implements StylePreviewRenderer {
    private static final int SOURCE_WIDTH = 320;
    private static final int SOURCE_HEIGHT = 180;
    private final Map<Identifier, Boolean> resourceAvailabilityCache = new ConcurrentHashMap<>();
    private final float[] lutSampleScratch = new float[3];

    @Override
    public void render(
            final GuiGraphicsExtractor graphics,
            final int x,
            final int y,
            final int width,
            final int height,
            final StyleCategory category,
            final PreviewCondition condition,
            final StyleDraft draft,
            final float partialTick
    ) {
        render(graphics, x, y, width, height, category, condition, draft, CompareState.OFF, partialTick);
    }

    @Override
    public void render(
            final GuiGraphicsExtractor graphics,
            final int x,
            final int y,
            final int width,
            final int height,
            final StyleCategory category,
            final PreviewCondition condition,
            final StyleDraft draft,
            final CompareState compare,
            final float partialTick
    ) {
        if (width <= 2 || height <= 2) {
            return;
        }
        CompareState safeCompare = compare != null ? compare : CompareState.OFF;
        Identifier texture = resolveTexture(category, condition);
        if (texture != null) {
            graphics.blit(
                    RenderPipelines.GUI_TEXTURED,
                    texture,
                    x, y,
                    0.0F, 0.0F,
                    width, height,
                    SOURCE_WIDTH, SOURCE_HEIGHT,
                    SOURCE_WIDTH, SOURCE_HEIGHT
            );
        } else {
            drawFallbackGradient(graphics, x, y, width, height, condition);
        }

        applyDraftVisualFeedback(graphics, x, y, width, height, category, condition, draft);

        // Crisp 1px vanilla frame + compact bottom-left fallback badge (hidden when split-screen compare labels are shown)
        graphics.outline(x, y, width, height, 0x90FFFFFF);
        Font font = Minecraft.getInstance().font;
        if (!safeCompare.enabled() && font != null && width >= 96 && height >= 48) {
            Component badge = Component.translatable("metallum.presets.preview.badge");
            int badgeWidth = Math.min(width - 8, font.width(badge) + 8);
            int badgeX = x + 4;
            int badgeY = y + height - font.lineHeight - 6;
            graphics.fill(badgeX, badgeY, badgeX + badgeWidth, badgeY + font.lineHeight + 3, 0x88000000);
            graphics.text(font, badge, badgeX + 4, badgeY + 2, 0xFFE0E0E0);
        }
    }

    private void applyDraftVisualFeedback(
            final GuiGraphicsExtractor graphics,
            final int x,
            final int y,
            final int width,
            final int height,
            final StyleCategory category,
            final PreviewCondition condition,
            final StyleDraft draft
    ) {
        VisualStyleProfile profile = draft.effectiveProfile();
        CelestialLightingProfile celestial = profile.celestialLighting();
        AtmosphereProfile atmo = profile.atmosphere();
        WaterStyleProfile water = profile.water();

        if (category == StyleCategory.DIMENSIONS) {
            renderContextPreviewFeedback(graphics, x, y, width, height, condition, draft);
            return;
        }

        if (category == StyleCategory.WATER || condition == PreviewCondition.ABOVE_WATER || condition == PreviewCondition.UNDERWATER) {
            LinearColor abs = water.absorption();
            int ar = toByte(abs.toSrgbRed());
            int ag = toByte(abs.toSrgbGreen());
            int ab = toByte(abs.toSrgbBlue());
            if (water.enhanced()) {
                int waterTintAlpha = Math.clamp(Math.round((0.10f + (1.0f - water.transmission()) * 0.25f) * 255.0f), 0, 110);
                int top = condition == PreviewCondition.UNDERWATER
                        ? ARGB.color(waterTintAlpha, ar, ag, ab)
                        : ARGB.color(waterTintAlpha / 3, ar, ag, ab);
                int bot = ARGB.color(waterTintAlpha, ar, ag, ab);
                graphics.fillGradient(x, y + (condition == PreviewCondition.UNDERWATER ? 0 : height / 3), x + width, y + height, top, bot);
                int causticAlpha = Math.clamp(Math.round(water.causticStrength() * 0.16f * 255.0f), 0, 48);
                if (causticAlpha > 2) {
                    graphics.fillGradient(x, y + height / 2, x + width, y + height,
                            0x00000000, ARGB.color(causticAlpha, 180, 235, 255));
                }
            } else {
                graphics.fillGradient(x, y + height / 2, x + width, y + height, 0x00183050, 0x2A183050);
            }
            return;
        }

        if (category == StyleCategory.LIGHTING_MATERIALS) {
            int giAlpha = Math.clamp(Math.round((profile.giDiffuseStrength() - 1.0f) * 0.14f * 255.0f), -28, 36);
            if (giAlpha > 1) {
                graphics.fill(x, y, x + width, y + height, ARGB.color(giAlpha, 255, 240, 215));
            } else if (giAlpha < -1) {
                graphics.fill(x, y, x + width, y + height, ARGB.color(-giAlpha, 10, 12, 18));
            }
            float sssCombined = profile.thinSssStrength() * draft.thinSssStrength();
            int sssAlpha = Math.clamp(Math.round(sssCombined * 0.08f * 255.0f), 0, 38);
            if (sssAlpha > 1) {
                graphics.fillGradient(x, y, x + width, y + height / 2, ARGB.color(sssAlpha, 140, 245, 130), 0x00000000);
            }
        }

        if (condition == PreviewCondition.SUNSET) {
            LinearColor skyTint = LinearColor.lerp(celestial.horizonSunColor(), celestial.sunsetSkyTint(), 0.45f);
            int alpha = Math.clamp(Math.round((0.08f + draft.sunsetWarmth() * 0.24f) * 255.0f), 0, 108);
            int topColor = ARGB.color(alpha / 3, toByte(skyTint.toSrgbRed()), toByte(skyTint.toSrgbGreen()), toByte(skyTint.toSrgbBlue()));
            int bottomColor = ARGB.color(alpha, toByte(skyTint.toSrgbRed()), toByte(skyTint.toSrgbGreen()), toByte(skyTint.toSrgbBlue()));
            graphics.fillGradient(x, y, x + width, y + (height * 2) / 3, topColor, bottomColor);
        } else if (condition == PreviewCondition.NIGHT) {
            LinearColor moon = LinearColor.lerp(celestial.moonColor(), celestial.nightSkyTint(), 0.35f);
            int alpha = Math.clamp(Math.round((draft.nightCoolness() * 0.26f + 0.06f) * 255.0f), 0, 96);
            if (alpha > 0) {
                graphics.fill(x, y, x + width, y + height, ARGB.color(alpha, toByte(moon.toSrgbRed()), toByte(moon.toSrgbGreen()), toByte(moon.toSrgbBlue())));
            }
        } else if (condition == PreviewCondition.DAY) {
            LinearColor sky = LinearColor.lerp(celestial.daySkyTint(), atmo.dayAtmosphereTint(), atmo.dayAtmosphereWeight() * 0.5f);
            int alpha = Math.clamp(Math.round((0.09f + atmo.dayAtmosphereWeight() * 0.16f) * 255.0f), 16, 72);
            graphics.fillGradient(x, y, x + width, y + height / 2,
                    ARGB.color(alpha, toByte(sky.toSrgbRed()), toByte(sky.toSrgbGreen()), toByte(sky.toSrgbBlue())),
                    0x00000000);
        }

        // Fog onset haze band across the horizon (closer fogStart -> denser haze)
        float hazeStrength = (1.0f - Math.clamp(draft.fogStart(), 0.25f, 1.0f)) / 0.75f;
        int hazeAlpha = Math.clamp(Math.round((hazeStrength * 0.32f + atmo.dayAtmosphereWeight() * 0.12f + atmo.mistDensity() * 0.30f) * 255.0f), 0, 185);
        if (hazeAlpha > 2) {
            LinearColor dayTint = atmo.dayAtmosphereTint();
            int fogColor = condition == PreviewCondition.NIGHT ? 0x243454
                    : (condition == PreviewCondition.SUNSET ? 0xD88A66
                    : ARGB.color(255, toByte(dayTint.toSrgbRed()), toByte(dayTint.toSrgbGreen()), toByte(dayTint.toSrgbBlue())));
            int horizonTop = y + height / 4;
            int horizonBottom = y + (height * 3) / 4;
            graphics.fillGradient(x, horizonTop, x + width, horizonBottom,
                    0x00000000, ARGB.color(hazeAlpha, (fogColor >> 16) & 0xFF, (fogColor >> 8) & 0xFF, fogColor & 0xFF));
        }

        // Bloom + God rays + Sun intensity soft upper glow
        float sunGlowScale = Math.clamp(celestial.sunIntensityScale() / 1.85f, 0.3f, 1.35f);
        float bloomGlow = Math.clamp((draft.bloomStrength() * 0.20f + draft.godRayIntensity() * 0.18f) * sunGlowScale, 0.0f, 0.38f);
        int glowAlpha = Math.round(bloomGlow * 255.0f);
        if (glowAlpha > 2 && condition != PreviewCondition.NIGHT && condition != PreviewCondition.END) {
            int sunGlow = condition == PreviewCondition.SUNSET ? 0xFFB068 : 0xFFF4D4;
            graphics.fillGradient(
                    x, y, x + width, y + height / 2,
                    ARGB.color(glowAlpha, (sunGlow >> 16) & 0xFF, (sunGlow >> 8) & 0xFF, sunGlow & 0xFF),
                    0x00000000
            );
        }

        // HDR contrast boost / attenuation hint when hdrStrength != 1.0
        if (draft.hdrStrength() < 0.98f) {
            int dimAlpha = Math.clamp(Math.round((1.0f - draft.hdrStrength()) * 0.35f * 255.0f), 0, 96);
            graphics.fill(x, y, x + width, y + height, ARGB.color(dimAlpha, 12, 12, 16));
        } else if (draft.hdrStrength() > 1.02f) {
            int liftAlpha = Math.clamp(Math.round((draft.hdrStrength() - 1.0f) * 0.12f * 255.0f), 0, 40);
            graphics.fill(x, y, x + width, y + height, ARGB.color(liftAlpha, 255, 250, 240));
        }

        applyColorGradingFeedback(graphics, x, y, width, height, category, draft.colorGrading());
    }

    private void applyColorGradingFeedback(
            final GuiGraphicsExtractor graphics,
            final int x,
            final int y,
            final int width,
            final int height,
            final StyleCategory category,
            final ColorGradingProfile grading
    ) {
        if (grading == null) {
            return;
        }
        float scale = category == StyleCategory.COLOR_POST ? 1.0f : 0.65f;

        if (grading.exposureEv() > 0.04f) {
            int alpha = Math.clamp(Math.round((grading.exposureEv() / 3.0f) * 0.34f * scale * 255.0f), 0, 95);
            graphics.fill(x, y, x + width, y + height, ARGB.color(alpha, 255, 252, 245));
        } else if (grading.exposureEv() < -0.04f) {
            int alpha = Math.clamp(Math.round((-grading.exposureEv() / 3.0f) * 0.52f * scale * 255.0f), 0, 140);
            graphics.fill(x, y, x + width, y + height, ARGB.color(alpha, 8, 10, 14));
        }

        if (Math.abs(grading.whiteBalanceTemp()) > 0.03f) {
            int alpha = Math.clamp(Math.round(Math.abs(grading.whiteBalanceTemp()) * 0.18f * scale * 255.0f), 0, 64);
            if (grading.whiteBalanceTemp() > 0.0f) {
                graphics.fill(x, y, x + width, y + height, ARGB.color(alpha, 255, 175, 95));
            } else {
                graphics.fill(x, y, x + width, y + height, ARGB.color(alpha, 95, 165, 255));
            }
        }
        if (Math.abs(grading.whiteBalanceTint()) > 0.03f) {
            int alpha = Math.clamp(Math.round(Math.abs(grading.whiteBalanceTint()) * 0.14f * scale * 255.0f), 0, 52);
            if (grading.whiteBalanceTint() > 0.0f) {
                graphics.fill(x, y, x + width, y + height, ARGB.color(alpha, 240, 110, 225));
            } else {
                graphics.fill(x, y, x + width, y + height, ARGB.color(alpha, 105, 235, 130));
            }
        }
        if (grading.saturation() < 0.92f) {
            int grayAlpha = Math.clamp(Math.round((1.0f - grading.saturation()) * 0.28f * scale * 255.0f), 0, 80);
            graphics.fill(x, y, x + width, y + height, ARGB.color(grayAlpha, 128, 128, 128));
        }

        if (grading.hasLut() && grading.lutStrength() > 0.02f) {
            var lutOpt = LutRegistry.global().find(grading.lutId());
            if (lutOpt.isPresent()) {
                CubeLut lut = lutOpt.get();
                lut.sampleTrilinear(0.55f, 0.48f, 0.38f, lutSampleScratch);
                int lr = Math.clamp(Math.round(lutSampleScratch[0] * 255.0f), 0, 255);
                int lg = Math.clamp(Math.round(lutSampleScratch[1] * 255.0f), 0, 255);
                int lb = Math.clamp(Math.round(lutSampleScratch[2] * 255.0f), 0, 255);
                int lutAlpha = Math.clamp(Math.round(grading.lutStrength() * 0.20f * scale * 255.0f), 0, 64);
                graphics.fill(x, y, x + width, y + height, ARGB.color(lutAlpha, lr, lg, lb));
            }
        }

        if (grading.vignetteStrength() > 0.02f) {
            int edgeAlpha = Math.clamp(Math.round(grading.vignetteStrength() * 0.55f * 255.0f), 0, 150);
            int bandY = Math.max(4, height / 4);
            graphics.fillGradient(x, y, x + width, y + bandY, ARGB.color(edgeAlpha, 0, 0, 0), 0x00000000);
            graphics.fillGradient(x, y + height - bandY, x + width, y + height, 0x00000000, ARGB.color(edgeAlpha, 0, 0, 0));
        }

        if (category == StyleCategory.COLOR_POST && width >= 110 && height >= 48) {
            Font font = Minecraft.getInstance().font;
            if (font != null) {
                Component label = Component.translatable(grading.tonemapOperator().translationKey());
                int lw = Math.min(width - 12, font.width(label) + 8);
                int lx = x + width - lw - 4;
                int ly = y + 4;
                graphics.fill(lx, ly, lx + lw, ly + font.lineHeight + 3, 0x90000000);
                graphics.text(font, label, lx + 4, ly + 2, 0xFFFFE48F);
            }
        }
    }

    private void renderContextPreviewFeedback(
            final GuiGraphicsExtractor graphics,
            final int x,
            final int y,
            final int width,
            final int height,
            final PreviewCondition condition,
            final StyleDraft draft
    ) {
        StyleContext ctx = switch (condition) {
            case NETHER -> StyleContext.NETHER;
            case END -> StyleContext.THE_END;
            case CAVE -> StyleContext.CAVE;
            case UNDERWATER -> StyleContext.UNDERWATER;
            default -> draft.activeContext();
        };
        StyleDraft.ContextDraft ctxDraft = draft.contextDrafts().getOrDefault(ctx, StyleDraft.ContextDraft.EMPTY);
        ContextOverrideProfile ov = ctxDraft.toValidProfile();
        VisualStyleProfile base = draft.effectiveProfile();

        if (ov.ambientTint() != null) {
            LinearColor amb = ov.ambientTint();
            float scale = ov.ambientIntensityScale() != null ? ov.ambientIntensityScale() : 1.0f;
            int alpha = Math.clamp(Math.round((0.10f + scale * 0.12f) * 255.0f), 12, 92);
            graphics.fill(x, y, x + width, y + height,
                    ARGB.color(alpha, toByte(amb.toSrgbRed()), toByte(amb.toSrgbGreen()), toByte(amb.toSrgbBlue())));
        }

        if (ov.fogColor() != null || ov.fogStartRatio() != null || ov.fogDensityScale() != null) {
            LinearColor fog = ov.fogColor() != null ? ov.fogColor() : switch (ctx) {
                case NETHER -> LinearColor.fromSrgb(0.28f, 0.05f, 0.04f);
                case THE_END -> LinearColor.fromSrgb(0.12f, 0.09f, 0.16f);
                case CAVE -> LinearColor.fromSrgb(0.05f, 0.06f, 0.09f);
                case UNDERWATER -> LinearColor.fromSrgb(0.06f, 0.28f, 0.48f);
            };
            float density = ov.fogDensityScale() != null ? ov.fogDensityScale() : 1.0f;
            float startRatio = ov.fogStartRatio() != null ? ov.fogStartRatio() : base.atmosphere().fogDistanceStartRatio();
            int hazeAlpha = Math.clamp(Math.round(((1.0f - startRatio) * 0.25f + density * 0.16f) * 255.0f), 16, 150);
            graphics.fillGradient(x, y + height / 4, x + width, y + height,
                    0x00000000,
                    ARGB.color(hazeAlpha, toByte(fog.toSrgbRed()), toByte(fog.toSrgbGreen()), toByte(fog.toSrgbBlue())));
        }

        if (ctx == StyleContext.UNDERWATER && (ov.underwaterTint() != null || ov.underwaterAbsorption() != null)) {
            LinearColor uw = ov.underwaterTint() != null ? ov.underwaterTint() : ov.underwaterAbsorption();
            int alpha = Math.clamp(Math.round(0.26f * 255.0f), 20, 96);
            graphics.fill(x, y, x + width, y + height,
                    ARGB.color(alpha, toByte(uw.toSrgbRed()), toByte(uw.toSrgbGreen()), toByte(uw.toSrgbBlue())));
        }

        LinearColor bl = ov.blocklightColor() != null ? ov.blocklightColor() : base.blocklightColor();
        float blInt = ov.blocklightIntensity() != null ? ov.blocklightIntensity() : base.blocklightIntensity();
        if (blInt > 0.05f) {
            int glowAlpha = Math.clamp(Math.round(blInt * 0.11f * 255.0f), 8, 86);
            graphics.fillGradient(x, y + (height * 2) / 3, x + width, y + height,
                    0x00000000,
                    ARGB.color(glowAlpha, toByte(bl.toSrgbRed()), toByte(bl.toSrgbGreen()), toByte(bl.toSrgbBlue())));
        }

        ColorGradingProfile grading = draft.colorGrading();
        if (ov.exposureOffsetEv() != null && Math.abs(ov.exposureOffsetEv()) > 0.01f) {
            grading = grading.withExposureEv(grading.exposureEv() + ov.exposureOffsetEv());
        }
        if (ov.lutId() != null || ov.lutStrength() != null) {
            grading = new ColorGradingProfile(
                    grading.tonemapOperator(),
                    grading.exposureEv(),
                    grading.autoExposureEnabled(),
                    grading.autoExposureMinEv(),
                    grading.autoExposureMaxEv(),
                    grading.autoExposureSpeed(),
                    grading.contrast(),
                    grading.saturation(),
                    grading.vibrance(),
                    grading.whiteBalanceTemp(),
                    grading.whiteBalanceTint(),
                    grading.vignetteStrength(),
                    ov.lutId() != null ? ov.lutId() : grading.lutId(),
                    ov.lutStrength() != null ? ov.lutStrength() : grading.lutStrength()
            );
        }
        applyColorGradingFeedback(graphics, x, y, width, height, StyleCategory.DIMENSIONS, grading);

        if (width >= 110 && height >= 48) {
            Font font = Minecraft.getInstance().font;
            if (font != null) {
                Component state = Component.translatable(ctxDraft.enabled()
                        ? "metallum.presets.context.badge_override"
                        : "metallum.presets.context.badge_inherit");
                int lw = Math.min(width - 12, font.width(state) + 8);
                int lx = x + width - lw - 4;
                int ly = y + 4;
                graphics.fill(lx, ly, lx + lw, ly + font.lineHeight + 3, 0x90000000);
                graphics.text(font, state, lx + 4, ly + 2, ctxDraft.enabled() ? 0xFFFFD24A : 0xFFAAB4C4);
            }
        }
    }

    private static int toByte(final float channel) {
        return Math.clamp(Math.round(channel * 255.0f), 0, 255);
    }

    private Identifier resolveTexture(final StyleCategory category, final PreviewCondition condition) {
        Identifier specific = Identifier.fromNamespaceAndPath(
                "metallum",
                "textures/gui/style_preview/" + category.previewSceneId() + "_" + condition.id() + ".png"
        );
        if (hasResource(specific)) {
            return specific;
        }
        Identifier fallback = Identifier.fromNamespaceAndPath(
                "metallum",
                "textures/gui/style_preview/" + category.previewSceneId() + ".png"
        );
        return hasResource(fallback) ? fallback : null;
    }

    private boolean hasResource(final Identifier id) {
        return resourceAvailabilityCache.computeIfAbsent(id, key -> {
            Minecraft mc = Minecraft.getInstance();
            return mc != null && mc.getResourceManager().getResource(key).isPresent();
        });
    }

    private static void drawFallbackGradient(
            final GuiGraphicsExtractor graphics,
            final int x,
            final int y,
            final int width,
            final int height,
            final PreviewCondition condition
    ) {
        int top = switch (condition) {
            case AS_IN_WORLD, DAY, CLEAR, OVERWORLD -> 0xFF4B8CD8;
            case SUNSET -> 0xFF45528E;
            case NIGHT -> 0xFF0D132B;
            case RAIN -> 0xFF3E4C5E;
            case THUNDER -> 0xFF1F2735;
            case ABOVE_WATER -> 0xFF569AE0;
            case UNDERWATER -> 0xFF2884A8;
            case CAVE -> 0xFF0A0C12;
            case NETHER -> 0xFF481212;
            case END -> 0xFF140D20;
        };
        int bottom = switch (condition) {
            case AS_IN_WORLD, DAY, CLEAR, OVERWORLD -> 0xFF4E8640;
            case SUNSET -> 0xFFDF8750;
            case NIGHT -> 0xFF203052;
            case RAIN -> 0xFF385440;
            case THUNDER -> 0xFF223036;
            case ABOVE_WATER -> 0xFF1C568C;
            case UNDERWATER -> 0xFF0E3454;
            case CAVE -> 0xFF1E222E;
            case NETHER -> 0xFFC24614;
            case END -> 0xFF2C1E3E;
        };
        graphics.fillGradient(x, y, x + width, y + height, top, bottom);
    }
}
