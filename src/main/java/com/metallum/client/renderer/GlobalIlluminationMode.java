package com.metallum.client.renderer;

import java.util.Locale;

/** Persistent GI policy. Gameplay gain is artistic; diagnostic gain is absolute to the physical field. */
public enum GlobalIlluminationMode {
    OFF,
    DYNAMIC,
    DYNAMIC_DIAGNOSTIC_5X;

    public boolean isDynamic() {
        return this != OFF;
    }

    public float indirectReceiverGain() {
        return switch (this) {
            case OFF -> 1.0F;
            case DYNAMIC -> 3.0F;
            case DYNAMIC_DIAGNOSTIC_5X -> 5.0F;
        };
    }

    public String persistentName() {
        return this.name().toLowerCase(Locale.ROOT);
    }
}
