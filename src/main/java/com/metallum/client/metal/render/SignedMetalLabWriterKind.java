package com.metallum.client.metal.render;

/** Metadata associated with the exact successfully compiled GLSL module, never guessed from
 * emitted MSL comments. Source-only lab preflight does not attest compiler/runtime correctness.
 */
enum SignedMetalLabWriterKind { NONE, ZERO_ONLY, GEOMETRY_NEUTRAL_METAL }
