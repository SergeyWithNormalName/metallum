package com.metallum.mixin.lighting;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionScene;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionModelCapture;
import com.metallum.client.metal.render.WaterHiZReflectionRenderer;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(LevelExtractor.class)
abstract class GeometryReflectionReloadMixin {
    @Shadow private ClientLevel level;
    @Inject(method = "setLevel", at = @At("HEAD"))
    private void metallum$geometryWorldChange(ClientLevel next, CallbackInfo ci) {
        if (next != this.level) {
            if (this.level != null) WaterHiZReflectionRenderer.onLevelClosed();
            GeometryReflectionScene.global().close(this.level);
            GeometryReflectionModelCapture.invalidateForReload();
        }
    }
    // allChanged is also invoked by the existing live material/tag rebuild hook. Unlike
    // individual section edits, a palette-wide rebuild cannot reuse the previous materials.
    @Inject(method = "allChanged", at = @At("HEAD"))
    private void metallum$geometryMaterialsChanged(CallbackInfo ci) {
        GeometryReflectionScene.global().reload();
        GeometryReflectionModelCapture.invalidateForReload();
    }
    @Inject(method = "onResourceManagerReload", at = @At("HEAD"))
    private void metallum$geometryAtlasReload(ResourceManager resources, CallbackInfo ci) {
        GeometryReflectionScene.global().reload();
        GeometryReflectionModelCapture.invalidateForReload();
    }
}
