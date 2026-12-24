package com.metallum.client.material.labpbr;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Walks known model nodes completely and reports unknown nodes without hiding known siblings. */
final class ThinSssModelGraphWalker<M, P> {
    enum Kind { PART, WEIGHTED, MULTIPART, UNKNOWN }

    record Node<M, P>(Kind kind, P part, List<M> children) {
        static <M, P> Node<M, P> part(P part) { return new Node<>(Kind.PART, part, List.of()); }
        static <M, P> Node<M, P> children(Kind kind, List<M> children) {
            if (kind != Kind.WEIGHTED && kind != Kind.MULTIPART) throw new IllegalArgumentException("not a child node");
            return new Node<>(kind, null, List.copyOf(children));
        }
        static <M, P> Node<M, P> unknown() { return new Node<>(Kind.UNKNOWN, null, List.of()); }
    }

    @FunctionalInterface
    interface Access<M, P> { Node<M, P> inspect(M model); }

    private ThinSssModelGraphWalker() {}

    /**
     * Returns false if any branch was not enumerable. Known siblings are still visited, so a
     * caller can retain proven target sprites while separately failing closed on unknown use.
     */
    static <M, P> boolean walk(M root, Access<M, P> access, Consumer<P> partConsumer,
            Consumer<M> unknownConsumer) {
        Set<M> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        return walk(root, access, partConsumer, unknownConsumer, seen);
    }

    private static <M, P> boolean walk(M model, Access<M, P> access, Consumer<P> partConsumer,
            Consumer<M> unknownConsumer, Set<M> seen) {
        if (model == null) {
            unknownConsumer.accept(null);
            return false;
        }
        if (!seen.add(model)) return true;
        Node<M, P> node = access.inspect(model);
        if (node == null) {
            unknownConsumer.accept(model);
            return false;
        }
        switch (node.kind()) {
            case PART -> {
                if (node.part() == null) {
                    unknownConsumer.accept(model);
                    return false;
                }
                partConsumer.accept(node.part());
                return true;
            }
            case WEIGHTED, MULTIPART -> {
                boolean complete = true;
                for (M child : node.children()) {
                    if (!walk(child, access, partConsumer, unknownConsumer, seen)) complete = false;
                }
                return complete;
            }
            case UNKNOWN -> {
                unknownConsumer.accept(model);
                return false;
            }
        }
        throw new AssertionError("Unhandled model graph kind");
    }
}
