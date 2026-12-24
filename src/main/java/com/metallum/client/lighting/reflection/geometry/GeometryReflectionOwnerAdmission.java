package com.metallum.client.lighting.reflection.geometry;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Small CPU-only selector for the fixed per-frame reflected-model owner budget. */
public final class GeometryReflectionOwnerAdmission {
    public static final int MAX_OWNERS = 4;
    public static final int MAX_DYNAMIC_OWNERS = 8;
    public static final int MAX_RETAINED_OWNERS = 32;

    private GeometryReflectionOwnerAdmission() { }

    /** Lower camera distance wins; UUID provides a stable order for equal priorities. */
    public record Candidate(UUID owner, double distanceSquared) {
        public Candidate {
            if (owner == null || !Double.isFinite(distanceSquared) || distanceSquared < 0.0) {
                throw new IllegalArgumentException("invalid reflection owner candidate");
            }
        }
    }

    /** Retains only the best owners within the selected renderer's fixed bound. */
    public static final class Selection {
        private final UUID[] owners;
        private final double[] distancesSquared;
        private final UUID preferredOwner;
        private int size;

        public Selection() { this(null, MAX_OWNERS); }

        private Selection(UUID preferredOwner, int maxOwners) {
            this.preferredOwner = preferredOwner;
            owners = new UUID[maxOwners];
            distancesSquared = new double[maxOwners];
        }

        public void offer(Candidate candidate) {
            if (candidate != null) offer(candidate.owner(), candidate.distanceSquared());
        }

        public void offer(UUID owner, double distanceSquared) {
            if (owner == null || !Double.isFinite(distanceSquared) || distanceSquared < 0.0) return;
            for (int i = 0; i < size; i++) {
                if (owners[i].equals(owner)) {
                    if (compare(distanceSquared, owner, i) < 0) {
                        distancesSquared[i] = distanceSquared;
                        sort();
                    }
                    return;
                }
            }
            if (size < owners.length) {
                owners[size] = owner;
                distancesSquared[size] = distanceSquared;
                size++;
                sort();
                return;
            }
            if (compare(distanceSquared, owner, size - 1) < 0) {
                owners[size - 1] = owner;
                distancesSquared[size - 1] = distanceSquared;
                sort();
            }
        }

        public boolean admits(UUID owner) {
            if (owner == null) return false;
            for (int i = 0; i < size; i++) if (owners[i].equals(owner)) return true;
            return false;
        }

        public List<Candidate> snapshot() {
            List<Candidate> result = new ArrayList<>(size);
            for (int i = 0; i < size; i++) result.add(new Candidate(owners[i], distancesSquared[i]));
            return List.copyOf(result);
        }

        private int compare(double distanceSquared, UUID owner, int index) {
            int priority = Boolean.compare(owners[index].equals(preferredOwner), owner.equals(preferredOwner));
            if (priority != 0) return priority;
            int distance = Double.compare(distanceSquared, distancesSquared[index]);
            return distance != 0 ? distance : owner.compareTo(owners[index]);
        }

        private void sort() {
            for (int i = 1; i < size; i++) {
                int j = i;
                while (j > 0 && compare(distancesSquared[j], owners[j], j - 1) < 0) {
                    UUID owner = owners[j - 1];
                    owners[j - 1] = owners[j];
                    owners[j] = owner;
                    double distance = distancesSquared[j - 1];
                    distancesSquared[j - 1] = distancesSquared[j];
                    distancesSquared[j] = distance;
                    j--;
                }
            }
        }
    }

    /** Per-submit-storage prepass with bounded live-owner observation for immediate revocation. */
    public static final class Frame {
        private final Selection selection;
        private final Set<UUID> retainedAtStart = new HashSet<>(MAX_RETAINED_OWNERS);
        private final LinkedHashSet<UUID> observedRetained = new LinkedHashSet<>();

        public Frame() { this(null, null); }

        public Frame(Iterable<UUID> retainedOwners) {
            this(retainedOwners, null);
        }

        public Frame(Iterable<UUID> retainedOwners, UUID preferredOwner) {
            this(retainedOwners, preferredOwner, MAX_OWNERS);
        }

        Frame(Iterable<UUID> retainedOwners, UUID preferredOwner, int maxOwners) {
            selection = new Selection(preferredOwner, maxOwners);
            if (retainedOwners == null) return;
            for (UUID owner : retainedOwners) {
                if (owner != null && retainedAtStart.size() < MAX_RETAINED_OWNERS) retainedAtStart.add(owner);
            }
        }

        public void offer(Candidate candidate, boolean wasRetained) {
            if (candidate != null) offer(candidate.owner(), candidate.distanceSquared(), wasRetained);
        }

        public void offer(UUID owner, double distanceSquared) {
            offer(owner, distanceSquared, retainedAtStart.contains(owner));
        }

        private void offer(UUID owner, double distanceSquared, boolean wasRetained) {
            if (owner == null || !Double.isFinite(distanceSquared) || distanceSquared < 0.0) return;
            selection.offer(owner, distanceSquared);
            if (wasRetained && observedRetained.size() < MAX_RETAINED_OWNERS) observedRetained.add(owner);
        }

        public boolean admits(UUID owner) { return selection.admits(owner); }

        /** Retire only previously retained owners that were submitted and lost this frame's cap. */
        public boolean shouldRevokeRetained(UUID owner) {
            return owner != null && observedRetained.contains(owner) && !selection.admits(owner);
        }

        public List<Candidate> selected() { return selection.snapshot(); }
    }
}
