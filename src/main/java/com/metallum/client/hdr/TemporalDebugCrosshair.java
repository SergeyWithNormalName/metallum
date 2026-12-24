package com.metallum.client.hdr;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.renderer.DebugCrosshairRenderer;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.state.level.CameraRenderState;

/** Render-thread handoff from the low-resolution 3D HUD to the resolved GUI. */
public final class TemporalDebugCrosshair {
    private static DebugCrosshairRenderer pending;
    private static CameraRenderState camera;
    private static int scale;
    private static Projection projection;
    private static ProjectionMatrixBuffer buffer;

    private TemporalDebugCrosshair() {
    }

    public static void reset() {
        pending = null;
        camera = null;
        projection = null;
    }

    public static void defer(DebugCrosshairRenderer renderer, CameraRenderState state,
                             int guiScale, Projection hudProjection) {
        pending = renderer;
        camera = state;
        scale = guiScale;
        projection = hudProjection;
    }

    public static void draw(RenderTarget target) {
        if (pending == null) return;
        if (buffer == null) {
            buffer = new ProjectionMatrixBuffer("MacLuma debug crosshair");
        }
        var previous = RenderSystem.getProjectionMatrixBuffer();
        var type = RenderSystem.getProjectionType();
        try {
            RenderSystem.setProjectionMatrix(buffer.getBuffer(projection), ProjectionType.PERSPECTIVE);
            pending.render(camera, scale);
        } finally {
            RenderSystem.setProjectionMatrix(previous, type);
            reset();
        }
    }

    public static void close() {
        reset();
        if (buffer != null) {
            buffer.close();
            buffer = null;
        }
    }
}
