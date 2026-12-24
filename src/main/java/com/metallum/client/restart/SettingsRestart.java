package com.metallum.client.restart;

import com.metallum.Metallum;
import com.metallum.client.gi.debug.GiTransportDebugSettings;
import com.metallum.client.hdr.HdrConfig;
import com.metallum.client.hdr.HdrMode;
import com.metallum.client.hdr.HdrSourceEncoding;
import com.metallum.client.lighting.reflection.WaterReflectionConfig;
import com.metallum.client.lighting.reflection.WaterReflectionMode;
import com.metallum.client.lighting.reflection.WaterReflectionQualityConfig;
import com.metallum.client.lighting.shader.L6TemporalShadowExperimentConfig;
import com.metallum.client.material.labpbr.ThinSssConfig;
import com.metallum.client.material.labpbr.ThinSssMode;
import com.metallum.client.renderer.GlobalIlluminationMode;
import com.metallum.client.renderer.LightingPreset;
import com.metallum.client.renderer.RendererConfig;
import com.metallum.mixin.restart.ReportingContextAccess;
import net.minecraft.client.GameLoadCookie;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.main.GameConfig;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.chat.report.ReportEnvironment;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Presents one restart choice after all settings in an Apply action have been committed. */
public final class SettingsRestart {
    private static StartupSettings initialSettings;
    private static StartupSettings lastOfferedSettings;
    private static PendingRestart pendingRestart;

    private SettingsRestart() {
    }

    public static void captureInitialSettings() {
        if (initialSettings == null) initialSettings = StartupSettings.read();
    }

    public static boolean isPending() {
        return initialSettings != null && !initialSettings.equals(StartupSettings.read());
    }

    public static void offer(final Minecraft minecraft, final Screen back, final boolean retry) {
        if (initialSettings == null) return;
        StartupSettings settings = StartupSettings.read();
        if (settings.equals(initialSettings)) {
            lastOfferedSettings = null;
            return;
        }
        if (!retry && settings.equals(lastOfferedSettings)) return;
        lastOfferedSettings = settings;

        Path gameDirectory = minecraft.gameDirectory.toPath();
        PrismRelaunch launcher = PrismRelaunch.detect(gameDirectory);
        Destination destination = Destination.capture(minecraft);
        if (launcher == null || destination == null) {
            showMessage(minecraft, back, launcher == null ? "manual" : "unavailable");
            return;
        }

        Component text = Component.translatable("metallum.restart.message." + destination.message());
        minecraft.gui.setScreen(new ConfirmScreen(confirmed -> {
            if (confirmed) {
                minecraft.getReportingContext().draftReportHandled(minecraft, back,
                        () -> restart(minecraft, back, launcher), true);
            } else {
                minecraft.gui.setScreen(back);
            }
        }, message("title"), text, message("now"), message("later")));
    }

    private static void restart(final Minecraft minecraft, final Screen back, final PrismRelaunch launcher) {
        if (pendingRestart != null) return;
        Destination destination = Destination.capture(minecraft);
        if (destination == null) {
            showMessage(minecraft, back, "unavailable");
            return;
        }
        Path gameDirectory = minecraft.gameDirectory.toPath();
        Path ready = RestartTicket.path(gameDirectory).toAbsolutePath();
        long pid = ProcessHandle.current().pid();
        var user = minecraft.getUser();
        var ticket = new RestartTicket(pid, user.getProfileId(), destination.kind(), destination.id());
        Path temporary = null;
        try {
            Files.deleteIfExists(ready);
            temporary = ticket.prepare(gameDirectory);
            // Prism uses the literal zero as the offline-session sentinel.
            boolean offline = "0".equals(user.getAccessToken());
            launcher.schedule(pid, ready, temporary, user.getName(), offline);
            pendingRestart = new PendingRestart(temporary, ready);
            minecraft.options.save();
            // Main invokes exitWorldAndClose after the run loop stops. That saves and unlocks the world.
            minecraft.stop();
        } catch (IOException | RuntimeException failure) {
            pendingRestart = null;
            if (temporary != null) deleteTemporary(temporary);
            Metallum.LOGGER.warn("Unable to schedule the MacLuma settings restart", failure);
            showMessage(minecraft, back, "failed");
        }
    }

    public static void onCleanShutdown() {
        PendingRestart pending = pendingRestart;
        if (pending == null) return;
        try {
            RestartTicket.publish(pending.temporary(), pending.ready());
        } catch (IOException failure) {
            deleteTemporary(pending.temporary());
            Metallum.LOGGER.warn("Unable to authorize relaunch after Minecraft shut down", failure);
        }
    }

    public static GameLoadCookie resume(final Minecraft minecraft, final GameLoadCookie cookie) {
        Path path = RestartTicket.path(minecraft.gameDirectory.toPath());
        try {
            RestartTicket ticket = RestartTicket.consume(path);
            if (ticket == null || cookie == null) return cookie;
            if (!ticket.profile().equals(minecraft.getUser().getProfileId())) {
                Metallum.LOGGER.warn("MacLuma restart resumed with a different Minecraft profile");
                return new GameLoadCookie(cookie.realmsClient(),
                        new GameConfig.QuickPlayData(cookie.quickPlayData().logPath(),
                                GameConfig.QuickPlayVariant.DISABLED));
            }
            var quickPlay = switch (ticket.kind()) {
                case WORLD -> new GameConfig.QuickPlaySinglePlayerData(ticket.destination());
                case SERVER -> new GameConfig.QuickPlayMultiplayerData(ticket.destination());
                case REALM -> new GameConfig.QuickPlayRealmsData(ticket.destination());
                case MENU -> GameConfig.QuickPlayVariant.DISABLED;
            };
            Metallum.LOGGER.info("Resuming MacLuma settings restart ({})", ticket.kind());
            return new GameLoadCookie(cookie.realmsClient(),
                    new GameConfig.QuickPlayData(cookie.quickPlayData().logPath(), quickPlay));
        } catch (IOException | IllegalArgumentException failure) {
            Metallum.LOGGER.warn("Unable to resume the MacLuma settings restart", failure);
            return cookie;
        }
    }

    private static void showMessage(final Minecraft minecraft, final Screen back, final String key) {
        minecraft.gui.setScreen(new AlertScreen(
                () -> minecraft.gui.setScreen(back), message("title"), message(key), CommonComponents.GUI_OK, true));
    }

    private static Component message(final String key) {
        return Component.translatable("metallum.restart." + key);
    }

    private static void deleteTemporary(final Path temporary) {
        try {
            Files.deleteIfExists(temporary);
        } catch (IOException failure) {
            Metallum.LOGGER.warn("Unable to remove the temporary MacLuma restart ticket", failure);
        }
    }

    private record PendingRestart(Path temporary, Path ready) {}

    private record Destination(RestartTicket.Kind kind, String id, String message) {
        static Destination capture(final Minecraft minecraft) {
            IntegratedServer integrated = minecraft.getSingleplayerServer();
            if (integrated != null) {
                if (minecraft.level == null || minecraft.player == null) return null;
                String folder = integrated.getWorldPath(LevelResource.ROOT).normalize().getFileName().toString();
                return new Destination(RestartTicket.Kind.WORLD, folder, integrated.isPublished() ? "hosted" : "world");
            }
            if (minecraft.level == null) {
                return new Destination(RestartTicket.Kind.MENU, "", "menu");
            }

            ServerData server = minecraft.getCurrentServer();
            if (minecraft.player == null || server == null) return null;
            if (server.isRealm()) {
                ReportEnvironment environment =
                        ((ReportingContextAccess) (Object) minecraft.getReportingContext()).metallum$environment();
                if (environment.server() instanceof ReportEnvironment.Server.Realm realm) {
                    return new Destination(RestartTicket.Kind.REALM, Long.toString(realm.realmId()), "server");
                }
                return null;
            }
            return ServerAddress.isValidAddress(server.ip)
                    ? new Destination(RestartTicket.Kind.SERVER, server.ip, "server") : null;
        }
    }

    private record StartupSettings(
            boolean improvedLighting, LightingPreset lightingPreset, GlobalIlluminationMode gi, ThinSssMode thinSss,
            HdrMode hdr, HdrSourceEncoding encoding, boolean experimentalFp16,
            WaterReflectionMode layout, int fieldWidth,
            boolean faceAware, boolean firstSurface, boolean representationConfidence,
            boolean experimentalShadows, boolean voxelChecksum, boolean giDebug
    ) {
        static StartupSettings read() {
            RendererConfig renderer = RendererConfig.load();
            WaterReflectionMode mode = WaterReflectionConfig.getPersistedMode();
            WaterReflectionMode layout = switch (mode) {
                case OFF, SCREEN_SPACE -> WaterReflectionMode.OFF;
                // Both coverage choices share a layout. Geometry and hybrid also
                // share their scene data. Only the SSR-only path omits the scene.
                case HYBRID -> WaterReflectionConfig.getTechnology().usesGeometry()
                        ? mode : WaterReflectionMode.SCREEN_SPACE;
                case VOXELS, GEOMETRY -> mode;
            };
            boolean advanced = renderer.improvedLighting();
            HdrConfig hdr = HdrConfig.load();
            boolean voxelReflections = layout == WaterReflectionMode.VOXELS;
            return new StartupSettings(advanced, advanced ? renderer.lightingPreset() : null,
                    renderer.globalIllumination(), advanced ? ThinSssConfig.requestedMode() : ThinSssMode.OFF,
                    hdr.mode(), hdr.sourceEncoding(), hdr.experimentalFp16(),
                    layout, layout == WaterReflectionMode.GEOMETRY ? WaterReflectionConfig.getFieldWidth() : 0,
                    voxelReflections && WaterReflectionQualityConfig.isFaceAwareAppearanceEnabled(),
                    voxelReflections && WaterReflectionQualityConfig.isFirstSurfaceBiasedIntegrationEnabled(),
                    voxelReflections && WaterReflectionQualityConfig.isRepresentationConfidenceEnabled(),
                    advanced && L6TemporalShadowExperimentConfig.isEnabled(),
                    advanced && renderer.voxelDebugChecksum(), GiTransportDebugSettings.isEnabled());
        }
    }
}
