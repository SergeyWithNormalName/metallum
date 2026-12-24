package com.metallum.client.metal.render;

import com.metallum.client.lighting.AdvancedLight;
import com.metallum.client.lighting.LocalShadowSourceClass;
import com.metallum.client.renderer.LocalVoxelShadowLayout;
import com.metallum.client.renderer.temporal.FrameState;

import java.nio.ByteBuffer;
import java.util.List;

/** Optional capture data appended after the original entity proxy masks. */
final class HalfDiffuseDynamicLights {
    private static final double MAX_RECEIVER_REACH = 24.5;

    private HalfDiffuseDynamicLights() {}

    static int pack(
            final ByteBuffer words,
            final long frameId,
            final List<AdvancedLight> lights,
            final FrameState.CameraPosition camera
    ) {
        final int limit = LocalVoxelShadowLayout.HALF_DIFFUSE_PROXY_MAX_LIGHTS;
        words.putInt(0, LocalVoxelShadowLayout.HALF_DIFFUSE_PROXY_MAGIC);
        words.putInt(Integer.BYTES, lights.size());
        words.putInt(3 * Integer.BYTES, (int) frameId);
        words.putInt(4 * Integer.BYTES, (int) (frameId >>> 32));
        int count = 0;
        for (int i = 0; i < lights.size(); i++) {
            AdvancedLight light = lights.get(i);
            if (light.shadowSourceClass() == LocalShadowSourceClass.STATIC_CACHE) {
                continue;
            }
            double x = light.x() - camera.x();
            double y = light.y() - camera.y();
            double z = light.z() - camera.z();
            double reach = light.radius() + MAX_RECEIVER_REACH;
            if (x * x + y * y + z * z > reach * reach) {
                continue;
            }
            if (count == limit) {
                count++;
                break;
            }
            words.putInt((LocalVoxelShadowLayout.HALF_DIFFUSE_PROXY_HEADER_WORDS + count) * Integer.BYTES, i);
            count++;
        }
        words.putInt(2 * Integer.BYTES, count);
        return count;
    }
}
