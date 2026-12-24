package com.metallum.mixin.render;

import com.metallum.client.metal.render.DistantTerrainHeights;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.core.render.QuadTree.LodRenderSection", remap = false)
abstract class DistantColumnsMixin {
    @ModifyArgs(method = "getAndBuildRenderData", require = 0, at = @At(value = "INVOKE",
            target = "Lcom/seibel/distanthorizons/core/dataObjects/render/bufferBuilding/ColumnRenderBufferBuilder;makeLodRenderData"
                    + "(Lcom/seibel/distanthorizons/core/dataObjects/render/bufferBuilding/LodQuadBuilder;"
                    + "Lcom/seibel/distanthorizons/core/dataObjects/render/ColumnRenderSource;"
                    + "Lcom/seibel/distanthorizons/core/wrapperInterfaces/world/IClientLevelWrapper;"
                    + "Lcom/seibel/distanthorizons/api/interfaces/render/renderDef/AbstractDhApiRenderDefinition;"
                    + "[Lcom/seibel/distanthorizons/core/dataObjects/render/ColumnRenderSource;"
                    + "[[Lcom/seibel/distanthorizons/core/dataObjects/render/ColumnRenderSource;"
                    + "[Z)V"))
    private void metallum$captureSurface(Args args) {
        DistantTerrainHeights.capture(args.get(1), args.get(2));
    }
}
