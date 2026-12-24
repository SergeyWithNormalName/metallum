package com.metallum.client.gi.capture;

import com.metallum.client.gi.semantic.GiSemanticMaterial;
import com.metallum.client.gi.semantic.GiSemanticMedium;
import com.metallum.client.gi.semantic.GiSemanticPalette;
import com.metallum.client.gi.semantic.GiSemanticQuadObservation;

import java.util.ArrayList;
import java.util.List;

/** Value-only copy of one terrain quad. It retains no sprite, image, or light array. */
public record GiSemanticQuadSample(
        int localIndex,
        String canonicalKey,
        GiSemanticMaterial material,
        GiSemanticMedium medium,
        float normalX,
        float normalY,
        float normalZ,
        float normalizedArea,
        float red,
        float green,
        float blue,
        int provenance
) {
    /** Distributes area over signed axes, preserving diagonal face weights deterministically. */
    public List<Observation> observations(
            final float emissionRed,
            final float emissionGreen,
            final float emissionBlue,
            final int emissionLevel
    ) {
        float total = Math.abs(this.normalX) + Math.abs(this.normalY) + Math.abs(this.normalZ);
        List<Observation> result = new ArrayList<>(3);
        addAxis(result, this.normalX, 1, this.normalizedArea * Math.abs(this.normalX) / total,
                emissionRed, emissionGreen, emissionBlue, emissionLevel);
        addAxis(result, this.normalY, 4, this.normalizedArea * Math.abs(this.normalY) / total,
                emissionRed, emissionGreen, emissionBlue, emissionLevel);
        addAxis(result, this.normalZ, 16, this.normalizedArea * Math.abs(this.normalZ) / total,
                emissionRed, emissionGreen, emissionBlue, emissionLevel);
        return result;
    }

    public GiSemanticPalette.Seed paletteSeed(
            final float emissionRed,
            final float emissionGreen,
            final float emissionBlue,
            final int emissionLevel
    ) {
        return new GiSemanticPalette.Seed(
                this.canonicalKey, this.material, this.medium,
                this.red, this.green, this.blue,
                emissionRed, emissionGreen, emissionBlue,
                Math.clamp(emissionLevel, 0, 15) / 15.0F,
                this.provenance
        );
    }

    private void addAxis(
            final List<Observation> result,
            final float signedNormal,
            final int positiveFaceBit,
            final float area,
            final float emissionRed,
            final float emissionGreen,
            final float emissionBlue,
            final int emissionLevel
    ) {
        if (!(area > 0.0F)) return;
        int face = signedNormal < 0.0F ? positiveFaceBit : positiveFaceBit << 1;
        GiSemanticQuadObservation observation = GiSemanticQuadObservation.fromLinear(
                this.localIndex,
                face == 1 ? -1 : face == 2 ? 1 : 0,
                face == 4 ? -1 : face == 8 ? 1 : 0,
                face == 16 ? -1 : face == 32 ? 1 : 0,
                this.canonicalKey,
                this.red, this.green, this.blue,
                emissionRed, emissionGreen, emissionBlue,
                Math.clamp(emissionLevel, 0, 15) / 15.0F,
                Math.clamp(area, 1.0F / 65535.0F, 1.0F),
                this.provenance
        );
        result.add(new Observation(observation));
    }

    public record Observation(GiSemanticQuadObservation quad) {
        public void submit() {
            GiSemanticCaptureScope.observe(this.quad);
        }
    }
}
