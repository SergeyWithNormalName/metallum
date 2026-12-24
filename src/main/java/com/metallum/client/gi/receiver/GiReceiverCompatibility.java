package com.metallum.client.gi.receiver;

import net.fabricmc.loader.api.FabricLoader;

/** Exact third-party layout gate for the Sodium 0.9.1 compact-position carrier. */
public final class GiReceiverCompatibility {
    public static final String MINECRAFT_VERSION = "26.2";
    public static final String SODIUM_VERSION = "0.9.1+mc26.2";
    public static final String MIXIN_EXTRAS_VERSION = "0.5.4";

    private static final boolean INSTALLED_SUPPORTED = detectInstalledSupport();
    private static volatile Boolean testOverride;

    private GiReceiverCompatibility() {
    }

    public static boolean supportsInstalledCompactPositionCarrier() {
        Boolean override = testOverride;
        return override != null ? override : INSTALLED_SUPPORTED;
    }

    public static boolean supportsExactVersions(
            final String minecraftVersion,
            final String sodiumVersion,
            final String mixinExtrasVersion
    ) {
        return MINECRAFT_VERSION.equals(minecraftVersion)
                && SODIUM_VERSION.equals(sodiumVersion)
                && supportsMixinExtras(mixinExtrasVersion);
    }

    private static boolean supportsMixinExtras(final String version) {
        // Loader 0.19.3 and 0.20.1 supply different MixinExtras for the same
        // 26.2 Sodium layout. Never widen either port to the older injector.
        return MIXIN_EXTRAS_VERSION.equals(version)
                || ("26.2".equals(MINECRAFT_VERSION) && "0.5.5".equals(version));
    }

    static String expectedMixinExtras() {
        return "26.2".equals(MINECRAFT_VERSION) ? "0.5.4 or 0.5.5" : MIXIN_EXTRAS_VERSION;
    }

    /** Unit-test override; production admission always uses Fabric Loader metadata. */
    public static void setTestOverride(final Boolean supported) {
        testOverride = supported;
    }

    private static boolean detectInstalledSupport() {
        FabricLoader loader = FabricLoader.getInstance();
        return supportsExactVersions(installedVersion(loader, "minecraft"),
                installedVersion(loader, "sodium"), installedVersion(loader, "mixinextras"));
    }

    private static String installedVersion(final FabricLoader loader, final String modId) {
        try {
            return loader.getModContainer(modId)
                    .map(container -> container.getMetadata().getVersion().getFriendlyString())
                    .orElse(null);
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }
}
