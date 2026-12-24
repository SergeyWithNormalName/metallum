package com.metallum.client.gui.style;

import com.metallum.Metallum;
import com.metallum.client.hdr.HdrConfig;
import com.metallum.client.hdr.HdrUiRenderTarget;
import com.metallum.client.lighting.GodRayVisibilityDiagnostic;
import com.metallum.client.material.labpbr.ThinSssConfig;
import com.metallum.client.metal.render.MetalDevice;
import com.metallum.client.metal.render.MetalHdrFrame;
import com.metallum.client.renderer.style.VisualStyleRuntime;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * Coordinates zero-overhead, zero-flicker GPU-to-GPU capture of the clean graded Minecraft world frame
 * prior to menu blur/darkening and GUI rendering when the Style Editor is open in live World mode.
 */
public final class LiveWorldPreviewCapturer {
    public enum BaseCapturePhase {
        IDLE,
        NEED_BASE_CAPTURE,
        CAPTURING_BASE_THIS_FRAME,
        READY
    }

    /** Pure deterministic state machine for 1-frame Base style capture (unit-testable without Metal GPU). */
    public static final class BaseCaptureStateMachine {
        private BaseCapturePhase phase = BaseCapturePhase.IDLE;
        private Object lastBaseKey;

        public BaseCapturePhase phase() {
            return phase;
        }

        public void updateInputs(final boolean activeWorldCompare, final Object baseKey) {
            if (!activeWorldCompare) {
                if (phase != BaseCapturePhase.IDLE) {
                    phase = BaseCapturePhase.IDLE;
                }
                lastBaseKey = null;
                return;
            }
            if (!Objects.equals(baseKey, lastBaseKey) || phase == BaseCapturePhase.IDLE) {
                lastBaseKey = baseKey;
                phase = BaseCapturePhase.NEED_BASE_CAPTURE;
            }
        }

        /** Called at world-frame HEAD before world uniforms are published. Returns true if this frame should render Base. */
        public boolean beginWorldFrame() {
            if (phase == BaseCapturePhase.NEED_BASE_CAPTURE) {
                phase = BaseCapturePhase.CAPTURING_BASE_THIS_FRAME;
                return true;
            }
            return false;
        }

        /** Called after world post-process capture; returns true if captured into liveBaseTexture and Draft must restore. */
        public boolean consumeCaptureTargetIsBase() {
            if (phase == BaseCapturePhase.CAPTURING_BASE_THIS_FRAME) {
                phase = BaseCapturePhase.READY;
                return true;
            }
            return false;
        }

        public void invalidate() {
            lastBaseKey = null;
            phase = phase == BaseCapturePhase.IDLE ? BaseCapturePhase.IDLE : BaseCapturePhase.NEED_BASE_CAPTURE;
        }

        public void reset() {
            lastBaseKey = null;
            phase = BaseCapturePhase.IDLE;
        }
    }

    private record BaseKey(
            Object parentProfile,
            Object parentPostProcess,
            Object parentOverrides,
            PreviewCondition condition,
            int winWidth,
            int winHeight,
            int levelIdentity
    ) { }

    private static final LiveWorldPreviewCapturer INSTANCE = new LiveWorldPreviewCapturer();

    private final BaseCaptureStateMachine stateMachine = new BaseCaptureStateMachine();
    private volatile boolean editorActive;
    private volatile PreviewSourceMode effectiveSourceMode = PreviewSourceMode.SCENE;
    private volatile boolean compareEnabled;
    private volatile PreviewCondition activeCondition;
    @Nullable
    private volatile StyleDraft activeDraft;

    @Nullable
    private MetalDevice boundDevice;
    @Nullable
    private GpuTexture liveDraftTexture;
    @Nullable
    private GpuTextureView liveDraftView;
    @Nullable
    private GpuTexture liveBaseTexture;
    @Nullable
    private GpuTextureView liveBaseView;
    private boolean draftCapturedOnce;
    private boolean baseCapturedOnce;
    private boolean captureFailureLogged;

    private LiveWorldPreviewCapturer() {
    }

    public static LiveWorldPreviewCapturer instance() {
        return INSTANCE;
    }

    public void updateEditorState(
            final boolean editorOpen,
            final PreviewSourceMode sourceMode,
            final PreviewCondition condition,
            final boolean compareEnabled,
            @Nullable final StyleDraft draft
    ) {
        this.editorActive = editorOpen;
        PreviewSourceMode safeMode = sourceMode != null ? sourceMode : PreviewSourceMode.SCENE;
        this.effectiveSourceMode = safeMode;
        this.activeCondition = condition;
        this.compareEnabled = compareEnabled;
        this.activeDraft = draft;

        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (Throwable ignored) {
        }
        boolean worldLoaded = mc != null && mc.level != null;
        boolean worldCompare = editorOpen && safeMode == PreviewSourceMode.WORLD && compareEnabled && worldLoaded && draft != null;
        Object key = worldCompare ? buildBaseKey(mc, draft, condition) : null;
        if (!worldCompare) {
            this.baseCapturedOnce = false;
        }
        if (!editorOpen || safeMode != PreviewSourceMode.WORLD || !worldLoaded) {
            this.draftCapturedOnce = false;
        }
        this.stateMachine.updateInputs(worldCompare, key);
    }

    private static BaseKey buildBaseKey(
            final Minecraft mc,
            final StyleDraft draft,
            final PreviewCondition condition
    ) {
        int winW = mc.getWindow() != null ? mc.getWindow().getWidth() : 0;
        int winH = mc.getWindow() != null ? mc.getWindow().getHeight() : 0;
        int lvlHash = System.identityHashCode(mc.level);
        return new BaseKey(
                draft.parentProfile(),
                draft.parentPostProcess(),
                draft.parentOverrides(),
                condition,
                winW,
                winH,
                lvlHash
        );
    }

    public void onEditorDisposed() {
        this.editorActive = false;
        this.effectiveSourceMode = PreviewSourceMode.SCENE;
        this.compareEnabled = false;
        this.activeDraft = null;
        this.stateMachine.reset();
        releaseGpuResources();
    }

    public static void closeIfInitialized() {
        INSTANCE.editorActive = false;
        INSTANCE.activeDraft = null;
        INSTANCE.stateMachine.reset();
        INSTANCE.releaseGpuResources();
    }

    /** Called from {@code HdrSceneCaptureMixin} at {@code GameRenderer.render HEAD}. Zero work when editor closed. */
    public static void onBeginWorldFrame() {
        INSTANCE.beginWorldFrameInternal();
    }

    private void beginWorldFrameInternal() {
        if (!editorActive || effectiveSourceMode != PreviewSourceMode.WORLD || activeDraft == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            stateMachine.reset();
            return;
        }
        if (stateMachine.beginWorldFrame()) {
            StyleDraft baseDraft = activeDraft.asParentBaselineDraft();
            applyTransientAppearance(baseDraft);
        }
    }

    /** Called from {@code GuiRendererHdrMixin} after {@code HdrUiRenderTarget.begin} and strictly before blur/GUI. */
    public static void onCaptureAfterWorldBeforeGui(final RenderTarget mainTarget) {
        INSTANCE.captureAfterWorldInternal(mainTarget);
    }

    private void captureAfterWorldInternal(final RenderTarget mainTarget) {
        if (!editorActive || effectiveSourceMode != PreviewSourceMode.WORLD || activeDraft == null || mainTarget == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        MetalDevice device = MetalDevice.getInstance();
        if (device == null || !RenderSystem.isOnRenderThread()) {
            restoreDraftOnAbort();
            return;
        }

        boolean captureBase = stateMachine.consumeCaptureTargetIsBase();
        RenderTarget activeUi = HdrUiRenderTarget.activeTarget();
        GpuTexture sourceTexture;
        boolean applyGrading;
        if (activeUi != null && activeUi.getColorTexture() != null && !activeUi.getColorTexture().isClosed()) {
            HdrUiRenderTarget.ensureBackdropMaterialized();
            sourceTexture = activeUi.getColorTexture();
            applyGrading = !MetalHdrFrame.isSpatialHdrPrecomposed(mainTarget.getColorTextureView());
        } else {
            sourceTexture = mainTarget.getColorTexture();
            applyGrading = true;
        }

        try {
            if (sourceTexture == null || sourceTexture.isClosed() || !ensureGpuTargets(device)) {
                return;
            }
            GpuTexture destination = captureBase ? liveBaseTexture : liveDraftTexture;
            if (destination == null || destination.isClosed()) {
                return;
            }
            boolean captured = device.captureLiveWorldPreviewOnRenderThread(sourceTexture, destination, applyGrading);
            if (captured) {
                if (captureBase) {
                    baseCapturedOnce = true;
                } else {
                    draftCapturedOnce = true;
                }
            }
        } finally {
            if (captureBase) {
                applyTransientAppearance(activeDraft);
            }
        }
    }

    private void restoreDraftOnAbort() {
        if (stateMachine.consumeCaptureTargetIsBase() && activeDraft != null) {
            applyTransientAppearance(activeDraft);
        }
    }

    private static void applyTransientAppearance(final StyleDraft draft) {
        if (draft == null) {
            return;
        }
        VisualStyleRuntime.setFullAppearance(
                draft.styleId(),
                draft.baseStyle(),
                draft.customization(),
                draft.effectiveProfile(),
                draft.colorGrading(),
                draft.overrides()
        );
        MetalDevice device = MetalDevice.getInstance();
        if (device != null) {
            HdrConfig cur = device.hdrConfig();
            device.previewHdrConfig(new HdrConfig(
                    cur.mode(), cur.sourceEncoding(),
                    draft.hdrStrength(), draft.bloomStrength(),
                    cur.diagnosticPattern(), cur.experimentalFp16()
            ));
        }
        GodRayVisibilityDiagnostic.setIntensity(draft.godRayIntensity());
        ThinSssConfig.setRuntimeStrength(draft.thinSssStrength());
    }

    @Nullable
    public GpuTextureView draftTextureView() {
        return (draftCapturedOnce && liveDraftView != null && !liveDraftView.isClosed()) ? liveDraftView : null;
    }

    @Nullable
    public GpuTextureView baseTextureView() {
        return (baseCapturedOnce && liveBaseView != null && !liveBaseView.isClosed()) ? liveBaseView : null;
    }

    private boolean ensureGpuTargets(final MetalDevice device) {
        if (boundDevice != device) {
            releaseGpuResources();
            boundDevice = device;
        }
        if (liveDraftTexture == null || liveDraftTexture.isClosed()
                || liveBaseTexture == null || liveBaseTexture.isClosed()) {
            releaseGpuTargetsOnly();
            try {
                liveDraftTexture = device.createTexture(
                        "Metallum Live Preview Draft 480x270",
                        GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT,
                        GpuFormat.RGBA8_UNORM,
                        StylePreviewUniformsAbi.PREVIEW_WIDTH,
                        StylePreviewUniformsAbi.PREVIEW_HEIGHT,
                        1,
                        1
                );
                liveDraftView = device.createTextureView(liveDraftTexture);
                liveBaseTexture = device.createTexture(
                        "Metallum Live Preview Base 480x270",
                        GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT,
                        GpuFormat.RGBA8_UNORM,
                        StylePreviewUniformsAbi.PREVIEW_WIDTH,
                        StylePreviewUniformsAbi.PREVIEW_HEIGHT,
                        1,
                        1
                );
                liveBaseView = device.createTextureView(liveBaseTexture);
                draftCapturedOnce = false;
                baseCapturedOnce = false;
            } catch (RuntimeException exception) {
                releaseGpuTargetsOnly();
                if (!captureFailureLogged) {
                    captureFailureLogged = true;
                    Metallum.LOGGER.warn("Failed to allocate GPU textures for live world style preview", exception);
                }
                return false;
            }
        }
        return liveDraftView != null && !liveDraftView.isClosed()
                && liveBaseView != null && !liveBaseView.isClosed();
    }

    private void releaseGpuTargetsOnly() {
        draftCapturedOnce = false;
        baseCapturedOnce = false;
        if (liveDraftView != null) {
            if (!liveDraftView.isClosed()) {
                liveDraftView.close();
            }
            liveDraftView = null;
        }
        if (liveDraftTexture != null) {
            if (!liveDraftTexture.isClosed()) {
                liveDraftTexture.close();
            }
            liveDraftTexture = null;
        }
        if (liveBaseView != null) {
            if (!liveBaseView.isClosed()) {
                liveBaseView.close();
            }
            liveBaseView = null;
        }
        if (liveBaseTexture != null) {
            if (!liveBaseTexture.isClosed()) {
                liveBaseTexture.close();
            }
            liveBaseTexture = null;
        }
    }

    public void releaseGpuResources() {
        releaseGpuTargetsOnly();
        boundDevice = null;
    }
}
