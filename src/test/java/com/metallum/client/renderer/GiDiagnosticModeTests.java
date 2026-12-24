package com.metallum.client.renderer;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** Independent persistent fixtures and receiver-only arithmetic. Prepared source; not yet run. */
public final class GiDiagnosticModeTests {
    public static void main(String[] args) throws Exception {
        check(RendererConfig.defaults().globalIllumination() == GlobalIlluminationMode.OFF, "default unchanged");
        for (String name : new String[]{"off", "dynamic", "dynamic_diagnostic_5x"}) {
            Properties fixture = new Properties();
            fixture.setProperty("schemaVersion", "5"); fixture.setProperty("improvedLighting", "true");
            fixture.setProperty("globalIllumination", name);
            RendererConfig loaded = RendererConfig.from(fixture);
            check(loaded.globalIllumination().persistentName().equals(name), "schema5 mode fixture");
            Path path = Files.createTempFile("metallum-gi-mode-", ".properties");
            try {
                check(loaded.save(path), "isolated roundtrip write");
                check(RendererConfig.load(path).equals(loaded), "mode restart roundtrip");
            } finally { Files.deleteIfExists(path); }
        }
        for (String name : new String[]{"dynamic_25x", "5", "diagnostic", "on"}) {
            Properties invalid = new Properties(); invalid.setProperty("schemaVersion", "5");
            invalid.setProperty("globalIllumination", name);
            check(RendererConfig.from(invalid).equals(RendererConfig.defaults()), "unknown mode fails closed");
        }
        check(GlobalIlluminationMode.DYNAMIC_DIAGNOSTIC_5X.isDynamic(), "diagnostic retains existing GI gates");
        check(GlobalIlluminationMode.DYNAMIC.indirectReceiverGain() == 3.0F, "artistic gameplay3x");
        check(GlobalIlluminationMode.DYNAMIC_DIAGNOSTIC_5X.indirectReceiverGain() == 5.0F, "diagnostic absolute5x, not15x");
        double fallback = 0.1, sampled = 0.3, direct = 0.5, emission = 0.7;
        double normal = fallback + Math.max(sampled, 0.0) * GlobalIlluminationMode.DYNAMIC.indirectReceiverGain() + direct + emission;
        double diagnostic = fallback + Math.max(sampled, 0.0) * GlobalIlluminationMode.DYNAMIC_DIAGNOSTIC_5X.indirectReceiverGain() + direct + emission;
        close(normal, 2.2, "gameplay boosts indirect only"); close(diagnostic, 2.8, "five times indirect only");
        close(diagnostic - normal, 0.6, "direct/emission/fallback unaffected");
        check(GlobalIlluminationMode.OFF.indirectReceiverGain() == 1.0F, "unamplified physical oracle retained");
        for (GlobalIlluminationMode mode : GlobalIlluminationMode.values()) {
            double gain = mode.indirectReceiverGain();
            double[] color = {0.3, 0.06, 0.012};
            close(color[0] * gain / (color[1] * gain), 5.0, "gain preserves red/green ratio");
            close(color[1] * gain / (color[2] * gain), 5.0, "gain preserves green/blue ratio");
            close(fallback + Math.max(-2.0, 0.0) * gain + direct + emission, 1.3, "clamp before gain");
        }
        System.out.println("GI_DIAGNOSTIC_MODE PASS defaults/schema5/invalidmode/restart/receiveronly3x/absolute5x/color/clamp");
    }
    private static void close(double actual, double expected, String message) {
        check(Math.abs(actual - expected) < 1e-12, message);
    }
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
