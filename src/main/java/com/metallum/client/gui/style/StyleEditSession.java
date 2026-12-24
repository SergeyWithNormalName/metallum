package com.metallum.client.gui.style;

import com.metallum.client.hdr.HdrConfig;
import com.metallum.client.lighting.GodRayVisibilityDiagnostic;
import com.metallum.client.material.labpbr.ThinSssConfig;
import com.metallum.client.renderer.RendererConfig;
import com.metallum.client.renderer.style.AppearancePreset;
import com.metallum.client.renderer.style.AppearanceSettings;
import com.metallum.client.renderer.style.ColorGradingProfile;
import com.metallum.client.renderer.style.LutRegistry;
import com.metallum.client.renderer.style.StyleContext;
import com.metallum.client.renderer.style.StyleContextOverrides;
import com.metallum.client.renderer.style.StyleCustomization;
import com.metallum.client.renderer.style.VisualStyle;
import com.metallum.client.renderer.style.VisualStyleDefinition;
import com.metallum.client.renderer.style.VisualStyleProfile;
import com.metallum.client.renderer.style.VisualStyleRegistry;
import com.metallum.client.renderer.style.VisualStyleRuntime;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Stateful editing session managing the full {@link StyleDraft}, live GPU/CPU preview,
 * honest Cancel rollback, Commit persistence, and JSON preset repository CRUD.
 */
public final class StyleEditSession {
    public record Snapshot(
            String styleId,
            VisualStyle style,
            StyleCustomization customization,
            VisualStyleProfile profile,
            ColorGradingProfile colorGrading,
            HdrConfig hdrConfig,
            float godRayIntensity,
            float thinSssStrength,
            Optional<VisualStyleDefinition> activeFullDefinition,
            Optional<AppearancePreset> activePreset,
            StyleContextOverrides overrides
    ) {
        public Snapshot(
                final String styleId,
                final VisualStyle style,
                final StyleCustomization customization,
                final VisualStyleProfile profile,
                final ColorGradingProfile colorGrading,
                final HdrConfig hdrConfig,
                final float godRayIntensity,
                final float thinSssStrength,
                final Optional<VisualStyleDefinition> activeFullDefinition,
                final Optional<AppearancePreset> activePreset
        ) {
            this(styleId, style, customization, profile, colorGrading, hdrConfig,
                    godRayIntensity, thinSssStrength, activeFullDefinition, activePreset,
                    StyleContextOverrides.EMPTY);
        }

        public Snapshot {
            overrides = overrides != null ? overrides : StyleContextOverrides.EMPTY;
        }
    }

    public interface RuntimeBridge {
        Snapshot capture();
        void preview(StyleDraft draft, Snapshot baseline);
        void rollback(Snapshot baseline);
        void commit(StyleDraft draft, PresetEntry selectedPreset, boolean clearActiveOverride, Snapshot baseline) throws IOException;
    }

    public static final RuntimeBridge DEFAULT_BRIDGE = new RuntimeBridge() {
        @Override
        public Snapshot capture() {
            var device = com.metallum.client.metal.render.MetalDevice.getInstance();
            HdrConfig hdr = device != null ? device.hdrConfig() : HdrConfig.load();
            Optional<VisualStyleDefinition> activeFull = AppearanceSettings.loadActiveFullDefinition();
            Optional<AppearancePreset> activePreset = Optional.empty();
            try {
                activePreset = AppearanceSettings.store().loadActive();
            } catch (IOException ignored) {
                // Keep empty if unavailable; commit/rollback still preserve existing files.
            }
            return new Snapshot(
                    VisualStyleRuntime.activeStyleId(),
                    VisualStyleRuntime.activeStyle(),
                    VisualStyleRuntime.activeCustomization(),
                    VisualStyleRuntime.activeProfile(),
                    VisualStyleRuntime.activeColorGrading(),
                    hdr,
                    GodRayVisibilityDiagnostic.intensity(),
                    ThinSssConfig.runtimeStrength(),
                    activeFull,
                    activePreset,
                    VisualStyleRuntime.activeOverrides()
            );
        }

        @Override
        public void preview(final StyleDraft draft, final Snapshot baseline) {
            VisualStyleRuntime.setFullAppearance(
                    draft.styleId(),
                    draft.baseStyle(),
                    draft.customization(),
                    draft.effectiveProfile(),
                    draft.colorGrading(),
                    draft.overrides()
            );
            var device = com.metallum.client.metal.render.MetalDevice.getInstance();
            if (device != null) {
                if (baseline.hdrConfig() != null) {
                    HdrConfig cur = device.hdrConfig();
                    device.previewHdrConfig(new HdrConfig(
                            cur.mode(), cur.sourceEncoding(),
                            draft.hdrStrength(), draft.bloomStrength(),
                            cur.diagnosticPattern(), cur.experimentalFp16()
                    ));
                }
            }
            GodRayVisibilityDiagnostic.setIntensity(draft.godRayIntensity());
            ThinSssConfig.setRuntimeStrength(draft.thinSssStrength());
        }

        @Override
        public void rollback(final Snapshot baseline) {
            VisualStyleRuntime.setPreviewForcedContext(null);
            VisualStyleRuntime.resetContextBlender();
            VisualStyleRuntime.setFullAppearance(
                    baseline.styleId(),
                    baseline.style(),
                    baseline.customization(),
                    baseline.profile(),
                    baseline.colorGrading(),
                    baseline.overrides()
            );
            var device = com.metallum.client.metal.render.MetalDevice.getInstance();
            if (device != null) {
                if (baseline.hdrConfig() != null) {
                    device.previewHdrConfig(baseline.hdrConfig());
                }
                // Metal resolves the current context each frame. Pinning the old
                // profile here would also override later quick style selections.
                device.previewColorGrading(null);
            }
            GodRayVisibilityDiagnostic.setIntensity(baseline.godRayIntensity());
            ThinSssConfig.setRuntimeStrength(baseline.thinSssStrength());
        }

        @Override
        public void commit(
                final StyleDraft draft,
                final PresetEntry selectedPreset,
                final boolean clearActiveOverride,
                final Snapshot baseline
        ) throws IOException {
            VisualStyleDefinition activeDef = clearActiveOverride ? null : draft.toDefinition();
            var device = com.metallum.client.metal.render.MetalDevice.getInstance();
            HdrConfig currentHdr = device != null ? device.hdrConfig() : HdrConfig.load();
            HdrConfig updatedHdr = new HdrConfig(
                    currentHdr.mode(), currentHdr.sourceEncoding(),
                    draft.hdrStrength(), draft.bloomStrength(),
                    currentHdr.diagnosticPattern(), currentHdr.experimentalFp16()
            );
            AppearanceSettings.saveSelection(RendererConfig.load().withVisualStyle(draft.baseStyle()),
                    activeDef, draft.toAppearancePreset(), updatedHdr);
            VisualStyleRuntime.setPreviewForcedContext(null);
            if (device != null) {
                device.previewHdrConfig(updatedHdr);
                device.previewColorGrading(null);
            }

            if (clearActiveOverride) {

                VisualStyleRuntime.setFullAppearance(
                        selectedPreset.id(),
                        draft.baseStyle(),
                        draft.customization(),
                        draft.effectiveProfile(),
                        draft.colorGrading(),
                        draft.overrides()
                );
                GodRayVisibilityDiagnostic.setIntensity(draft.godRayIntensity());
                return;
            }

            VisualStyleRuntime.setFullAppearance(
                    activeDef.id(),
                    draft.baseStyle(),
                    draft.customization(),
                    draft.effectiveProfile(),
                    draft.colorGrading(),
                    draft.overrides()
            );
            GodRayVisibilityDiagnostic.setIntensity(draft.godRayIntensity());
        }
    };

    private final PresetRepository repository;
    private final RuntimeBridge bridge;
    private final Snapshot initialSnapshot;
    private List<PresetEntry> presets;
    private PresetEntry activeEntry;
    private StyleDraft draft;
    private boolean touched;

    public StyleEditSession(final PresetRepository repository, final RuntimeBridge bridge) throws IOException {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.bridge = Objects.requireNonNull(bridge, "bridge");
        this.initialSnapshot = bridge.capture();
        this.presets = List.copyOf(repository.listAll());
        initializeFromSnapshot();
    }

    private void initializeFromSnapshot() {
        Optional<VisualStyleDefinition> fullOpt = initialSnapshot.activeFullDefinition();
        if (fullOpt.isPresent()) {
            VisualStyleDefinition active = fullOpt.get();
            PresetEntry exactMatch = presets.stream()
                    .filter(entry -> entry.id().equals(active.id()))
                    .findFirst()
                    .orElse(null);
            if (exactMatch != null) {
                this.activeEntry = exactMatch;
                this.draft = StyleDraft.fromDefinition(
                        new VisualStyleDefinition(
                                exactMatch.id(),
                                exactMatch.name(),
                                exactMatch.definition().nameKey(),
                                exactMatch.definition().parentId(),
                                exactMatch.definition().sourceLayer(),
                                active.profile(),
                                active.postProcess(),
                                exactMatch.definition().userFilePath(),
                                active.overrides()
                        ),
                        exactMatch.parentDefinition()
                );
                return;
            }
            PresetEntry parentMatch = active.parentId() != null ? findByIdOrNull(active.parentId()) : null;
            if (parentMatch != null) {
                this.activeEntry = parentMatch;
                this.draft = StyleDraft.fromDefinition(active, parentMatch.definition())
                        .withName(parentMatch.name());
                return;
            }
            PresetEntry fallbackBuiltIn = findBuiltIn(active.closestLegacyStyle(VisualStyleRegistry.global()));
            this.activeEntry = fallbackBuiltIn;
            this.draft = StyleDraft.fromDefinition(active, fallbackBuiltIn.definition())
                    .withName(fallbackBuiltIn.name());
            return;
        }

        Optional<AppearancePreset> activeOpt = initialSnapshot.activePreset();
        if (activeOpt.isPresent()) {
            AppearancePreset active = activeOpt.get();
            StyleDraft activeDraft = StyleDraft.fromAppearancePreset(active);
            PresetEntry exactMatch = presets.stream()
                    .filter(entry -> !entry.builtIn()
                            && entry.name().equals(active.name())
                            && entry.toDraft().sameValues(activeDraft))
                    .findFirst()
                    .orElse(null);
            if (exactMatch != null) {
                this.activeEntry = exactMatch;
                this.draft = exactMatch.toDraft();
                return;
            }
            PresetEntry byName = presets.stream()
                    .filter(entry -> !entry.builtIn() && entry.name().equals(active.name()))
                    .findFirst()
                    .orElse(null);
            if (byName != null) {
                this.activeEntry = byName;
                this.draft = activeDraft;
                return;
            }
            this.activeEntry = findBuiltIn(active.style());
            this.draft = activeDraft.withName(activeEntry.name());
            return;
        }

        PresetEntry byRuntimeId = findByIdOrNull(initialSnapshot.styleId());
        PresetEntry resolved = byRuntimeId != null ? byRuntimeId : findBuiltIn(initialSnapshot.style());
        this.activeEntry = resolved;
        HdrConfig hdr = initialSnapshot.hdrConfig();
        VisualStyleDefinition.PostProcess post = new VisualStyleDefinition.PostProcess(
                hdr != null ? hdr.hdrStrength() : StyleDraft.DEFAULT_HDR_STRENGTH,
                hdr != null ? hdr.bloomStrength() : StyleDraft.DEFAULT_BLOOM_STRENGTH,
                initialSnapshot.godRayIntensity(),
                initialSnapshot.customization().sunsetWarmth(),
                initialSnapshot.thinSssStrength(),
                initialSnapshot.colorGrading() != null ? initialSnapshot.colorGrading() : ColorGradingProfile.DEFAULTS
        );
        StyleDraft baseDraft = resolved.toDraft();
        StyleContextOverrides snapOverrides = initialSnapshot.overrides() != null
                ? initialSnapshot.overrides()
                : baseDraft.overrides();
        VisualStyleDefinition snapDef = new VisualStyleDefinition(
                baseDraft.styleId(),
                baseDraft.name(),
                baseDraft.parentId(),
                resolved.definition().sourceLayer(),
                initialSnapshot.profile() != null ? initialSnapshot.profile() : baseDraft.profile(),
                post,
                resolved.definition().userFilePath(),
                snapOverrides
        );
        this.draft = StyleDraft.fromDefinition(snapDef, resolved.parentDefinition());
    }

    public List<PresetEntry> presets() {
        return presets;
    }

    public PresetEntry activeEntry() {
        return activeEntry;
    }

    public StyleDraft draft() {
        return draft;
    }

    public boolean isDirty() {
        return !draft.sameValues(activeEntry.toDraft());
    }

    public boolean hasSessionChanges() {
        return touched;
    }

    public void selectPreset(final PresetEntry entry) {
        Objects.requireNonNull(entry, "entry");
        this.activeEntry = entry;
        this.draft = entry.toDraft();
        this.touched = true;
        bridge.preview(draft, initialSnapshot);
    }

    public void updateDraft(final StyleDraft next) {
        Objects.requireNonNull(next, "next");
        if (next.equals(this.draft)) {
            return;
        }
        boolean valuesChanged = !next.sameValues(this.draft)
                || !next.waterDraft().equals(this.draft.waterDraft())
                || !next.contextDrafts().equals(this.draft.contextDrafts());
        this.draft = next;
        if (valuesChanged) {
            this.touched = true;
            bridge.preview(draft, initialSnapshot);
        }
    }

    public void setActiveContext(final StyleContext context) {
        StyleDraft next = this.draft.withActiveContext(context);
        if (!next.equals(this.draft)) {
            this.draft = next;
        }
    }

    public void resetParameter(final StyleParameterSpec<?> spec) {
        updateDraft(spec.resetToDefault(draft));
    }

    public void resetEditsToPreset() {
        this.draft = activeEntry.toDraft().withActiveContext(this.draft.activeContext());
        this.touched = true;
        bridge.preview(draft, initialSnapshot);
    }

    public PresetEntry overwriteActive() throws IOException {
        if (activeEntry.builtIn()) {
            throw new IllegalStateException("Cannot overwrite a built-in preset");
        }
        VisualStyleDefinition updated = new VisualStyleDefinition(
                activeEntry.id(),
                activeEntry.name(),
                activeEntry.definition().parentId(),
                VisualStyleDefinition.SourceLayer.USER,
                draft.profile(),
                draft.postProcess(),
                activeEntry.definition().userFilePath(),
                draft.overrides()
        );
        PresetEntry saved = repository.overwrite(activeEntry, updated, activeEntry.parentDefinition());
        refreshPresetsSelecting(saved.id());
        return activeEntry;
    }

    public PresetEntry saveAsNew(final String newName) throws IOException {
        VisualStyleDefinition created = new VisualStyleDefinition(
                draft.styleId(),
                newName,
                activeEntry.id(),
                VisualStyleDefinition.SourceLayer.USER,
                draft.profile(),
                draft.postProcess(),
                null,
                draft.overrides()
        );
        PresetEntry saved = repository.saveNew(created, activeEntry.definition());
        this.touched = true;
        refreshPresetsSelecting(saved.id());
        this.draft = activeEntry.toDraft();
        bridge.preview(draft, initialSnapshot);
        return activeEntry;
    }

    public PresetEntry renameActive(final String newName) throws IOException {
        if (activeEntry.builtIn()) {
            throw new IllegalStateException("Cannot rename a built-in preset");
        }
        PresetEntry renamed = repository.rename(activeEntry, newName, activeEntry.parentDefinition());
        this.draft = this.draft.withName(renamed.name());
        refreshPresetsSelecting(renamed.id());
        return activeEntry;
    }

    public PresetEntry duplicateActive(final String copyName) throws IOException {
        return saveAsNew(copyName);
    }

    public void deleteActive() throws IOException {
        if (activeEntry.builtIn()) {
            throw new IllegalStateException("Cannot delete a built-in preset");
        }
        String parentId = activeEntry.definition().parentId();
        VisualStyle fallbackStyle = draft.baseStyle();
        repository.delete(activeEntry);
        this.presets = List.copyOf(repository.listAll());
        PresetEntry parent = parentId != null ? findByIdOrNull(parentId) : null;
        this.activeEntry = parent != null ? parent : findBuiltIn(fallbackStyle);
        this.draft = activeEntry.toDraft();
        this.touched = true;
        bridge.preview(draft, initialSnapshot);
    }

    public String exportActiveJson() {
        return repository.exportJson(draft.toDefinition(), activeEntry.parentDefinition());
    }

    public String exportActiveShareCode() {
        return StyleShareCodec.encode(draft.toDefinition(), activeEntry.parentDefinition());
    }

    public PresetEntry importFromJson(final String json) throws IOException {
        VisualStyleDefinition imported = repository.importJson(json);
        PresetEntry parent = imported.parentId() != null ? findByIdOrNull(imported.parentId()) : null;
        PresetEntry saved = repository.saveNew(imported, parent != null ? parent.definition() : null);
        refreshPresetsSelecting(saved.id());
        this.draft = activeEntry.toDraft();
        this.touched = true;
        bridge.preview(draft, initialSnapshot);
        return activeEntry;
    }

    public int reloadPresets() throws IOException {
        boolean wasDirty = isDirty();
        String currentId = activeEntry.id();
        LutRegistry.global().reload();
        repository.reload();
        refreshPresetsSelecting(currentId);
        if (!wasDirty) {
            this.draft = activeEntry.toDraft();
        }
        bridge.preview(draft, initialSnapshot);
        return presets.size();
    }

    public void commit() throws IOException {
        boolean pureBuiltIn = activeEntry.builtIn()
                && !isDirty()
                && VisualStyle.tryParse(activeEntry.id()).isPresent();
        bridge.commit(draft, activeEntry, pureBuiltIn, initialSnapshot);
    }

    public void rollback() {
        bridge.rollback(initialSnapshot);
    }

    private void refreshPresetsSelecting(final String targetId) throws IOException {
        this.presets = List.copyOf(repository.listAll());
        this.activeEntry = presets.stream()
                .filter(entry -> entry.id().equals(targetId))
                .findFirst()
                .orElseGet(() -> findBuiltIn(draft.baseStyle()));
    }

    private PresetEntry findByIdOrNull(final String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        return presets.stream()
                .filter(entry -> entry.id().equals(id))
                .findFirst()
                .orElse(null);
    }

    private PresetEntry findBuiltIn(final VisualStyle style) {
        String id = FilePresetRepository.builtInId(style);
        return presets.stream()
                .filter(entry -> entry.id().equals(id))
                .findFirst()
                .orElseGet(() -> {
                    VisualStyleDefinition fallback = VisualStyleRegistry.global().resolveOrDefault(id);
                    return new PresetEntry(id, true, fallback, fallback);
                });
    }
}
