package com.metallum.client.renderer.style;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Independent persisted fixtures and artistic invariants; no Minecraft/native bootstrap. */
public final class StyleCustomizationTests {
    public static void main(final String[] args) throws IOException {
        Path directory = Files.createTempDirectory("metallum-custom-style-test-");
        Path path = directory.resolve(AppearancePresetStore.FILE_NAME);
        try {
            AppearancePresetStore store = new AppearancePresetStore(path);
            String legacy = "schemaVersion=1\nslot.1.name=Legacy look\nslot.1.style=natural\n"
                    + "slot.1.hdrStrength=1.2\nslot.1.bloomStrength=0.2\nslot.1.godRayIntensity=0.3\n";
            Files.writeString(path, legacy);
            AppearancePreset migrated = store.load(1).orElseThrow();
            require(migrated.customization().apply(VisualStyle.NATURAL)
                    == VisualStyleProfiles.profile(VisualStyle.NATURAL), "Schema 1 altered built-in rendering");
            require(Files.readString(path).equals(legacy), "Reading legacy settings rewrote user file");

            // Fixture does not depend on the writer and includes an unrelated future property.
            String current = "schemaVersion=2\nslot.2.name=My dusk\nslot.2.style=twilight\n"
                    + "slot.2.hdrStrength=0.8\nslot.2.bloomStrength=0.1\nslot.2.godRayIntensity=0.25\n"
                    + "slot.2.customized=true\nslot.2.sunsetWarmth=0.42\nslot.2.fogStart=0.73\n"
                    + "slot.2.nightCoolness=0.55\nfuture.setting=keep\n";
            Files.writeString(path, current);
            AppearancePreset custom = store.load(2).orElseThrow();
            require(custom.customization().equals(new StyleCustomization(0.42f, 0.73f, 0.55f)),
                    "Independent schema-2 fixture lost artistic values");
            store.save(1, migrated);
            require(store.load(2).orElseThrow().equals(custom),
                    "Upgrading the shared schema lost a valid legacy slot");
            store.saveActive(custom);
            store.rename(2, "  Мой вечер  ");
            AppearancePresetStore restart = new AppearancePresetStore(path);
            require(restart.load(2).orElseThrow().equals(custom.withName("Мой вечер")),
                    "Rename changed saved values");
            require(restart.loadActive().orElseThrow().equals(custom), "Applied customization lost on restart");
            restart.delete(2);
            require(restart.load(2).isEmpty() && restart.load(1).orElseThrow().equals(migrated),
                    "Delete lost neighboring saved values");
            require(restart.loadActive().orElseThrow().equals(custom), "Deleting a library slot changed active look");
            restart.clearActive();
            require(restart.loadActive().isEmpty() && restart.loadGodRayIntensity().orElseThrow() == 0.25f,
                    "Changing base style lost independently persisted rays");
            restart.saveGodRayIntensity(0.65f);
            require(new AppearancePresetStore(path).loadGodRayIntensity().orElseThrow() == 0.65f,
                    "Later Sodium god-ray edit lost across restart");
            require(Files.readString(path).contains("future.setting=keep"), "Saving lost unrelated readable settings");

            for (String badValue : new String[]{"NaN", "Infinity", "-0.1", "1.01", "nope"}) {
                Files.writeString(path, current.replace("slot.2.sunsetWarmth=0.42", "slot.2.sunsetWarmth=" + badValue));
                require(store.load(2).isEmpty(), "Invalid artistic value was accepted: " + badValue);
            }
            Files.writeString(path, current.replace("slot.2.fogStart=0.73", "slot.2.fogStart=0.24"));
            require(store.load(2).isEmpty(), "Fog outside supported range was accepted");
            Files.writeString(path, current.replace("slot.2.customized=true\n", ""));
            require(store.load(2).isEmpty(), "Partial customization silently defaulted");
            Files.writeString(path, current.replace("slot.2.customized=true", "slot.2.customized=false"));
            require(store.load(2).isEmpty(), "Malformed customization marker accepted");
            Files.writeString(path, "schemaVersion=99\nkeep=this\n");
            String unsupported = Files.readString(path);
            expectIOException(() -> store.rename(1, "new"));
            expectIOException(() -> store.delete(1));
            expectIOException(() -> store.saveActive(custom));
            expectIOException(() -> store.clearActive());
            expectIOException(() -> store.saveGodRayIntensity(0.4f));
            require(Files.readString(path).equals(unsupported), "An explicit edit destroyed unsupported file");

            for (VisualStyle style : VisualStyle.values()) {
                VisualStyleProfile base = VisualStyleProfiles.profile(style);
                require(StyleCustomization.defaults(style).apply(style) == base, "Default broke profile identity");
                VisualStyleProfile edited = new StyleCustomization(0.35f, 0.77f, 0.5f).apply(style);
                require(edited.water() == base.water(), "Artistic edit changed reflection/optical admission");
                require(edited.giDiffuseStrength() == base.giDiffuseStrength()
                                && edited.thinSssStrength() == base.thinSssStrength(),
                        "Sun/fog/night edits changed the per-style GI or SSS authoring values");
                require(edited.celestialLighting().sunIntensityScale() == base.celestialLighting().sunIntensityScale()
                        && edited.celestialLighting().moonIntensityScale() == base.celestialLighting().moonIntensityScale(),
                        "Artistic edit changed directional energy");
                for (float altitude : new float[]{0, 0.1f, 0.3f, 0.8f}) {
                    float expected = base.celestialLighting().normalSunColor().luminance();
                    require(Math.abs(edited.celestialLighting().evaluateSunColor(altitude).luminance() - expected) < 0.00001f,
                            "Warmth edit caused an unrequested energy gain/loss");
                }
            }
            VisualStyleProfile realism = VisualStyleProfiles.profile(VisualStyle.REALISM);
            require(!VisualStyleProfiles.profile(VisualStyle.PAINTERLY).atmosphere().equals(realism.atmosphere())
                    && !VisualStyleProfiles.profile(VisualStyle.TWILIGHT).celestialLighting().equals(realism.celestialLighting()),
                    "New artistic bases are only labels");
            System.out.println("Style customization tests passed: independent fixtures, legacy identity, CRUD/restart, invalid values, file preservation, energy/optical invariants");
        } finally {
            Files.deleteIfExists(path);
            Files.deleteIfExists(directory);
        }
    }

    private interface Action { void run() throws IOException; }
    private static void expectIOException(final Action action) {
        try { action.run(); throw new AssertionError("Expected IOException"); }
        catch (IOException expected) { }
    }
    private static void require(final boolean condition, final String message) {
        if (!condition) { throw new AssertionError(message); }
    }
}
