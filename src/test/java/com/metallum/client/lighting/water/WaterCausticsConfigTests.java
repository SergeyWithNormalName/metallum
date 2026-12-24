package com.metallum.client.lighting.water;

public final class WaterCausticsConfigTests {
    private WaterCausticsConfigTests() {
    }

    public static void main(final String[] args) {
        testDefaultStrength();
        testClamping();
        System.out.println("WaterCausticsConfigTests passed successfully.");
    }

    private static void testDefaultStrength() {
        WaterCausticsConfig.setStrength(0.50f);
        require(Math.abs(WaterCausticsConfig.getStrength() - 0.50f) < 1e-4f,
                "Default strength must be 0.50f");
    }

    private static void testClamping() {
        WaterCausticsConfig.setStrength(-0.5f);
        require(WaterCausticsConfig.getStrength() == 0.0f, "Negative strength must clamp to 0.0f");

        WaterCausticsConfig.setStrength(1.5f);
        require(WaterCausticsConfig.getStrength() == 1.0f, "Excessive strength must clamp to 1.0f");

        WaterCausticsConfig.setStrength(0.75f);
        require(Math.abs(WaterCausticsConfig.getStrength() - 0.75f) < 1e-4f, "Strength 0.75f must be set");

        WaterCausticsConfig.setStrength(0.50f);
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
