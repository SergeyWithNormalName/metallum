package com.metallum.client.lighting.reflection.geometry;

import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Standalone CPU assertions for packet-view projection; no Minecraft, Gradle, or GPU imports. */
public final class GeometryReflectionPacketViewTests {
    public static void main(String[] args) {
        int widthXZ = 8, widthY = 4, cells = widthXZ * widthY * widthXZ;
        boolean[] targetKnown = new boolean[cells];
        Arrays.fill(targetKnown, true);
        targetKnown[index(6, 0, 0, widthXZ, widthY)] = false;
        Object identity = new Object();
        var view = new GeometryReflectionPacketView(identity, 0, 0, 0, 1, 0, 0,
                widthXZ, widthY, targetKnown);

        check(view.geometryIdentity() == identity, "derived views keep backing identity");
        check(view.storageOriginX() == 0 && view.targetOriginX() == 1,
                "logical target and immutable storage origins remain distinct");
        check(!view.storageKnownAt(index(0, 0, 0, widthXZ, widthY))
                        && view.storageKnownAt(index(1, 0, 0, widthXZ, widthY)),
                "target coverage maps by world cell into backing coordinates");
        check(!view.storageKnownAt(index(7, 0, 0, widthXZ, widthY)),
                "target cells beyond backing bounds cannot claim shader coverage");
        check(view.targetKnownAt(index(7, 0, 0, widthXZ, widthY)),
                "logical source proof stays in target coordinates until bounds are reconciled");
        check(!view.targetCellFitsStorage(8, 0, 0) && view.targetCellFitsStorage(7, 0, 0),
                "source proof cells report whether their world cells fit the immutable field");

        int headerVectors = 2 + (cells + 3) / 4;
        float[] slot = new float[headerVectors * 4 + 16];
        Arrays.fill(slot, headerVectors * 4, slot.length, 123.5f);
        float geometrySentinel = slot[headerVectors * 4];
        view.writeMetadata(MemorySegment.ofArray(slot), 12L);
        check(slot[7] == 12f && slot[8 + index(1, 0, 0, widthXZ, widthY)] == 1f,
                "slot metadata writes version and projected storage coverage");
        boolean[] narrower = targetKnown.clone();
        narrower[index(0, 0, 0, widthXZ, widthY)] = false;
        var nextView = new GeometryReflectionPacketView(identity, 0, 0, 0, 1, 0, 0,
                widthXZ, widthY, narrower);
        nextView.writeMetadata(MemorySegment.ofArray(slot), 13L);
        check(slot[7] == 13f && slot[8 + index(1, 0, 0, widthXZ, widthY)] == 0f
                        && slot[headerVectors * 4] == geometrySentinel,
                "metadata-only reuse updates coverage without touching geometry bytes");

        boolean[] detached = view.targetKnownCopy();
        detached[index(1, 0, 0, widthXZ, widthY)] = false;
        check(view.targetKnownAt(index(1, 0, 0, widthXZ, widthY)), "coverage copies cannot mutate an immutable view");
        targetKnown[0] = false;
        check(view.targetKnownAt(0), "input mask is copied at construction");

        check(!view.needsStorageRefresh(0, 0, 0), "centered view keeps its backing field");
        check(view.needsStorageRefresh(2, 0, 0), "horizontal edge guard requests an early full rebuild");
        check(view.needsStorageRefresh(0, 1, 0), "vertical edge guard requests an early full rebuild");
        check(view.needsStorageRefresh(4, 0, 0), "camera outside backing field always requests refresh");
        check(view.storageKnownAt(index(4, 0, 0, widthXZ, widthY))
                        && !view.storageKnownAt(index(7, 0, 0, widthXZ, widthY))
                        && !view.targetCellFitsStorage(8, 0, 0),
                "a known camera cell does not certify another receiver or a ray beyond the finite storage domain");

        try {
            String shader = Files.readString(Path.of(
                    "src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryReflectionShader.java"));
            check(shader.contains("cameraBlockAndFlags.xyz - ivec3(metallumGeometry.words[0].xyz)")
                            && shader.contains("cameraFractionAndMinTrans.xyz + worldFromView * viewPosition"),
                    "ray origin uses the current camera transformed against the unchanged packet storage origin");
            check(shader.contains("if (metallumGeometry.words[2 + key / 4][key % 4] < 0.5) { status = 2.0; return travelled; }")
                            && shader.contains("cell.z >= METALLUM_GEOMETRY_WIDTH_XZ) return travelled;")
                            && shader.contains("if (nearest <= 0.0) return vec4(0.0);"),
                    "receiver/ray coverage ends at UNKNOWN or the physical packet edge, not at a camera-wide validity guarantee");
        } catch (java.io.IOException failure) {
            throw new AssertionError("geometry shader source unavailable for current-camera contract", failure);
        }
    }

    private static int index(int x, int y, int z, int widthXZ, int widthY) {
        return x + widthXZ * (y + widthY * z);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
