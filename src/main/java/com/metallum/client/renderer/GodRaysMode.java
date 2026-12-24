package com.metallum.client.renderer;

import com.metallum.Metallum;
import com.metallum.client.metal.render.GodRayLocalPrototypeConfig;
import com.metallum.client.metal.render.MetalDevice;

public enum GodRaysMode {
    OFF("off", false, false),
    SUN("sun", true, false),
    ALL("all", true, true),
    LOCAL("local", false, true);

    private final String name;
    private final boolean celestial;
    private final boolean local;

    GodRaysMode(final String name, final boolean celestial, final boolean local) {
        this.name = name;
        this.celestial = celestial;
        this.local = local;
    }

    public String translationKey() {
        return "metallum.options.god_rays." + name;
    }

    public static GodRaysMode detect() {
        RendererConfig config = RendererConfig.load();
        boolean local = GodRayLocalPrototypeConfig.requestedFor(config.lightingPreset());
        if (config.celestialGodRays()) return local ? ALL : SUN;
        return local ? LOCAL : OFF;
    }

    public void apply() {
        save(RendererConfig.load().withCelestialGodRays(celestial));
    }

    boolean celestial() {
        return celestial;
    }

    void save(final RendererConfig config) {
        config.save();
        GodRayLocalPrototypeConfig.setSavedEnabled(local);
        MetalDevice device = MetalDevice.getInstance();
        if (device != null) {
            try {
                device.refreshGodRaySettings();
            } catch (RuntimeException failure) {
                Metallum.LOGGER.warn("Unable to initialize God Rays after applying settings", failure);
            }
        }
    }

    boolean matches(final RendererConfig config, final boolean localRequested) {
        return config.celestialGodRays() == celestial && localRequested == local;
    }
}
