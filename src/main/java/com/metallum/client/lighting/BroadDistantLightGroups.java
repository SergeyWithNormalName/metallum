package com.metallum.client.lighting;

import com.metallum.client.voxel.VoxelMaterialClass;
import com.metallum.client.voxel.VoxelMaterialDescriptor;
import com.metallum.client.voxel.VoxelSectionSnapshot;
import com.metallum.client.voxel.VoxelShapeRegistry;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.jetbrains.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.LongFunction;

/** Scratch state for the optional parallel-column and wider real-emitter plans. */
final class BroadDistantLightGroups {
    static final float MAX_RADIUS_GROWTH = 2.0f;
    private static final double MAX_RELATIVE_RADIUS_GROWTH = 0.20;
    private static final int MIN_WIDE_LIGHTS = 9;
    private static final int CLEAR_OPTICAL =
            VoxelMaterialDescriptor.defaults(VoxelMaterialClass.AIR).packedUnsignedByte();
    private static final int BERRY_CUTOUT_OPTICAL =
            (VoxelMaterialClass.CUTOUT.abiId() << VoxelMaterialDescriptor.CLASS_SHIFT) | 7;
    private static final int OPAQUE_OPTICAL =
            VoxelMaterialDescriptor.defaults(VoxelMaterialClass.OPAQUE).packedUnsignedByte();

    private final int[] columnMasks = new int[8 * 8];
    private final int[] sourceIndices = new int[8 * 8 * 16];
    private final float[] targetIntensity;
    private final Long2ObjectOpenHashMap<GuardReceipt> guards = new Long2ObjectOpenHashMap<>();

    private int sourceCount;
    private int parallelCount;
    private int wideIndex;
    private float wideIntensity;
    private float wideRadius;
    private ShadowEmitterFootprint wideFootprint = ShadowEmitterFootprint.empty();

    BroadDistantLightGroups(final int capacity) {
        this.targetIntensity = new float[capacity];
    }

    boolean prepare(final List<AdvancedLight> source, final int head, final int[] next, final long sectionKey,
                    final @Nullable LongFunction<@Nullable VoxelSectionSnapshot> acceptedGeometry) {
        Arrays.fill(this.columnMasks, 0);
        this.wideIndex = -1;
        this.sourceCount = 0;
        int minX = 15;
        int minY = 15;
        int minZ = 15;
        int maxX = 0;
        int maxY = 0;
        int maxZ = 0;
        int xSum = 0;
        int zSum = 0;
        AdvancedLight profile = source.get(head);
        boolean homogeneous = true;
        for (int index = head; index >= 0; index = next[index]) {
            AdvancedLight light = source.get(index);
            int blockX = (int) Math.floor(light.x());
            int blockY = (int) Math.floor(light.y());
            int blockZ = (int) Math.floor(light.z());
            if (light.x() != blockX + 0.5 || light.y() != blockY + 0.5 || light.z() != blockZ + 0.5) {
                return false;
            }
            int y = blockY & 15;
            int column = column(blockX, blockZ);
            int bit = 1 << y;
            if ((this.columnMasks[column] & bit) != 0) {
                return false;
            }
            this.columnMasks[column] |= bit;
            this.sourceIndices[column * 16 + y] = index;
            this.targetIntensity[index] = light.intensity();
            this.sourceCount++;
            homogeneous &= DenseStaticShadowGroups.samePhotometry(profile, light);
            int x = blockX & 15;
            int z = blockZ & 15;
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
            maxZ = Math.max(maxZ, z);
            xSum += x;
            zSum += z;
        }
        int triples = 0;
        for (int column = 0; column < this.columnMasks.length; column++) {
            int present = this.columnMasks[column];
            while (present != 0) {
                int bottom = Integer.numberOfTrailingZeros(present);
                int run = Integer.numberOfTrailingZeros(~(present >>> bottom));
                present &= ~(((1 << run) - 1) << bottom);
                if (run != 3) {
                    continue;
                }
                int lowIndex = this.sourceIndices[column * 16 + bottom];
                int middleIndex = this.sourceIndices[column * 16 + bottom + 1];
                int highIndex = this.sourceIndices[column * 16 + bottom + 2];
                AdvancedLight middle = source.get(middleIndex);
                float intensity = 3.0f * middle.intensity();
                if (Float.isFinite(intensity) && DenseStaticShadowGroups.samePhotometry(middle, source.get(lowIndex))
                        && DenseStaticShadowGroups.samePhotometry(middle, source.get(highIndex))) {
                    this.targetIntensity[lowIndex] = 0.0f;
                    this.targetIntensity[middleIndex] = intensity;
                    this.targetIntensity[highIndex] = 0.0f;
                    triples++;
                }
            }
        }
        this.parallelCount = this.sourceCount - 2 * triples;
        if (triples == 0) {
            return false;
        }
        if (acceptedGeometry != null && homogeneous && this.sourceCount >= MIN_WIDE_LIGHTS && triples * 3 == this.sourceCount
                && maxY - minY == 2 && xSum % this.sourceCount == 0 && zSum % this.sourceCount == 0) {
            int anchorX = xSum / this.sourceCount;
            int anchorY = minY + 1;
            int anchorZ = zSum / this.sourceCount;
            int anchorColumn = column(anchorX, anchorZ);
            if ((this.columnMasks[anchorColumn] & (1 << anchorY)) != 0) {
                double extentX = Math.max(anchorX - minX, maxX - anchorX);
                double extentZ = Math.max(anchorZ - minZ, maxZ - anchorZ);
                double growth = Math.sqrt(extentX * extentX + 1.0 + extentZ * extentZ);
                int candidateIndex = this.sourceIndices[anchorColumn * 16 + anchorY];
                if (growth <= Math.min(MAX_RADIUS_GROWTH, profile.radius() * MAX_RELATIVE_RADIUS_GROWTH)) {
                    AdvancedLight anchor = source.get(candidateIndex);
                    ShadowEmitterFootprint footprint = this.guardFootprint(acceptedGeometry.apply(sectionKey),
                            anchor, minX, minY, minZ, maxX, maxY, maxZ);
                    if (footprint == null) {
                        return true;
                    }
                    this.wideFootprint = footprint;
                    this.wideRadius = Math.nextUp((float) (profile.radius() + growth));
                    double radiusRatio = profile.radius() / (double) this.wideRadius;
                    // The quadratic radial attenuation integrates as intensity * radius cubed.
                    this.wideIntensity = (float) (this.sourceCount * (double) profile.intensity()
                            * radiusRatio * radiusRatio * radiusRatio);
                    if (Float.isFinite(this.wideIntensity)) {
                        this.wideIndex = candidateIndex;
                    }
                }
            }
        }
        return true;
    }

    private static int column(final int x, final int z) {
        return (z & 7) * 8 + (x & 7);
    }

    /**
     * The existing L6 footprint may exclude only participating emitter blocks. The space around
     * them still needs a known clear inlet and either a clear or consistently opaque ceiling.
     */
    private @Nullable ShadowEmitterFootprint guardFootprint(final @Nullable VoxelSectionSnapshot geometry,
            final AdvancedLight anchor, final int minX, final int minY, final int minZ,
            final int maxX, final int maxY, final int maxZ) {
        if (geometry == null || minX == 0 || minY == 0 || minZ == 0
                || maxX == 15 || maxY == 15 || maxZ == 15) {
            return null;
        }
        // A <=2-block extent can contain at most 3-by-3 columns, each three blocks tall.
        int pattern = 0;
        for (int z = minZ; z <= maxZ; z++) {
            for (int x = minX; x <= maxX; x++) {
                if ((this.columnMasks[column(x, z)] & (1 << minY)) != 0) {
                    pattern |= 1 << ((z - minZ) * 3 + x - minX);
                }
            }
        }
        int blockX = (int) Math.floor(anchor.x());
        int blockY = (int) Math.floor(anchor.y());
        int blockZ = (int) Math.floor(anchor.z());
        int origin = voxelIndex(minX, minY, minZ);
        GuardReceipt previous = this.guards.get(anchor.stableId());
        if (previous != null && previous.geometry().get() == geometry && previous.origin() == origin
                && previous.pattern() == pattern && previous.blockX() == blockX
                && previous.blockY() == blockY && previous.blockZ() == blockZ) {
            return previous.footprint();
        }
        ShadowEmitterFootprint footprint = checkGuard(geometry, minX, minY, minZ, maxX, maxY, maxZ,
                blockX & ~15, blockY & ~15, blockZ & ~15);
        if (this.guards.size() >= this.targetIntensity.length) {
            this.guards.clear();
        }
        this.guards.put(anchor.stableId(),
                new GuardReceipt(new WeakReference<>(geometry), origin, pattern, blockX, blockY, blockZ, footprint));
        return footprint;
    }

    private @Nullable ShadowEmitterFootprint checkGuard(final VoxelSectionSnapshot geometry,
            final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ,
            final int baseX, final int baseY, final int baseZ) {
        boolean solidCeiling = geometry.occupancyMask(voxelIndex(minX - 1, maxY + 1, minZ - 1)) == -1L;
        var occupiedMembers = new ArrayList<ShadowEmitterFootprint.Block>();
        for (int z = minZ - 1; z <= maxZ + 1; z++) {
            for (int x = minX - 1; x <= maxX + 1; x++) {
                for (int y = minY - 1; y <= maxY + 1; y++) {
                    int index = voxelIndex(x, y, z);
                    boolean solid = solidCeiling && y == maxY + 1;
                    if (geometry.occupancyMask(index) == (solid ? -1L : 0L)
                            && Byte.toUnsignedInt(geometry.optical(index)) == (solid ? OPAQUE_OPTICAL : CLEAR_OPTICAL)) {
                        continue;
                    }
                    boolean member = x >= minX && x <= maxX && y >= minY && y <= maxY
                            && z >= minZ && z <= maxZ
                            && (this.columnMasks[column(x, z)] & (1 << y)) != 0;
                    if (!member || !matchingBerryShape(geometry, index)) {
                        return null;
                    }
                    occupiedMembers.add(new ShadowEmitterFootprint.Block(
                            baseX + x, baseY + y, baseZ + z));
                }
            }
        }
        return ShadowEmitterFootprint.of(occupiedMembers);
    }

    private static boolean matchingBerryShape(final VoxelSectionSnapshot geometry, final int index) {
        // Both vanilla berry-vine states encode the same one-box CUTOUT. Match geometry,
        // not the registry-assigned numeric shape proxy ID, which may change across reloads.
        if (geometry.occupancyMask(index) != -1L
                || Byte.toUnsignedInt(geometry.optical(index)) != BERRY_CUTOUT_OPTICAL) {
            return false;
        }
        VoxelShapeRegistry.ShapeProxy shape = VoxelShapeRegistry.get(Short.toUnsignedInt(geometry.shapeProxyId(index)));
        if (shape == null || shape.boxCount() != 1) {
            return false;
        }
        VoxelShapeRegistry.Box box = shape.boxes().getFirst();
        return box.minX() == 0.0625 && box.minY() == 0.0 && box.minZ() == 0.0625
                && box.maxX() == 0.9375 && box.maxY() == 1.0 && box.maxZ() == 0.9375;
    }

    private record GuardReceipt(WeakReference<VoxelSectionSnapshot> geometry, int origin, int pattern,
                                int blockX, int blockY, int blockZ, @Nullable ShadowEmitterFootprint footprint) {
    }

    private static int voxelIndex(final int x, final int y, final int z) {
        return (y << 8) | (z << 4) | x;
    }

    int sourceCount() { return this.sourceCount; }
    int parallelCount() { return this.parallelCount; }
    int wideIndex() { return this.wideIndex; }
    float wideIntensity() { return this.wideIntensity; }
    float wideRadius() { return this.wideRadius; }
    ShadowEmitterFootprint wideFootprint() { return this.wideFootprint; }
    float targetIntensity(final int index) { return this.targetIntensity[index]; }
}
