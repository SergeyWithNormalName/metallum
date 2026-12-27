package com.metallum.client.material.labpbr;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.server.packs.resources.Resource;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/** CPU-only contracts for format admission and the companion-atlas presence marker. */
public final class LabPbrFormatTests {
    private LabPbrFormatTests() {}

    public static void main(String[] args) {
        require(LabPbrFormat.acceptsTextureProperties(null), "undeclared sidecars must use the documented 1.3 assumption");
        Properties sss = new Properties();
        for (ThinSssMode mode : ThinSssMode.values()) {
            sss.clear();
            require(ThinSssConfig.readMode(sss, mode) == mode, "Missing mode lost preset");
            sss.setProperty("enabled", "false");
            require(ThinSssConfig.readMode(sss, mode) == ThinSssMode.OFF, "Legacy disabled SSS");
            sss.setProperty("enabled", "true");
            require(ThinSssConfig.readMode(sss, mode) == (mode == ThinSssMode.SUN
                    ? ThinSssMode.SUN : ThinSssMode.ALL), "Legacy enabled SSS");
            sss.setProperty("mode", mode.name());
            require(ThinSssConfig.readMode(sss, ThinSssMode.ALL) == mode, "Explicit mode lost priority");
        }
        Properties declared = new Properties();
        declared.setProperty("format", "lab-pbr/1.3");
        require(LabPbrFormat.acceptsTextureProperties(declared), "LabPBR 1.3 declaration was rejected");
        declared.setProperty("format", "lab-pbr");
        require(LabPbrFormat.acceptsTextureProperties(declared), "unversioned LabPBR declaration was rejected");
        declared.setProperty("format", "seuspbr");
        require(!LabPbrFormat.acceptsTextureProperties(declared), "oldPBR sidecars must not be decoded as LabPBR");
        declared.setProperty("format", "lab-pbr/1.2");
        require(!LabPbrFormat.acceptsTextureProperties(declared), "unsupported LabPBR version must be ignored");
        String declaration = "format=lab-pbr/1.3\n";
        require(!readPackFormat(declaration + "bad=\\u00G0\n"), "malformed LabPBR declaration was accepted");
        require(readPackFormat(declaration), "one damaged pack affected another pack's valid maps");

        checkPresence(false, false, 0);
        checkPresence(true, false, LabPbrFormat.NORMAL_PRESENT);
        checkPresence(false, true, LabPbrFormat.SPECULAR_PRESENT);
        checkPresence(true, true, LabPbrFormat.BOTH_PRESENT);
        checkResourcePriority("base", "base", 4, 4, true);
        checkResourcePriority("base", "overlay", 2, 3, true);
        checkResourcePriority("base", "stale", 4, 2, false);
        runMipFixtures();
        testSpriteSourceFilter();
        System.out.println("PASS LabPBR format and atlas presence contracts");
    }

    private static boolean readPackFormat(String text) {
        Resource resource = new Resource(null, () -> new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
        return LabPbrAtlasRegistry.readPackFormat(resource, "test-pack");
    }

    private static void testSpriteSourceFilter() {
        var sprites = new java.util.LinkedHashMap<net.minecraft.resources.Identifier,
                net.minecraft.client.renderer.texture.atlas.SpriteSource.DiscardableLoader>();
        int[] discarded = {0};
        var base = net.minecraft.resources.Identifier.parse("minecraft:block/stone");
        var standalone = net.minecraft.resources.Identifier.parse("example:block/standalone_n");
        net.minecraft.client.renderer.texture.atlas.SpriteSource.DiscardableLoader sidecar =
                new net.minecraft.client.renderer.texture.atlas.SpriteSource.DiscardableLoader() {
                    public net.minecraft.client.renderer.texture.SpriteContents get(
                            net.minecraft.client.renderer.texture.atlas.SpriteResourceLoader loader) { return null; }
                    public void discard() { discarded[0]++; }
                };
        sprites.put(base, loader -> null);
        sprites.put(base.withPath(base.getPath() + "_n"), sidecar);
        sprites.put(base.withPath(base.getPath() + "_s"), sidecar);
        sprites.put(standalone, loader -> null);
        LabPbrSpriteSourceFilter.removeSidecars(sprites);
        require(sprites.size() == 2 && sprites.containsKey(base) && sprites.containsKey(standalone),
                "only companion maps with an existing base leave the albedo atlas");
        require(discarded[0] == 2, "removed source loaders must release their resources");
    }

    private static void checkPresence(boolean normal, boolean specular, int expected) {
        int encoded = LabPbrFormat.presenceAlpha(normal, specular);
        require(encoded == expected, "presence marker mismatch");
        require(LabPbrFormat.hasNormal(encoded) == normal, "normal presence decode mismatch");
        require(LabPbrFormat.hasSpecular(encoded) == specular, "specular presence decode mismatch");
    }

    private static void checkResourcePriority(String base, String sidecar, int basePriority,
                                              int sidecarPriority, boolean expected) {
        require(LabPbrFormat.hasAtLeastBasePriority(base, sidecar, basePriority, sidecarPriority) == expected,
                "resource-pack priority decision mismatch");
    }

    public static void runMipFixtures() {
        testNormalMipFixture();
        testSpecularMipFixture();
        testNeutralSpecularMipEquivalence();
        testStaticResizeFixture();
        testFramePreservingSheetRemapFixture();
    }

    private static void testNeutralSpecularMipEquivalence() {
        int[] sizes = {1, 3, 7, 16};
        int[] pixels = {0xff000000, 0xff000000 | LabPbrFormat.SSS_LAST_CODE};
        for (int width : sizes) for (int height : sizes) for (int pixel : pixels) {
            try (NativeImage original = new NativeImage(NativeImage.Format.RGBA, width, height, true)) {
                original.fillRect(0, 0, width, height, pixel);
                NativeImage[] fast = LabPbrMipmaps.neutralSpecularImages(original, 4);
                try {
                    NativeImage previous = original;
                    for (int level = 1; level < fast.length; level++) {
                        int w = Math.max(1, previous.getWidth() >> 1);
                        int h = Math.max(1, previous.getHeight() >> 1);
                        NativeImage actual = fast[level];
                        require(actual.getWidth() == w && actual.getHeight() == h, "neutral mip dimensions");
                        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
                            int x0 = Math.min(previous.getWidth() - 1, x * 2);
                            int x1 = Math.min(previous.getWidth() - 1, x * 2 + 1);
                            int y0 = Math.min(previous.getHeight() - 1, y * 2);
                            int y1 = Math.min(previous.getHeight() - 1, y * 2 + 1);
                            int expected = LabPbrMipmaps.specularMipPixel(previous.getPixel(x0, y0),
                                    previous.getPixel(x1, y0), previous.getPixel(x0, y1), previous.getPixel(x1, y1));
                            require(actual.getPixel(x, y) == expected, "neutral mip texel mismatch");
                        }
                        previous = actual;
                    }
                } finally {
                    for (int level = 1; level < fast.length; level++) fast[level].close();
                }
            }
        }
    }

    private static void testNormalMipFixture() {
        try (NativeImage image = new NativeImage(NativeImage.Format.RGBA, 2, 2, true)) {
            image.setPixel(0, 0, 0x55cc8000);
            image.setPixel(1, 0, 0x55cc8040);
            image.setPixel(0, 1, 0x55cc8080);
            image.setPixel(1, 1, 0x55cc80ff);
            int result = LabPbrMipmaps.normalMipPixel(image.getPixel(0, 0), image.getPixel(1, 0),
                    image.getPixel(0, 1), image.getPixel(1, 1));
            int red = result >>> 16 & 0xff;
            int green = result >>> 8 & 0xff;
            int blue = result & 0xff;
            double nx = red / 127.5 - 1.0;
            double ny = green / 127.5 - 1.0;
            double nz = Math.sqrt(Math.max(0.0, 1.0 - nx * nx - ny * ny));
            double length = Math.sqrt(nx * nx + ny * ny + nz * nz);
            require(Math.abs(length - 1.0) < 1.0e-9, "normal mip did not reconstruct a unit normal");
            require(red >= 203 && red <= 205 && green == 128, "normal orientation or ARGB channel order changed");
            require(blue == 112, "normal AO should average linearly in blue");
            require(result >>> 24 == 0x55, "normal presence/height marker must survive mip generation");
        }
    }

    private static void testSpecularMipFixture() {
        try (NativeImage image = new NativeImage(NativeImage.Format.RGBA, 2, 2, true)) {
            image.setPixel(0, 0, 0xff006414);
            image.setPixel(1, 0, 0xfe40e614);
            image.setPixel(0, 1, 0xff80c814);
            image.setPixel(1, 1, 0xfeffff14);
            int result = LabPbrMipmaps.specularMipPixel(image.getPixel(0, 0), image.getPixel(1, 0),
                    image.getPixel(0, 1), image.getPixel(1, 1));
            require((result >>> 16 & 0xff) == 112, "LabPBR smoothness must average linearly in red");
            require((result >>> 8 & 0xff) == 150,
                    "mixed dielectric/metal F0 footprint must stay dielectric without inventing a metal");
            require((result & 0xff) == 20, "porosity band was not retained");
            require((result >>> 24) == 127,
                    "alpha 255 sentinel must contribute no emission when averaged with alpha 254");

            int allSentinel = LabPbrMipmaps.specularMipPixel(0xff000000, 0xff000000, 0xff000000, 0xff000000);
            require((allSentinel >>> 24) == 255, "all-sentinel footprint must retain the no-emission sentinel");
        }
    }

    private static void testStaticResizeFixture() {
        try (NativeImage source = new NativeImage(NativeImage.Format.RGBA, 2, 2, true)) {
            source.setPixel(0, 0, 0xff102030);
            source.setPixel(1, 0, 0xff405060);
            source.setPixel(0, 1, 0xff708090);
            source.setPixel(1, 1, 0xffa0b0c0);
            try (NativeImage scaled = LabPbrTextureResampler.resizeStatic(source, 4, 4)) {
                require(scaled.getWidth() == 4 && scaled.getHeight() == 4, "static LabPBR resize dimensions mismatch");
                require(scaled.getPixel(0, 0) == 0xff102030 && scaled.getPixel(1, 1) == 0xff102030,
                        "nearest resize changed the first packed LabPBR code");
                require(scaled.getPixel(2, 0) == 0xff405060 && scaled.getPixel(3, 1) == 0xff405060,
                        "nearest resize mixed discrete material values");
                require(scaled.getPixel(0, 2) == 0xff708090 && scaled.getPixel(2, 2) == 0xffa0b0c0,
                        "nearest resize changed source texel placement");
            }
        }
    }

    private static void testFramePreservingSheetRemapFixture() {
        try (NativeImage source = new NativeImage(NativeImage.Format.RGBA, 4, 2, true)) {
            fill(source, 0, 0, 2, 2, 0xff123456);
            fill(source, 2, 0, 2, 2, 0xffabcdef);
            try (NativeImage remapped = LabPbrTextureResampler.remapFrames(source, 2, 2,
                    3, 3, 1, 2)) {
                require(remapped.getWidth() == 3 && remapped.getHeight() == 6,
                        "animated LabPBR sheet dimensions do not match the base frame layout");
                for (int y = 0; y < 3; y++) for (int x = 0; x < 3; x++) {
                    require(remapped.getPixel(x, y) == 0xff123456, "first animation frame was reordered or blended");
                    require(remapped.getPixel(x, y + 3) == 0xffabcdef, "second animation frame was reordered or blended");
                }
            }
        }
    }

    private static void fill(NativeImage image, int x, int y, int width, int height, int pixel) {
        for (int row = y; row < y + height; row++) for (int column = x; column < x + width; column++) {
            image.setPixel(column, row, pixel);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
