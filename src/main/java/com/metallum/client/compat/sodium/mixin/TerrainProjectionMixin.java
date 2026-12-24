package com.metallum.client.compat.sodium.mixin;

import com.metallum.client.renderer.terrain.TerrainProjectionAccess;
import net.caffeinemc.mods.sodium.client.util.GameRendererStorage;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(GameRenderer.class)
abstract class TerrainProjectionMixin implements TerrainProjectionAccess {
    @Override
    public Matrix4fc metallum$terrainRasterProjection() {
        return (Object) this instanceof GameRendererStorage sodium
                ? sodium.sodium$getProjectionMatrix()
                : null;
    }
}
