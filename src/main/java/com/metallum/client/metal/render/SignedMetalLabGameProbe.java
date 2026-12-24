package com.metallum.client.metal.render;

import com.metallum.Metallum;
import com.metallum.client.hdr.MetallumMaterialPreflightGate;
import com.metallum.client.metal.render.bridge.SignedMetalLabNative;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;

/** User-facing Geometry startup acquisition; this is runtime admission, not quality acceptance.
 * Warm primary draws supply the real covering inventory; after a normal submit, cold preflight
 * measures CURRENT producer mapping/PSOs and installs the guarded path with its private L6
 * packet suffix. Unknown writers still cancel correction and require a fresh cold retry.
 * Optional shader-file diagnostics remain separately gated by exact lab identity. */
final class SignedMetalLabGameProbe {
    private static final boolean ENABLED = SignedMetalLabNative.requested();
    private static final boolean DIAGNOSTICS_ENABLED =
            "1".equals(System.getenv("METALLUM_METAL_DELTA_LAB"))
                    && "1".equals(System.getenv("METALLUM_METAL_DELTA_PROBE"))
                    && Boolean.getBoolean("metallum.metal_delta_lab")
                    && Boolean.getBoolean("metallum.metal_delta_probe");
    private static final String DIAGNOSTIC_ARTIFACT =
            System.getProperty("metallum.metal_delta_probe_artifact", "");
    private static volatile int diagnosticArtifactState;
    private final MetalDevice device;
    private final LinkedHashSet<RenderPipeline> covering = new LinkedHashSet<>();
    private long generation = Long.MIN_VALUE, material = Long.MIN_VALUE, lastNewPipeline = Long.MIN_VALUE;
    private long lastDirectHdrSubmit = Long.MIN_VALUE;
    private Object primary;
    private int worldSubmits, attempts;
    private boolean drewPrimary, directHdrObserved, inventoryChanged;
    private String observedRuntimeOrigin;

    /** Only this audited vanilla world writer is admitted before its first observed draw. */
    static boolean seedKnownCoverage(java.util.Set<RenderPipeline> pipelines) {
        return pipelines.add(RenderPipelines.LINES);
    }

    SignedMetalLabGameProbe(MetalDevice device) { this.device = device; }
    static boolean enabled() { return ENABLED; }
    boolean hasObservedRuntimeOrigin(String origin) {
        return ENABLED && origin != null && origin.equals(this.observedRuntimeOrigin);
    }

    private static com.mojang.blaze3d.pipeline.RenderTarget primaryTarget() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft == null || minecraft.gameRenderer == null ? null : minecraft.gameRenderer.mainRenderTarget();
    }

    void observe(RenderPipeline pipeline, MetalGpuTexture color, boolean actualDrawBinding) {
        if (!ENABLED || pipeline == null || !this.device.isMaterialWorldPassActive()) return;
        var target = primaryTarget();
        if (target == null || target.getColorTexture() != color) return;
        this.drewPrimary |= actualDrawBinding;
        if (this.covering.add(pipeline)) {
            this.lastNewPipeline = this.device.signedMetalLabSubmitIndex();
            this.inventoryChanged = true;
        }
    }

    void observeHdr(MetalGpuTexture source, boolean direct) {
        if (!ENABLED) return;
        var target = primaryTarget();
        if (target != null && target.getColorTexture() == source) {
            this.directHdrObserved = direct;
            this.lastDirectHdrSubmit = this.device.signedMetalLabSubmitIndex();
        }
    }

    void afterSubmit(long submit) {
        if (!ENABLED) return;
        long currentGeneration = this.device.signedMetalLabRendererGeneration();
        long currentMaterial = MetallumMaterialPreflightGate.epoch();
        var currentPrimary = primaryTarget();
        if (this.generation != currentGeneration || this.material != currentMaterial || this.primary != currentPrimary) {
            this.device.uninstallSignedMetalLabGeneration();
            this.generation = currentGeneration; this.material = currentMaterial; this.primary = currentPrimary;
            this.covering.clear(); this.worldSubmits = 0; this.attempts = 0;
            this.observedRuntimeOrigin = null;
            this.inventoryChanged = seedKnownCoverage(this.covering);
            this.drewPrimary = false; this.directHdrObserved = false;
            this.lastNewPipeline = submit;
            this.lastDirectHdrSubmit = Long.MIN_VALUE;
            return;
        }
        if (this.drewPrimary) this.worldSubmits++;
        this.drewPrimary = false;
        if (this.device.hasSignedMetalLabGeneration()) {
            if (!this.inventoryChanged) return;
            this.device.uninstallSignedMetalLabGeneration();
        }
        if (this.attempts >= 3) return;
        if (this.worldSubmits < 60 || submit - this.lastNewPipeline < 30
                || this.covering.isEmpty() || !this.directHdrObserved || this.lastDirectHdrSubmit != submit - 1) {
            if (Metallum.LOGGER.isDebugEnabled() && this.worldSubmits >= 60 && submit % 60 == 0) {
                Metallum.LOGGER.debug("SIGNED_METAL_GAME_PROBE WARMING submit={} draw_binding_submits={} covering={} "
                        + "quiet_submits={} last_direct_hdr_submit={} direct_hdr={} qualified=false", submit,
                        this.worldSubmits, this.covering.size(), submit - this.lastNewPipeline,
                        this.lastDirectHdrSubmit, this.directHdrObserved);
            }
            return;
        }
        this.attempts++;
        this.lastNewPipeline = submit; this.inventoryChanged = false;
        try {
            // Compatibility check only: probe and Panama bridge must come from one packaged
            // JAR. This runtime origin is not a signature, approval, or acceptance attestation.
            Path origin = runtimeBundleOrigin();
            this.observedRuntimeOrigin = origin.toString();
            var ring = this.device.signedMetalLabOwnedPacketRing();
            if (ring == null || this.device.signedMetalLabOwnedPacketBase(ring) != SignedMetalLabPacketLayout.ORDINARY_BYTES)
                throw new IllegalStateException("exact private L6 packet suffix absent");
            SignedMetalLabRasterParams.EmittedClipMapping mapping = null;
            for (RenderPipeline pipeline : this.covering) {
                if (!this.device.preflightSignedMetalLabPipeline(pipeline))
                    throw new IllegalStateException("covering preflight refused: " + pipeline.getLocation());
                var compiled = this.device.getOrCompilePipeline(pipeline);
                var next = compiled.signedMetalLabProducerMapping();
                if (next != null) {
                    if (mapping != null && mapping != next) throw new IllegalStateException("mixed producer clip mapping");
                    mapping = next;
                }
            }
            if (mapping == null) throw new IllegalStateException("no current Geometry producer in observed world inventory");
            var acquisition = new SignedMetalLabGenerationOwner.ObservedRuntimeAdmission(
                    this.observedRuntimeOrigin, currentGeneration, currentMaterial, mapping);
            if (!this.device.installSignedMetalLabRuntime(acquisition, this.covering))
                throw new IllegalStateException("cold generation/PSO/scene/native owner admission refused");
            Metallum.LOGGER.info("SIGNED_METAL_GAME_PROBE RUNTIME_ADMITTED origin_coherent={} generation={} material={} "
                    + "mapping={} covering={} ring_bytes={} packet_base={} qualified=false",
                    origin.equals(Path.of(MetalNativeBridge.class.getProtectionDomain()
                            .getCodeSource().getLocation().toURI()).toRealPath()),
                    currentGeneration, currentMaterial, mapping,
                    this.covering.stream().map(p -> p.getLocation().toString()).toList(), ring.size(),
                    this.device.signedMetalLabOwnedPacketBase(ring));
        } catch (RuntimeException | com.mojang.blaze3d.vulkan.glsl.ShaderCompileException
                 | java.io.IOException | java.net.URISyntaxException failure) {
            this.device.uninstallSignedMetalLabGeneration();
            Metallum.LOGGER.warn("SIGNED_METAL_GAME_PROBE BLOCKED attempt={} qualified=false reason={}", this.attempts,
                    failure.toString());
        }
    }

    /** Cold preflight only. These are the actual production variant strings selected by the
     * live pipeline/cache, including real flavor preparation/resource remap and sidecar patches. */
    static void recordCodegen(RenderPipeline pipeline, com.metallum.client.hdr.HdrShaderFlavor flavor,
                              MetalCompiledRenderPipeline.ShaderVariantSource variant) {
        if (!diagnosticArtifactMatches()) return;
        try {
            Path directory = Path.of(System.getProperty("metallum.metal_delta_probe_output", "roughness-game-probe"));
            Files.createDirectories(directory);
            String name = pipeline.getLocation().toString().replaceAll("[^a-zA-Z0-9_.-]", "_") + "-" + flavor;
            Files.writeString(directory.resolve(name + ".vertex.metal"), variant.vertexMsl());
            Files.writeString(directory.resolve(name + ".fragment.metal"), variant.fragmentMsl());
            Files.writeString(directory.resolve(name + ".resources.txt"), variant.resources().toString()
                    + "\nkind=" + variant.signedMetalLabWriterKind() + "\nqualified=false\n");
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("actual production codegen receipt could not be saved", failure);
        }
    }

    private static Path runtimeBundleOrigin() throws java.io.IOException, java.net.URISyntaxException {
        Path origin = Path.of(SignedMetalLabGameProbe.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI()).toRealPath();
        Path bridgeOrigin = Path.of(MetalNativeBridge.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI()).toRealPath();
        if (!Files.isRegularFile(origin) || !origin.toString().endsWith(".jar") || !origin.equals(bridgeOrigin))
            throw new IllegalStateException("probe and native bridge do not share a packaged JAR origin");
        return origin;
    }

    /** The old exact-artifact identity is retained only for optional lab MSL receipts. */
    private static boolean diagnosticArtifactMatches() {
        if (!DIAGNOSTICS_ENABLED) return false;
        int state = diagnosticArtifactState;
        if (state != 0) return state > 0;
        synchronized (SignedMetalLabGameProbe.class) {
            if (diagnosticArtifactState != 0) return diagnosticArtifactState > 0;
            boolean matched = false;
            try {
                if (DIAGNOSTIC_ARTIFACT.matches("[0-9a-f]{64}")) {
                    Path origin = runtimeBundleOrigin();
                    var digest = java.security.MessageDigest.getInstance("SHA-256");
                    try (var stream = Files.newInputStream(origin)) {
                        byte[] bytes = new byte[8192]; int length;
                        while ((length = stream.read(bytes)) != -1) digest.update(bytes, 0, length);
                    }
                    matched = DIAGNOSTIC_ARTIFACT.equals(java.util.HexFormat.of().formatHex(digest.digest()));
                }
            } catch (Exception ignored) {
                matched = false;
            }
            diagnosticArtifactState = matched ? 1 : -1;
            return matched;
        }
    }
}
