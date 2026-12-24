package com.metallum.client.lighting.reflection.geometry;

import com.metallum.client.gi.semantic.GiSemanticIssuedTaskSlot;
import com.metallum.client.gi.semantic.GiSemanticResidentSlot;
import com.metallum.client.gi.semantic.GiSemanticSectionTask;

/** Optional read-only adapters for builds where the independent GI mixin is not woven. */
public final class GeometryReflectionGiInterop {
    private GeometryReflectionGiInterop() {}

    /** Returns only a task actually carried by this object; absence never creates authority. */
    public static GiSemanticSectionTask issuedTask(Object task) {
        return task instanceof GiSemanticIssuedTaskSlot slot ? slot.metallum$issuedGiSemanticTask() : null;
    }

    /** Returns only an existing resident interface; absence is a source-current barrier. */
    public static GiSemanticResidentSlot residentSlot(Object section) {
        return section instanceof GiSemanticResidentSlot resident ? resident : null;
    }
}
