package com.metallum.client.renderer.style;

import com.metallum.client.material.labpbr.ThinSssConfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Plain JVM tests: no Minecraft, GPU, native library or Fabric bootstrap. */
public final class AppearancePresetStoreTests {
    public static void main(final String[] args) throws IOException {
        Path directory = Files.createTempDirectory("metallum-appearance-presets-test-");
        Path path = directory.resolve(AppearancePresetStore.FILE_NAME);
        try {
            AppearancePresetStore store = new AppearancePresetStore(path);
            require(store.load(1).isEmpty() && !Files.exists(path), "Missing file must remain untouched");
            AppearancePreset everyday = new AppearancePreset("  Мой рассвет ☀  ", VisualStyle.NATURAL,
                    1.25f, 0.18f, 0.4f, StyleCustomization.defaults(VisualStyle.NATURAL), 0.72f);
            AppearancePreset evening = new AppearancePreset("Evening", VisualStyle.REALISM,
                    0.9f, 0.22f, 0.3f);
            store.save(1, everyday);
            store.save(2, evening);
            require(Files.readString(path).contains("schemaVersion=3"),
                    "Saving a preset must write the current schema");
            AppearancePresetStore restarted = new AppearancePresetStore(path);
            require(restarted.load(1).orElseThrow().equals(everyday), "Named look did not survive reopening");
            require(restarted.load(2).orElseThrow().equals(evening), "Saving another slot lost the first look");
            require(restarted.load(3).isEmpty(), "Empty slot must remain unavailable");

            String legacySchema2 = "schemaVersion=2\nslot.1.name=Legacy\nslot.1.style=twilight\n"
                    + "slot.1.hdrStrength=1.0\nslot.1.bloomStrength=0.2\nslot.1.godRayIntensity=0.0\n";
            Files.writeString(path, legacySchema2);
            AppearancePreset legacy = store.load(1).orElseThrow();
            require(legacy.style() == VisualStyle.TWILIGHT
                            && legacy.thinSssStrength() == ThinSssConfig.DEFAULT_STRENGTH
                            && Files.readString(path).equals(legacySchema2),
                    "Schema-2 presets retain their saved style and are not rewritten when loaded");
            store.saveGodRayIntensity(0.63f);
            String upgradedLegacy = Files.readString(path);
            require(upgradedLegacy.contains("schemaVersion=3")
                            && upgradedLegacy.contains("slot.1.thinSssStrengthSource=global")
                            && !upgradedLegacy.contains("slot.1.thinSssStrength=")
                            && store.load(1).orElseThrow().thinSssStrength() == ThinSssConfig.requestedStrength(),
                    "An unrelated God Rays edit must preserve a legacy slot's live global-SSS inheritance");
            require(store.rename(1, "Legacy renamed")
                            && store.load(1).orElseThrow().name().equals("Legacy renamed")
                            && Files.readString(path).contains("slot.1.thinSssStrengthSource=global")
                            && !Files.readString(path).contains("slot.1.thinSssStrength="),
                    "Renaming a legacy slot must not pin its inherited SSS strength");
            store.save(2, evening);
            store.save(1, everyday);
            store.save(1, evening);
            require(store.load(1).orElseThrow().equals(evening), "Explicit slot replacement failed");

            String goodFile = Files.readString(path);
            for (String malformed : new String[]{"NaN", "Infinity", "-0.1", "99", "nope"}) {
                Files.writeString(path, goodFile.replace("slot.1.hdrStrength=0.9", "slot.1.hdrStrength=" + malformed));
                require(store.load(1).isEmpty(), "Malformed numeric slot must be unavailable: " + malformed);
                require(store.load(2).orElseThrow().equals(evening), "One damaged slot lost a healthy slot");
            }
            String schema3WithoutStrength = goodFile.replaceAll("(?m)^slot\\.1\\.thinSssStrength=.*\\R", "");
            Files.writeString(path, schema3WithoutStrength);
            require(store.load(1).isEmpty(), "Incomplete schema-3 appearance must be unavailable");
            Files.writeString(path, goodFile);
            Files.writeString(path, goodFile.replace("slot.1.style=realism", "slot.1.style=unrecognized"));
            require(store.load(1).isEmpty(), "Unknown style must not silently apply Vanilla");
            store.save(1, everyday);
            require(store.load(1).orElseThrow().equals(everyday), "Explicit save must repair only its malformed slot");
            require(store.load(2).orElseThrow().equals(evening), "Repair lost a healthy slot");

            for (String badFile : new String[]{"schemaVersion=99\n", "schemaVersion=1\nname=\\uZZZZ\n",
                    "schemaVersion=1\n" + "x".repeat(65536)}) {
                Files.writeString(path, badFile);
                expectIOException(() -> store.load(1));
                expectIOException(() -> store.save(1, everyday));
                require(Files.readString(path).equals(badFile), "Failed save destructively rewrote unreadable file");
            }
            expectInvalid(() -> store.load(0));
            expectInvalid(() -> store.save(4, everyday));
            expectInvalid(() -> new AppearancePreset(" ", VisualStyle.VANILLA, 1, 0, 0));
            expectInvalid(() -> new AppearancePreset("bad\nname", VisualStyle.VANILLA, 1, 0, 0));
            expectInvalid(() -> new AppearancePreset("a".repeat(41), VisualStyle.VANILLA, 1, 0, 0));
            expectInvalid(() -> new AppearancePreset("name", VisualStyle.VANILLA, Float.NaN, 0, 0));
            expectInvalid(() -> new AppearancePreset("name", VisualStyle.VANILLA, 1, 2, 0));
            expectInvalid(() -> new AppearancePreset("name", VisualStyle.VANILLA, 1, 0, -1));
            expectInvalid(() -> new AppearancePreset("name", VisualStyle.VANILLA, 1, 0, 0,
                    StyleCustomization.defaults(VisualStyle.VANILLA), Float.NaN));
            expectInvalid(() -> new AppearancePreset("name", VisualStyle.VANILLA, 1, 0, 0,
                    StyleCustomization.defaults(VisualStyle.VANILLA), ThinSssConfig.MAX_STRENGTH + 0.01f));
            try (var files = Files.list(directory)) {
                require(files.noneMatch(file -> file.toString().endsWith(".tmp")), "Temporary save files leaked");
            }
            System.out.println("Appearance preset store tests passed: restart, Unicode, replacement, slot isolation, corruption preservation, ranges");
        } finally {
            Files.deleteIfExists(path);
            Files.deleteIfExists(directory);
        }
    }

    @FunctionalInterface
    private interface CheckedAction {
        void run() throws IOException;
    }

    private static void expectIOException(final CheckedAction action) {
        try {
            action.run();
            throw new AssertionError("Expected IOException");
        } catch (IOException expected) {
            // Expected refusal; callers surface a status rather than applying a partial look.
        }
    }

    private static void expectInvalid(final CheckedAction action) throws IOException {
        try {
            action.run();
            throw new AssertionError("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // Bounded UI/storage contract.
        }
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
