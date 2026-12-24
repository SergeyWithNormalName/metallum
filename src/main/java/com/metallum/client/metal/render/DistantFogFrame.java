package com.metallum.client.metal.render;

import com.metallum.Metallum;
import org.jspecify.annotations.Nullable;

/** Borrow DH's fog coverage from the draw that blends it into the LOD scene.
 * The selected texture must remain live through the same Metal submission.
 * No ownership transfer, sampling of history, or CPU readback. */
final class DistantFogFrame {
    private long submit = Long.MIN_VALUE;
    private @Nullable MetalGpuTexture fog;
    private long backing;
    private boolean reported;

    void capture(long submit, @Nullable MetalGpuTextureView view) {
        this.submit = submit;
        fog = null;
        if (view == null || view.isClosed() || view.baseMipLevel() != 0
                || !(view.texture() instanceof MetalGpuTexture texture) || texture.isClosed()) return;
        fog = texture;
        backing = texture.nativeHandle().address();
    }

    @Nullable MetalGpuTexture current(long submit) {
        if (this.submit != submit || fog == null || fog.isClosed()
                || fog.nativeHandle().address() != backing) return null;
        if (!reported) {
            reported = true;
            Metallum.LOGGER.info("DH reflection fog coverage available at {}x{}", fog.getWidth(0), fog.getHeight(0));
        }
        return fog;
    }
}
