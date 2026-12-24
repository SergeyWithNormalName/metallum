package com.metallum.mixin.restart;

import net.minecraft.client.multiplayer.chat.report.ReportEnvironment;
import net.minecraft.client.multiplayer.chat.report.ReportingContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ReportingContext.class)
public interface ReportingContextAccess {
    @Accessor("environment")
    ReportEnvironment metallum$environment();
}
