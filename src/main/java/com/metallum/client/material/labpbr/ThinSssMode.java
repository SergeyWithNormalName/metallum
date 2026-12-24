package com.metallum.client.material.labpbr;

/** Sources allowed to transmit light through thin terrain materials. */
public enum ThinSssMode {
    OFF, SUN, ALL;

    public String translationKey() {
        return "metallum.options.thin_material_sss." + name().toLowerCase(java.util.Locale.ROOT);
    }
}
