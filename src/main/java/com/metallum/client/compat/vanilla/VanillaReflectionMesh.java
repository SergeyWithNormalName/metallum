package com.metallum.client.compat.vanilla;

import com.metallum.client.lighting.SurfaceMaterialPolicy;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionBvh;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionMesh;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionScene;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionTerrainPagePublisher.Capture;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionTerrainPagePublisher.Ticket;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

import static com.metallum.client.gi.semantic.GiSemanticPacking.srgbToLinear;

/** Reads the completed Minecraft BLOCK buffers while the section worker still owns them. */
public final class VanillaReflectionMesh {
    private static final int STRIDE = 28;
    private static final int VERTICES_PER_QUAD = 4;
    private static final int[] QUAD_INDICES = {0, 1, 2, 2, 3, 0};
    private static final float[][] EMPTY = new float[0][];

    private VanillaReflectionMesh() {}

    /** Decode the worker's existing opaque/cutout draw stream. The accepted upload owns publication. */
    public static @Nullable Capture capture(final @Nullable Ticket ticket, final SectionCompiler.Results results) {
        if (ticket == null) return null;

        ByteBuffer solid;
        ByteBuffer cutout;
        try {
            solid = vertices(results.renderedLayers.get(ChunkSectionLayer.SOLID));
            cutout = vertices(results.renderedLayers.get(ChunkSectionLayer.CUTOUT));
        } catch (RuntimeException invalidMesh) {
            return GeometryReflectionScene.terrainPageCapture(ticket, EMPTY, false, null);
        }

        int count = triangleCount(solid) + triangleCount(cutout);
        if (count > GeometryReflectionBvh.MAX_TRIANGLES) {
            return GeometryReflectionScene.terrainPageCapture(ticket, EMPTY, false, null);
        }
        var lease = GeometryReflectionScene.global().reserve(count);
        if (lease == null) {
            return GeometryReflectionScene.terrainPageCapture(ticket, EMPTY, false, null);
        }
        try {
            var triangles = new float[count][];
            // Translucent meshes participate as receivers, as in the Sodium page source.
            append(solid, 0.0f, triangles, 0);
            append(cutout, 0.5f, triangles, triangleCount(solid));
            GeometryReflectionMesh.associateOverlays(Arrays.asList(triangles));
            return GeometryReflectionScene.terrainPageCapture(ticket, triangles, true, lease);
        } catch (RuntimeException invalidMesh) {
            return GeometryReflectionScene.terrainPageCapture(ticket, EMPTY, false, lease);
        }
    }

    private static @Nullable ByteBuffer vertices(final @Nullable MeshData mesh) {
        if (mesh == null) return null;
        var state = mesh.drawState();
        var vertices = mesh.vertexBuffer().duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int vertexCount = state.vertexCount();
        if (state.format() != DefaultVertexFormat.BLOCK || state.primitiveTopology() != PrimitiveTopology.QUADS
                || vertexCount < 0 || vertexCount % VERTICES_PER_QUAD != 0
                || vertices.remaining() != (long) vertexCount * STRIDE || mesh.indexBuffer() != null) {
            throw new IllegalArgumentException("Invalid Minecraft opaque terrain stream");
        }
        return vertices;
    }

    private static int triangleCount(final @Nullable ByteBuffer vertices) {
        return vertices == null ? 0 : 2 * (vertices.remaining() / (STRIDE * VERTICES_PER_QUAD));
    }

    private static void append(final @Nullable ByteBuffer vertices, final float cutoff,
                               final float[][] destination, int nextTriangle) {
        if (vertices == null) return;
        for (int quad = vertices.position(); quad < vertices.limit(); quad += STRIDE * VERTICES_PER_QUAD) {
            int material = Byte.toUnsignedInt(vertices.get(quad + 25));
            boolean depthTag = (material & 0xcf) == 0x8f;
            boolean glassTag = (material & 0x87) == 0x86;
            float emission = depthTag || glassTag || material == SurfaceMaterialPolicy.CAVE_VINE_CARRIER ? 0.0f : ((material >>> 3) & 15) / 15.0f;
            for (int start = 0; start < QUAD_INDICES.length; start += 3) {
                var triangle = new float[GeometryReflectionMesh.TRIANGLE_FLOATS];
                triangle[3] = cutoff;
                triangle[7] = emission;
                for (int corner = 0; corner < 3; corner++) {
                    int offset = quad + QUAD_INDICES[start + corner] * STRIDE;
                    int lane = corner * 4;
                    triangle[lane] = vertices.getFloat(offset);
                    triangle[lane + 1] = vertices.getFloat(offset + 4);
                    triangle[lane + 2] = vertices.getFloat(offset + 8);
                    triangle[12 + lane] = vertices.getFloat(offset + 16);
                    triangle[13 + lane] = vertices.getFloat(offset + 20);
                    triangle[14 + lane] = Math.min(Byte.toUnsignedInt(vertices.get(offset + 24)), 240) / 256.0f;
                    triangle[15 + lane] = Math.min(Byte.toUnsignedInt(vertices.get(offset + 26)), 240) / 256.0f;
                    triangle[24 + lane] = srgbToLinear(Byte.toUnsignedInt(vertices.get(offset + 12)));
                    triangle[25 + lane] = srgbToLinear(Byte.toUnsignedInt(vertices.get(offset + 13)));
                    triangle[26 + lane] = srgbToLinear(Byte.toUnsignedInt(vertices.get(offset + 14)));
                }
                destination[nextTriangle++] = triangle;
            }
        }
    }
}
