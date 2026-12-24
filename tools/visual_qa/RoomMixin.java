package macluma.qa;

import com.metallum.client.lighting.reflection.WaterReflectionConfig;
import com.metallum.client.renderer.GraphicsPreset;
import com.metallum.client.renderer.RendererConfig;
import com.metallum.client.renderer.interpolation.FrameRateModeSettings;
import com.metallum.client.renderer.style.VisualStyleRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import org.lwjgl.sdl.SDLVideo;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.client.Screenshot;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Diagnostic mod for a disposable 26.4 client. Never part of the product JAR. */
@Mixin(Minecraft.class)
public abstract class RoomMixin {
    @Unique private int qaFrame;
    @Unique private int qaWindowWait;
    @Unique private int qaDisplay;
    @Unique private volatile int qaStage;

    @Unique private BlockPos qaOpening = new BlockPos(340, 127, -382);
    @Unique private BlockPos qaTorch = new BlockPos(340, 121, -384);
    @Unique private boolean qaSaved;

    @Inject(method = "runTick", at = @At("HEAD"))
    private void macluma$room(boolean render, CallbackInfo info) {
        Minecraft mc = (Minecraft) (Object) this;
        if (!render || qaStage < 0) return;
        if (mc.player == null || mc.level == null || mc.getSingleplayerServer() == null
                || mc.gui.screen() != null || mc.isPaused()) return;
        mc.getFramerateLimitTracker().onInputReceived();
        if (qaStage == 0) {
            var game = mc.gameDirectory.toPath().toAbsolutePath().normalize();
            if (!game.toString().equals(System.getProperty("macluma.qa.game"))
                    || !game.resolve(".disposable").toFile().isFile()) return;
            var window = mc.getWindow();
            // SDL may leave startup fullscreen while Minecraft loads the level.
            // Reconcile once, before the first warmup. Later changes fail the run.
            if (!macluma$exclusive(mc)) {
                window.setExclusiveFullscreen(true);
                window.setFullscreen(true);
                window.updateFullscreenIfChanged();
            }
            if (mc.level.dimension() != Level.OVERWORLD) {
                System.err.println("Iron room requires an Overworld snapshot");
                qaStage = -1;
                mc.stop();
                return;
            }
            String scene = System.getProperty("macluma.qa.scene");
            if (scene != null) {
                String[] v = scene.split(",");
                qaSaved = true;
                qaOpening = new BlockPos(Integer.parseInt(v[0]), Integer.parseInt(v[1]), Integer.parseInt(v[2]));
                qaTorch = new BlockPos(Integer.parseInt(v[3]), Integer.parseInt(v[4]), Integer.parseInt(v[5]));
                macluma$commands(mc, 1, "gamerule minecraft:advance_time false", "time set " + Integer.parseInt(v[6]));
                return;
            }
            macluma$commands(mc, 1, "weather clear", "gamerule minecraft:advance_time false",
                    "time set 6000", "tp @a 340.5 121 -376.5 180 9");
            return;
        }
        if (!macluma$exclusive(mc)) {
            if (qaDisplay == 0 && qaStage == 1 && ++qaWindowWait < 300) return;
            var window = mc.getWindow();
            System.err.println("Expected exclusive fullscreen. exclusive=" + window.isExclusiveFullscreen()
                    + " flags=" + SDLVideo.SDL_GetWindowFlags(window.handle())
                    + " mode=" + SDLVideo.SDL_GetWindowFullscreenMode(window.handle())
                    + " size=" + window.queryFramebufferSize());
            qaStage = -1;
            mc.stop();
            return;
        }
        ++qaFrame;
        if (qaSaved && qaFrame == 18 && (qaStage == 3 || qaStage == 4)) {
            macluma$shot(mc, qaStage == 3 ? "opening" : "closing");
        }
        if (qaFrame < 300) return;
        if ((qaSaved && qaStage == 1) || (qaStage >= 2 && qaStage <= 6)) {
            var wall = mc.level.getBlockState(qaOpening);
            var torch = mc.level.getBlockState(qaTorch);
            boolean open = qaStage == 3 || qaStage == 6;
            boolean validWall = open ? wall.isAir() : wall.is(Blocks.IRON_BLOCK);
            boolean validTorch = qaStage >= 5 ? torch.isAir() : torch.is(Blocks.TORCH) || torch.is(Blocks.WALL_TORCH);
            if (!validWall || !validTorch) {
                System.err.println("Unexpected room at stage " + qaStage + ": " + wall + ", " + torch);
                qaStage = -1;
                mc.stop();
                return;
            }
        }
        qaFrame = 0;
        switch (qaStage) {
            case 1 -> {
                if (qaSaved) qaStage = 2;
                else macluma$commands(mc, 2, "fill 335 120 -387 345 127 -375 iron_block hollow",
                        "setblock 340 121 -384 torch");
            }
            case 2 -> {
                System.out.println("ROOM_SETTINGS " + GraphicsPreset.detect() + " "
                        + VisualStyleRuntime.activeStyleId() + " " + WaterReflectionConfig.getActiveMode()
                        + " " + FrameRateModeSettings.mode() + " " + RendererConfig.load()
                        + " " + mc.player.position() + " " + mc.player.getYRot() + " " + mc.player.getXRot());
                macluma$shot(mc, "closed");
                macluma$commands(mc, 3, "setblock " + macluma$coords(qaOpening) + " air");
            }
            case 3 -> {
                macluma$shot(mc, "open");
                macluma$commands(mc, 4, "setblock " + macluma$coords(qaOpening) + " iron_block");
            }
            case 4 -> {
                macluma$shot(mc, "restored");
                macluma$commands(mc, 5, "setblock " + macluma$coords(qaTorch) + " air");
            }
            case 5 -> {
                macluma$shot(mc, "unlit");
                macluma$commands(mc, 6, "setblock " + macluma$coords(qaOpening) + " air");
            }
            case 6 -> {
                macluma$shot(mc, "open-unlit");
                qaStage = 7;
            }
            case 7 -> {
                qaStage = -1;
                System.out.println("ROOM_DONE");
                mc.stop();
            }
        }
    }

    @Unique private boolean macluma$exclusive(Minecraft mc) {
        var window = mc.getWindow();
        long handle = window.handle();
        long flags = SDLVideo.SDL_GetWindowFlags(handle);
        int display = SDLVideo.SDL_GetDisplayForWindow(handle);
        boolean exclusive = window.isExclusiveFullscreen()
                && (flags & SDLVideo.SDL_WINDOW_FULLSCREEN) != 0
                && SDLVideo.nSDL_GetWindowFullscreenMode(handle) != 0L;
        if (qaDisplay == 0 && display != 0 && exclusive) {
            qaDisplay = display;
            var size = window.queryFramebufferSize();
            System.out.println("ROOM_FULLSCREEN exclusive display=" + display
                    + " framebuffer=" + size.width() + "x" + size.height());
        }
        return exclusive && display != 0 && display == qaDisplay;
    }

    @Unique private static String macluma$coords(BlockPos p) {
        return p.getX() + " " + p.getY() + " " + p.getZ();
    }

    @Unique private void macluma$shot(Minecraft mc, String name) {
        Screenshot.grab(mc.gameDirectory, name + ".png", mc.gameRenderer.mainRenderTarget(), 1, System.out::println);
    }

    @Unique private void macluma$commands(Minecraft mc, int next, String... commands) {
        var server = mc.getSingleplayerServer();
        qaStage = -1;
        server.execute(() -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            player.setGameMode(GameType.CREATIVE);
            for (String command : commands) {
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), command);
            }
            player.getAbilities().flying = true;
            player.onUpdateAbilities();
            player.setDeltaMovement(0, 0, 0);
            server.getLevel(Level.OVERWORLD).getChunkSource().move(player);
            qaStage = next;
        });
    }
}
