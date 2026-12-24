package com.metallum.client.gi.semantic;

import org.jspecify.annotations.Nullable;

/** Immutable issued receipt from this actual Sodium task; does not consume/admit GI work. */
public interface GiSemanticIssuedTaskSlot {
    @Nullable GiSemanticSectionTask metallum$issuedGiSemanticTask();
}
