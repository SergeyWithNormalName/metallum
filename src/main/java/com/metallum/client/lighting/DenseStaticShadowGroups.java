package com.metallum.client.lighting;

import com.metallum.client.renderer.AdaptiveLocalLighting;
import com.metallum.client.renderer.DistantLightGrouping;
import com.metallum.client.voxel.VoxelSectionSnapshot;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntMaps;
import it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.LongFunction;
import java.util.function.LongPredicate;

/** Combines homogeneous static lights while retaining two real shadow origins. */
public final class DenseStaticShadowGroups {
    private static final int MIN_STATIC_LIGHTS = 12;
    private static final int MIN_GROUP_LIGHTS = 3;
    private static final int CELL_WIDTH = 4;
    private static final int CELL_HEIGHT = 8;
    private static final float MIN_MEMBER_RADIUS = 5.0f;
    private static final float REMOVED = -1.0f;
    private static final int DISTANT_CELL_WIDTH = 8;
    private static final int DISTANT_CELL_HEIGHT = 16;
    private static final double DISTANT_CELL_RADIUS = Math.sqrt(96.0);
    private static final double DISTANT_CLEARANCE = 12.0;
    private static final double ENCLOSED_CLEARANCE = 6.0;
    private static final double DISTANCE_BLEND_BLOCKS = 12.0;
    private static final double NEAR_RECEIVER_CLEARANCE = 4.0;
    private static final double FRUSTUM_BLEND_BLOCKS = 4.0;
    private static final int MAX_DISTANT_SPAN = 4;
    private static final float VISIBILITY_BLEND_STEP = 0.125f;

    private final Long2IntOpenHashMap cells;
    private final int[] next;
    private final float[] mergedIntensity;
    private final boolean adaptiveFineGroups;
    private Long2FloatOpenHashMap enclosedWeights = new Long2FloatOpenHashMap();
    private Long2FloatOpenHashMap nextEnclosedWeights = new Long2FloatOpenHashMap();
    private LightWorldToken visibilityWorld;
    private DistantLightGrouping visibilityGrouping = DistantLightGrouping.OFF;
    private BroadDistantLightGroups broadGroups;
    private LongOpenHashSet reservedSourceIds;
    private AdvancedLight[] wideAlternatives;
    private int distantGroups;
    private int enclosedGroups;
    private int parallelGroups;
    private int widenedGroups;

    public DenseStaticShadowGroups(final int capacity) {
        this(capacity, AdaptiveLocalLighting.groupsRequested());
    }

    DenseStaticShadowGroups(final int capacity, final boolean adaptiveFineGroups) {
        this.cells = new Long2IntOpenHashMap(capacity);
        this.cells.defaultReturnValue(-1);
        this.next = new int[capacity];
        this.mergedIntensity = new float[capacity];
        this.adaptiveFineGroups = adaptiveFineGroups;
    }

    public LightFrameSnapshot merge(final LightFrameSnapshot snapshot) {
        return this.mergeFrame(snapshot, null, null, DistantLightGrouping.OFF, false, null);
    }

    public LightFrameSnapshot merge(final LightFrameSnapshot snapshot, final DirectLightFrustum view) {
        return this.mergeFrame(snapshot, this.adaptiveFineGroups ? view : null,
                null, DistantLightGrouping.OFF, false, null);
    }

    public void resetDistantVisibility() {
        this.enclosedWeights.clear();
        this.nextEnclosedWeights.clear();
        this.visibilityWorld = null;
        this.visibilityGrouping = DistantLightGrouping.OFF;
    }

    LightFrameSnapshot mergeDistant(final LightFrameSnapshot snapshot,
                                    final @Nullable DirectLightFrustum view,
                                    final @Nullable LongPredicate sourceSectionEnclosed) {
        return mergeDistant(snapshot, view, sourceSectionEnclosed, null);
    }

    LightFrameSnapshot mergeDistant(final LightFrameSnapshot snapshot,
                                    final @Nullable DirectLightFrustum view,
                                    final @Nullable LongPredicate sourceSectionEnclosed,
                                    final @Nullable LongFunction<@Nullable VoxelSectionSnapshot> acceptedGeometry) {
        DistantLightGrouping grouping = acceptedGeometry == null ? DistantLightGrouping.OFF : DistantLightGrouping.DISTANT;
        return this.mergeFrame(snapshot, view, sourceSectionEnclosed, grouping, true, acceptedGeometry);
    }

    LightFrameSnapshot mergeBroadDistant(final LightFrameSnapshot snapshot, final DirectLightFrustum view,
                                         final @Nullable LongPredicate sourceSectionEnclosed) {
        return this.mergeFrame(snapshot, view, sourceSectionEnclosed, DistantLightGrouping.DISTANT, true, null);
    }

    LightFrameSnapshot mergeColumns(final LightFrameSnapshot snapshot, final DirectLightFrustum view,
                                    final @Nullable LongPredicate sourceSectionEnclosed,
                                    final DistantLightGrouping grouping) {
        return this.mergeFrame(snapshot, view, sourceSectionEnclosed, grouping, false, null);
    }

    private LightFrameSnapshot mergeFrame(final LightFrameSnapshot snapshot,
                                          final @Nullable DirectLightFrustum view,
                                          final @Nullable LongPredicate sourceSectionEnclosed,
                                          final DistantLightGrouping grouping,
                                          final boolean legacyFallback,
                                          final @Nullable LongFunction<@Nullable VoxelSectionSnapshot> acceptedGeometry) {
        List<AdvancedLight> source = snapshot.lights();
        this.distantGroups = 0;
        this.enclosedGroups = 0;
        this.parallelGroups = 0;
        this.widenedGroups = 0;
        if (!Objects.equals(snapshot.world(), this.visibilityWorld) || grouping != this.visibilityGrouping) {
            this.resetDistantVisibility();
            this.visibilityWorld = snapshot.world();
            this.visibilityGrouping = grouping;
        }
        if (snapshot.staticLightCount() < MIN_STATIC_LIGHTS || source.size() > this.next.length
                || snapshot.world() == null || "minecraft:the_nether".equals(snapshot.world().dimensionId())) {
            if (view != null) {
                this.enclosedWeights.clear();
            }
            return snapshot;
        }

        this.binSources(source, CELL_WIDTH, CELL_HEIGHT);
        Arrays.fill(this.mergedIntensity, 0, source.size(), 0.0f);
        // Keep individual shadow origins near the receiver in the broad path as well.
        DirectLightFrustum fineGroupView = this.adaptiveFineGroups ? view : null;
        int changed = 0;
        for (int head : this.cells.values()) {
            if (this.next[head] >= 0 && this.next[this.next[head]] >= 0) {
                changed += mergeCell(source, head, fineGroupView);
            }
        }
        boolean enclosureRequired = grouping == DistantLightGrouping.ENCLOSED;
        boolean columnsAllowed = grouping != DistantLightGrouping.OFF && snapshot.droppedLightCount() == 0
                && (!enclosureRequired || sourceSectionEnclosed != null);
        if (view != null && (columnsAllowed || legacyFallback)) {
            // A saturated admission pool can have only part of a group. Avoid broad plans in
            // that case because moving the camera could change the group's source membership.
            this.nextEnclosedWeights.clear();
            if (columnsAllowed) {
                this.beginBroadFrame(source, acceptedGeometry != null);
            }
            this.binSources(source, DISTANT_CELL_WIDTH, DISTANT_CELL_HEIGHT);
            for (var entry : Long2IntMaps.fastIterable(this.cells)) {
                int head = entry.getIntValue();
                if (this.next[head] >= 0 && this.next[this.next[head]] >= 0) {
                    if (columnsAllowed && this.mergeBroadCell(source, head, entry.getLongKey(),
                            view, sourceSectionEnclosed, acceptedGeometry, enclosureRequired)) {
                        continue;
                    }
                    if (legacyFallback) {
                        this.mergeDistantCell(source, head, entry.getLongKey(), view, sourceSectionEnclosed);
                    }
                }
            }
            var previous = this.enclosedWeights;
            this.enclosedWeights = this.nextEnclosedWeights;
            this.nextEnclosedWeights = previous;
        } else {
            this.enclosedWeights.clear();
        }
        if (changed == 0 && this.distantGroups == 0) {
            return snapshot;
        }

        List<AdvancedLight> result = new ArrayList<>(source.size() - (view == null ? changed : 0));
        for (int index = 0; index < source.size(); index++) {
            AdvancedLight light = source.get(index);
            float intensity = this.mergedIntensity[index];
            if (intensity != REMOVED) {
                result.add(intensity == 0.0f ? light : new AdvancedLight(
                        light.stableId(), light.generation(), light.kind(),
                        light.x(), light.y(), light.z(), light.radius(),
                        light.red(), light.green(), light.blue(), intensity, light.priority(),
                        light.denseCellEligible(), light.shadowEmitterFootprint(), light.shadowSourceClass(),
                        light.emitterShape()));
            }
            if (this.widenedGroups > 0 && this.wideAlternatives[index] != null) {
                result.add(this.wideAlternatives[index]);
            }
        }
        return new LightFrameSnapshot(snapshot.version(), snapshot.world(), snapshot.registryEpoch(),
                result, result.size() - snapshot.dynamicLightCount(), snapshot.dynamicLightCount(),
                snapshot.droppedLightCount());
    }

    int distantGroups() {
        return this.distantGroups;
    }

    int enclosedGroups() {
        return this.enclosedGroups;
    }

    int parallelGroups() {
        return this.parallelGroups;
    }

    int widenedGroups() {
        return this.widenedGroups;
    }

    private void beginBroadFrame(final List<AdvancedLight> source, final boolean wideAllowed) {
        if (this.broadGroups == null) {
            this.broadGroups = new BroadDistantLightGroups(this.next.length);
        }
        if (!wideAllowed) {
            return;
        }
        if (this.wideAlternatives == null) {
            this.wideAlternatives = new AdvancedLight[this.next.length];
            this.reservedSourceIds = new LongOpenHashSet(this.next.length);
        } else {
            Arrays.fill(this.wideAlternatives, null);
            this.reservedSourceIds.clear();
        }
        for (AdvancedLight light : source) {
            this.reservedSourceIds.add(light.stableId());
        }
    }

    private void binSources(final List<AdvancedLight> source, final int width, final int height) {
        this.cells.clear();
        for (int index = 0; index < source.size(); index++) {
            AdvancedLight light = source.get(index);
            if (light.kind() == LightSourceKind.BLOCK
                    && light.shadowSourceClass() == LocalShadowSourceClass.STATIC_CACHE
                    && light.shadowEmitterFootprint().isEmpty() && light.radius() >= MIN_MEMBER_RADIUS) {
                this.next[index] = this.cells.put(cell(light, width, height), index);
            }
        }
    }

    private boolean mergeBroadCell(final List<AdvancedLight> source, final int head, final long cell,
                                   final DirectLightFrustum view, final @Nullable LongPredicate sectionEnclosed,
                                   final @Nullable LongFunction<@Nullable VoxelSectionSnapshot> acceptedGeometry,
                                   final boolean enclosureRequired) {
        double x = (BlockPos.getX(cell) + 0.5) * DISTANT_CELL_WIDTH;
        double y = (BlockPos.getY(cell) + 0.5) * DISTANT_CELL_HEIGHT;
        double z = (BlockPos.getZ(cell) + 0.5) * DISTANT_CELL_WIDTH;
        // Even when light centers are outside the viewport, every potential member's original
        // influence sphere must intersect the frustum with margin before the plan gets weight.
        double angularBlend = smoothstep((view.interiorMargin(x, y, z) + MIN_MEMBER_RADIUS - DISTANT_CELL_RADIUS)
                / FRUSTUM_BLEND_BLOCKS);
        if (!(angularBlend > 0.0)) {
            return false;
        }
        float largestRadius = 0.0f;
        int fineCount = 0;
        for (int index = head; index >= 0; index = this.next[index]) {
            largestRadius = Math.max(largestRadius, source.get(index).radius());
            if (this.mergedIntensity[index] != REMOVED) {
                fineCount++;
            }
        }
        double dx = Math.max(0.0, Math.abs(view.cameraX() - x) - DISTANT_CELL_WIDTH * 0.5);
        double dy = Math.max(0.0, Math.abs(view.cameraY() - y) - DISTANT_CELL_HEIGHT * 0.5);
        double dz = Math.max(0.0, Math.abs(view.cameraZ() - z) - DISTANT_CELL_WIDTH * 0.5);
        double clearance = Math.sqrt(dx * dx + dy * dy + dz * dz) - largestRadius;
        if (clearance <= ENCLOSED_CLEARANCE) {
            return false;
        }
        if ((enclosureRequired && (sectionEnclosed == null || !sectionEnclosed.test(sourceSection(cell))))
                || !this.broadGroups.prepare(source, head, this.next, sourceSection(cell), acceptedGeometry)) {
            return false;
        }
        float enclosureWeight = enclosureRequired
                ? this.updateEnclosureWeight(cell, true)
                : this.enclosureWeight(cell, clearance - BroadDistantLightGroups.MAX_RADIUS_GROWTH, sectionEnclosed);
        double start = DISTANT_CLEARANCE - enclosureWeight * (DISTANT_CLEARANCE - ENCLOSED_CLEARANCE);
        double blend = angularBlend * smoothstep((clearance - start) / DISTANCE_BLEND_BLOCKS);
        if (enclosureRequired) {
            blend *= enclosureWeight;
        }
        double wideBlend = angularBlend * smoothstep((clearance - start - BroadDistantLightGroups.MAX_RADIUS_GROWTH)
                / DISTANCE_BLEND_BLOCKS);
        boolean parallel = this.broadGroups.parallelCount() < fineCount;
        int anchorIndex = this.broadGroups.wideIndex();
        boolean wide = false;
        int transitionCount = fineCount;
        if (parallel && anchorIndex >= 0) {
            for (int index = head; index >= 0; index = this.next[index]) {
                if (this.mergedIntensity[index] == REMOVED && this.broadGroups.targetIntensity(index) > 0.0f) {
                    transitionCount++;
                }
            }
        }
        if (anchorIndex >= 0 && wideBlend > 0.0 && fineCount > 1
                && transitionCount < this.broadGroups.sourceCount()) {
            AdvancedLight anchor = source.get(anchorIndex);
            long stableId = StableLightIds.distantWideBlock(anchor.stableId());
            float strength = (float) (wideBlend * this.broadGroups.wideIntensity());
            if (strength > 0.0f && this.reservedSourceIds.add(stableId)) {
                this.wideAlternatives[anchorIndex] = new AdvancedLight(
                        stableId, anchor.generation(), anchor.kind(), anchor.x(), anchor.y(), anchor.z(),
                        this.broadGroups.wideRadius(), anchor.red(), anchor.green(), anchor.blue(),
                        strength, anchor.priority(), anchor.denseCellEligible(), this.broadGroups.wideFootprint(),
                        anchor.shadowSourceClass());
                wide = true;
            }
        }
        if (!wide && (!(blend > 0.0) || !parallel)) {
            return false;
        }
        for (int index = head; index >= 0; index = this.next[index]) {
            double initial = this.plannedIntensity(source, index);
            double target = parallel ? this.broadGroups.targetIntensity(index) : initial;
            double strength = (1.0 - blend) * initial + blend * target;
            this.setIntensity(index, (float) initial, (float) (wide ? (1.0 - wideBlend) * strength : strength));
        }
        if (wide) {
            this.widenedGroups++;
        } else {
            this.parallelGroups++;
        }
        this.distantGroups++;
        if (enclosureWeight > 0.0f) {
            this.enclosedGroups++;
        }
        return true;
    }

    private void mergeDistantCell(final List<AdvancedLight> source, final int head, final long cell,
                                  final DirectLightFrustum view, final @Nullable LongPredicate sectionEnclosed) {
        double x = (BlockPos.getX(cell) + 0.5) * DISTANT_CELL_WIDTH;
        double y = (BlockPos.getY(cell) + 0.5) * DISTANT_CELL_HEIGHT;
        double z = (BlockPos.getZ(cell) + 0.5) * DISTANT_CELL_WIDTH;
        // Keep the entire cell inside the view so a small rotation cannot change the
        // set of possible anchors while it carries an appreciable amount of light.
        double angularBlend = smoothstep((view.interiorMargin(x, y, z) - DISTANT_CELL_RADIUS)
                / FRUSTUM_BLEND_BLOCKS);
        if (!(angularBlend > 0.0)) {
            return;
        }

        AdvancedLight profile = source.get(head);
        if (!isBlockCenter(profile.x()) || !isBlockCenter(profile.y()) || !isBlockCenter(profile.z())) {
            return;
        }
        double dx = Math.max(0.0, Math.abs(view.cameraX() - x) - DISTANT_CELL_WIDTH * 0.5);
        double dy = Math.max(0.0, Math.abs(view.cameraY() - y) - DISTANT_CELL_HEIGHT * 0.5);
        double dz = Math.max(0.0, Math.abs(view.cameraZ() - z) - DISTANT_CELL_WIDTH * 0.5);
        double clearance = Math.sqrt(dx * dx + dy * dy + dz * dz) - profile.radius();
        if (clearance <= ENCLOSED_CLEARANCE) {
            return;
        }

        int axis = -1;
        int lower = 0;
        int upper = 0;
        int offsetSum = 0;
        int occupied = 1 << MAX_DISTANT_SPAN;
        int count = 1;
        int lowerIndex = head;
        int upperIndex = head;
        for (int index = this.next[head]; index >= 0; index = this.next[index]) {
            AdvancedLight light = source.get(index);
            if (!samePhotometry(profile, light)) {
                return;
            }
            double lineX = light.x() - profile.x();
            double lineY = light.y() - profile.y();
            double lineZ = light.z() - profile.z();
            if ((lineX != 0.0 && (lineY != 0.0 || lineZ != 0.0)) || (lineY != 0.0 && lineZ != 0.0)) {
                return;
            }
            int activeAxis = lineX != 0.0 ? 0 : lineY != 0.0 ? 1 : lineZ != 0.0 ? 2 : -1;
            // A coincident source may have a different emitter identity.
            if (activeAxis < 0 || (axis >= 0 && axis != activeAxis)) {
                return;
            }
            axis = activeAxis;
            double offsetBlocks = axis == 0 ? lineX : axis == 1 ? lineY : lineZ;
            int offset = (int) offsetBlocks;
            if (offset != offsetBlocks || Math.abs(offsetBlocks) > MAX_DISTANT_SPAN) {
                return;
            }
            int bit = 1 << (offset + MAX_DISTANT_SPAN);
            if ((occupied & bit) != 0) {
                return;
            }
            occupied |= bit;
            offsetSum += offset;
            count++;
            if (offset < lower) {
                lower = offset;
                lowerIndex = index;
            }
            if (offset > upper) {
                upper = offset;
                upperIndex = index;
            }
        }
        int span = upper - lower;
        // A gap could contain a partition whose two sides see different emitters.
        if (count != span + 1 || span > Math.min(MAX_DISTANT_SPAN, profile.radius() * 0.5)) {
            return;
        }

        float enclosureWeight = this.enclosureWeight(cell, clearance, sectionEnclosed);
        double start = DISTANT_CLEARANCE - enclosureWeight * (DISTANT_CLEARANCE - ENCLOSED_CLEARANCE);
        double blend = angularBlend * smoothstep((clearance - start) / DISTANCE_BLEND_BLOCKS);
        if (!(blend > 0.0)) {
            return;
        }

        double total = (double) count * profile.intensity();
        if (total > Float.MAX_VALUE) {
            return;
        }
        double mean = (double) offsetSum / count;
        int midpoint = -1;
        if (span <= 2.0) {
            for (int index = head; index >= 0; index = this.next[index]) {
                if (coordinate(source.get(index), axis) - coordinate(profile, axis) == mean) {
                    midpoint = index;
                    break;
                }
            }
        }
        double upperStrength = total * ((mean - lower) / span);
        boolean changed = false;
        for (int index = head; index >= 0; index = this.next[index]) {
            double target = midpoint >= 0 ? (index == midpoint ? total : 0.0)
                    : index == lowerIndex ? total - upperStrength : index == upperIndex ? upperStrength : 0.0;
            changed |= this.blendIntensity(source, index, blend, target);
        }
        if (changed) {
            this.distantGroups++;
            if (enclosureWeight > 0.0f) {
                this.enclosedGroups++;
            }
        }
    }

    private boolean blendIntensity(final List<AdvancedLight> source, final int index, final double blend,
                                   final double target) {
        float initial = this.plannedIntensity(source, index);
        return this.setIntensity(index, initial, (float) ((1.0 - blend) * initial + blend * target));
    }

    private float plannedIntensity(final List<AdvancedLight> source, final int index) {
        float chosen = this.mergedIntensity[index];
        return chosen == REMOVED ? 0.0f : chosen == 0.0f ? source.get(index).intensity() : chosen;
    }

    private boolean setIntensity(final int index, final float initial, final float blended) {
        if (blended == initial) {
            return false;
        }
        this.mergedIntensity[index] = blended == 0.0f ? REMOVED : blended;
        return true;
    }

    private float enclosureWeight(final long cell, final double clearance,
                                  final @Nullable LongPredicate sectionEnclosed) {
        if (clearance >= DISTANT_CLEARANCE + DISTANCE_BLEND_BLOCKS) {
            return 0.0f;
        }
        return this.updateEnclosureWeight(cell, sectionEnclosed != null && sectionEnclosed.test(sourceSection(cell)));
    }

    private float updateEnclosureWeight(final long cell, final boolean enclosed) {
        float previousWeight = this.enclosedWeights.get(cell);
        float weight = enclosed ? Math.min(1.0f, previousWeight + VISIBILITY_BLEND_STEP)
                : Math.max(0.0f, previousWeight - VISIBILITY_BLEND_STEP);
        if (weight > 0.0f) {
            this.nextEnclosedWeights.put(cell, weight);
        }
        return weight;
    }

    private static long sourceSection(final long cell) {
        return SectionPos.asLong(BlockPos.getX(cell) >> 1, BlockPos.getY(cell), BlockPos.getZ(cell) >> 1);
    }

    private static double smoothstep(final double value) {
        double t = Math.clamp(value, 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    private static boolean isBlockCenter(final double coordinate) {
        return coordinate - Math.floor(coordinate) == 0.5;
    }

    private int mergeCell(final List<AdvancedLight> source, final int head,
                          final @Nullable DirectLightFrustum view) {
        AdvancedLight profile = source.get(head);
        for (int index = this.next[head]; index >= 0; index = this.next[index]) {
            AdvancedLight light = source.get(index);
            if (before(light, profile)) {
                profile = light;
            }
        }

        int count = 0;
        double minX = profile.x(), maxX = profile.x();
        double minY = profile.y(), maxY = profile.y();
        double minZ = profile.z(), maxZ = profile.z();
        for (int index = head; index >= 0; index = this.next[index]) {
            AdvancedLight light = source.get(index);
            if (samePhotometry(profile, light)) {
                minX = Math.min(minX, light.x());
                minY = Math.min(minY, light.y());
                minZ = Math.min(minZ, light.z());
                maxX = Math.max(maxX, light.x());
                maxY = Math.max(maxY, light.y());
                maxZ = Math.max(maxZ, light.z());
                count++;
            }
        }
        if (count < MIN_GROUP_LIGHTS) {
            return 0;
        }

        double blend = 1.0;
        if (view != null) {
            // Distance to the group's influence, not to its representative lights.
            // An emitter can be distant while still illuminating a nearby receiver.
            double dx = Math.max(0.0, Math.max(minX - view.cameraX(), view.cameraX() - maxX));
            double dy = Math.max(0.0, Math.max(minY - view.cameraY(), view.cameraY() - maxY));
            double dz = Math.max(0.0, Math.max(minZ - view.cameraZ(), view.cameraZ() - maxZ));
            double clearance = Math.sqrt(dx * dx + dy * dy + dz * dz) - profile.radius();
            blend = smoothstep((clearance - NEAR_RECEIVER_CLEARANCE) / DISTANCE_BLEND_BLOCKS);
            if (!(blend > 0.0)) {
                return 0;
            }
        }

        double spanX = maxX - minX;
        double spanY = maxY - minY;
        double spanZ = maxZ - minZ;
        int axis = spanY >= Math.max(spanX, spanZ) ? 1 : spanX >= spanZ ? 0 : 2;
        double span = Math.max(spanX, Math.max(spanY, spanZ));
        if (!(span > 0)) {
            return 0;
        }

        double lower = Double.POSITIVE_INFINITY;
        double upper = Double.NEGATIVE_INFINITY;
        double centroidSum = 0.0;
        int lowerIndex = -1;
        int upperIndex = -1;
        for (int index = head; index >= 0; index = this.next[index]) {
            AdvancedLight light = source.get(index);
            if (!samePhotometry(profile, light)) {
                continue;
            }
            double coordinate = coordinate(light, axis);
            if (coordinate < lower || coordinate == lower && before(light, source.get(lowerIndex))) {
                lower = coordinate;
                lowerIndex = index;
            }
            if (coordinate > upper || coordinate == upper && before(light, source.get(upperIndex))) {
                upper = coordinate;
                upperIndex = index;
            }
            centroidSum += coordinate;
        }

        // Their total intensity and light centroid along the longest axis stay the same.
        double upperWeight = (centroidSum / count - lower) / span;
        double totalIntensity = (double) count * profile.intensity();
        float lowerIntensity = (float) (totalIntensity * (1.0 - upperWeight));
        float upperIntensity = (float) (totalIntensity * upperWeight);
        if (!(lowerIntensity > 0.0f) || !(upperIntensity > 0.0f)
                || !Float.isFinite(lowerIntensity) || !Float.isFinite(upperIntensity)) {
            return 0;
        }

        if (blend < 1.0) {
            int changed = 0;
            for (int index = head; index >= 0; index = this.next[index]) {
                if (samePhotometry(profile, source.get(index))) {
                    float target = index == lowerIndex ? lowerIntensity : index == upperIndex ? upperIntensity : 0.0f;
                    if (this.blendIntensity(source, index, blend, target)) {
                        changed++;
                    }
                }
            }
            return changed;
        }

        for (int index = head; index >= 0; index = this.next[index]) {
            if (samePhotometry(profile, source.get(index))) {
                this.mergedIntensity[index] = REMOVED;
            }
        }
        this.mergedIntensity[lowerIndex] = lowerIntensity;
        this.mergedIntensity[upperIndex] = upperIntensity;
        return count - 2;
    }

    private static boolean before(final AdvancedLight a, final AdvancedLight b) {
        return Long.compareUnsigned(a.stableId(), b.stableId()) < 0;
    }

    private static double coordinate(final AdvancedLight light, final int axis) {
        return switch (axis) {
            case 0 -> light.x();
            case 1 -> light.y();
            default -> light.z();
        };
    }

    private static long cell(final AdvancedLight light, final int width, final int height) {
        return BlockPos.asLong((int) Math.floor(light.x() / width),
                (int) Math.floor(light.y() / height), (int) Math.floor(light.z() / width));
    }

    static boolean samePhotometry(final AdvancedLight a, final AdvancedLight b) {
        return a.radius() == b.radius() && a.red() == b.red() && a.green() == b.green()
                && a.blue() == b.blue() && a.intensity() == b.intensity()
                && a.priority() == b.priority();
    }
}
