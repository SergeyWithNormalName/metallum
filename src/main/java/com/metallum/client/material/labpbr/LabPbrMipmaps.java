package com.metallum.client.material.labpbr;

import com.mojang.blaze3d.platform.NativeImage;
import com.metallum.mixin.render.SpriteContentsImageAccess;
import com.metallum.mixin.material.labpbr.SpriteContentsMipLevelAccessor;
import net.minecraft.client.renderer.texture.SpriteContents;

/** Builds data-aware mips without Minecraft's color/alpha filtering for encoded material values. */
final class LabPbrMipmaps {
    enum Kind { NORMAL, SPECULAR }

    private LabPbrMipmaps() {}

    /** Only for specular images created by neutralContents: every source texel is identical. */
    static void generateNeutralSpecular(SpriteContents contents, int levels) {
        NativeImage original = ((SpriteContentsImageAccess) (Object) contents).metallum$getOriginalImage();
        NativeImage[] images = neutralSpecularImages(original, levels);
        try {
            ((SpriteContentsMipLevelAccessor) (Object) contents).metallum$setByMipLevel(images);
        } catch (RuntimeException | Error failure) {
            closeGenerated(images, levels);
            throw failure;
        }
    }

    static NativeImage[] neutralSpecularImages(NativeImage original, int levels) {
        NativeImage[] images = new NativeImage[levels + 1];
        images[0] = original;
        int generated = 0;
        try {
            int pixel = original.getPixel(0, 0);
            int width = original.getWidth(), height = original.getHeight();
            for (int level = 1; level <= levels; level++) {
                width = Math.max(1, width >> 1);
                height = Math.max(1, height >> 1);
                pixel = specularMipPixel(pixel, pixel, pixel, pixel);
                NativeImage next = new NativeImage(NativeImage.Format.RGBA, width, height, true);
                images[level] = next;
                generated++;
                next.fillRect(0, 0, width, height, pixel);
            }
            return images;
        } catch (RuntimeException | Error failure) {
            closeGenerated(images, generated);
            throw failure;
        }
    }

    static void generate(SpriteContents contents, int levels, Kind kind) {
        NativeImage[] images = new NativeImage[levels + 1];
        NativeImage previous = ((SpriteContentsImageAccess) (Object) contents).metallum$getOriginalImage();
        images[0] = previous;
        int generated = 0;
        try {
            for (int level = 1; level <= levels; level++) {
                int width = Math.max(1, previous.getWidth() >> 1);
                int height = Math.max(1, previous.getHeight() >> 1);
                NativeImage next = new NativeImage(NativeImage.Format.RGBA, width, height, true);
                images[level] = next;
                generated++;
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        int p00 = previous.getPixel(Math.min(previous.getWidth() - 1, x * 2), Math.min(previous.getHeight() - 1, y * 2));
                        int p10 = previous.getPixel(Math.min(previous.getWidth() - 1, x * 2 + 1), Math.min(previous.getHeight() - 1, y * 2));
                        int p01 = previous.getPixel(Math.min(previous.getWidth() - 1, x * 2), Math.min(previous.getHeight() - 1, y * 2 + 1));
                        int p11 = previous.getPixel(Math.min(previous.getWidth() - 1, x * 2 + 1), Math.min(previous.getHeight() - 1, y * 2 + 1));
                        next.setPixel(x, y, kind == Kind.NORMAL
                                ? normalMipPixel(p00, p10, p01, p11)
                                : specularMipPixel(p00, p10, p01, p11));
                    }
                }
                previous = next;
            }
            ((SpriteContentsMipLevelAccessor) (Object) contents).metallum$setByMipLevel(images);
        } catch (RuntimeException failure) {
            closeGenerated(images, generated);
            throw failure;
        } catch (Error failure) {
            closeGenerated(images, generated);
            throw failure;
        }
    }

    private static void closeGenerated(NativeImage[] images, int generated) {
        for (int i = 1; i <= generated; i++) if (images[i] != null) images[i].close();
    }

    static int normalMipPixel(int a, int b, int c, int d) {
        double nx = average(signed(channel(a, 16)), signed(channel(b, 16)), signed(channel(c, 16)), signed(channel(d, 16)));
        double ny = average(signed(channel(a, 8)), signed(channel(b, 8)), signed(channel(c, 8)), signed(channel(d, 8)));
        double nz = average(z(a), z(b), z(c), z(d));
        double length = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (length > 1.0e-8) { nx /= length; ny /= length; }
        else { nx = 0; ny = 0; }
        int r = encodeSigned(nx);
        int g = encodeSigned(ny);
        int blue = roundedAverage(channel(a, 0), channel(b, 0), channel(c, 0), channel(d, 0));
        // Presence is sprite-constant and replaces height while POM is unsupported.
        int alpha = channel(a, 24);
        return alpha << 24 | r << 16 | g << 8 | blue;
    }

    static int specularMipPixel(int a, int b, int c, int d) {
        int red = roundedAverage(channel(a, 16), channel(b, 16), channel(c, 16), channel(d, 16));
        int green = discreteMaterial(channel(a, 8), channel(b, 8), channel(c, 8), channel(d, 8));
        int blue = discreteMaterial(channel(a, 0), channel(b, 0), channel(c, 0), channel(d, 0), 64);
        int alpha = emission(channel(a, 24), channel(b, 24), channel(c, 24), channel(d, 24));
        return alpha << 24 | red << 16 | green << 8 | blue;
    }

    /** F0 stays dielectric when a footprint crosses the 229/230 metal boundary. */
    private static int discreteMaterial(int a, int b, int c, int d) {
        boolean[] metal = {a > 229, b > 229, c > 229, d > 229};
        int count = count(metal[0], metal[1], metal[2], metal[3]);
        if (count == 4) return mode(a, b, c, d);
        if (count == 0) return roundedAverage(a, b, c, d);
        int sum = 0, n = 0;
        if (!metal[0]) { sum += a; n++; }
        if (!metal[1]) { sum += b; n++; }
        if (!metal[2]) { sum += c; n++; }
        if (!metal[3]) { sum += d; n++; }
        return (sum + n / 2) / n;
    }

    /** Keeps porosity (0..64) and SSS (65..255) in their defined code ranges. */
    private static int discreteMaterial(int a, int b, int c, int d, int boundary) {
        boolean[] upper = {a > boundary, b > boundary, c > boundary, d > boundary};
        int count = count(upper[0], upper[1], upper[2], upper[3]);
        boolean chooseUpper = count > 2;
        int sum = 0, n = 0;
        int[] values = {a, b, c, d};
        for (int i = 0; i < 4; i++) if (upper[i] == chooseUpper) { sum += values[i]; n++; }
        return (sum + n / 2) / n;
    }

    private static int emission(int a, int b, int c, int d) {
        if (a == 255 && b == 255 && c == 255 && d == 255) return 255;
        int sum = (a == 255 ? 0 : a) + (b == 255 ? 0 : b) + (c == 255 ? 0 : c) + (d == 255 ? 0 : d);
        return Math.min(254, (sum + 2) / 4);
    }

    private static int mode(int a, int b, int c, int d) {
        int[] values = {a, b, c, d};
        int best = a, bestCount = 0;
        for (int candidate : values) {
            int matches = 0;
            for (int value : values) if (value == candidate) matches++;
            if (matches > bestCount || matches == bestCount && candidate < best) {
                best = candidate;
                bestCount = matches;
            }
        }
        return best;
    }

    private static double z(int pixel) {
        double x = signed(channel(pixel, 16));
        double y = signed(channel(pixel, 8));
        return Math.sqrt(Math.max(0.0, 1.0 - x * x - y * y));
    }

    private static int channel(int pixel, int shift) { return pixel >>> shift & 0xff; }
    private static double signed(int value) { return value / 127.5 - 1.0; }
    private static int encodeSigned(double value) { return clamp((int) Math.round((value * 0.5 + 0.5) * 255.0)); }
    private static int roundedAverage(int a, int b, int c, int d) { return (a + b + c + d + 2) / 4; }
    private static double average(double a, double b, double c, double d) { return (a + b + c + d) * 0.25; }
    private static int count(boolean a, boolean b, boolean c, boolean d) { return (a ? 1 : 0) + (b ? 1 : 0) + (c ? 1 : 0) + (d ? 1 : 0); }
    private static int clamp(int value) { return Math.max(0, Math.min(255, value)); }
}
