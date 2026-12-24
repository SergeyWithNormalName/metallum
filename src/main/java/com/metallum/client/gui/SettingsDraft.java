package com.metallum.client.gui;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Draft values and descriptions for the standalone MacLuma settings screen. */
public final class SettingsDraft {
    public interface Values {
        boolean readBooleanOption(Identifier id);

        <E extends Enum<E>> E readEnumOption(Identifier id, Class<E> type);
    }

    public interface Option {
        Identifier id();

        Component getName();

        Component getTooltip();

        boolean isEnabled();
    }

    public abstract static class Entry<O extends Entry<O>> implements Option {
        private final Identifier id;
        private Component name = Component.empty();
        private Component tooltip = Component.empty();
        private Predicate<Values> enabled = state -> true;
        private Identifier[] enabledDependencies = {};
        private Values state;

        Entry(final Identifier id) {
            this.id = id;
        }

        protected abstract O self();

        @Override
        public final Identifier id() {
            return id;
        }

        @Override
        public final Component getName() {
            return name;
        }

        @Override
        public Component getTooltip() {
            return tooltip;
        }

        @Override
        public final boolean isEnabled() {
            return enabled.test(state);
        }

        public final Predicate<Values> enabledProvider() {
            return enabled;
        }

        public final Identifier[] enabledDependencies() {
            return enabledDependencies.clone();
        }

        public final O setEnabledProvider(final Predicate<Values> provider, final Identifier... dependencies) {
            enabled = provider;
            enabledDependencies = dependencies.clone();
            return self();
        }

        public final O setName(final Component name) {
            this.name = name;
            return self();
        }

        public final O setTooltip(final Component tooltip) {
            this.tooltip = tooltip;
            return self();
        }

        Values state() {
            return state;
        }
    }

    public abstract static class ValueOption<T, O extends ValueOption<T, O>> extends Entry<O> {
        private T defaultValue;
        private T applied;
        private T draft;
        private T stagedPresetValue;
        private Consumer<T> setter;
        private Supplier<T> getter;
        private Function<T, Component> tooltip;
        private boolean restartRequired;
        private boolean resynchronizeBindings;
        private int applyPriority;

        ValueOption(final Identifier id) {
            super(id);
        }

        public final O setDefaultValue(final T value) {
            defaultValue = value;
            return self();
        }

        public final O setBinding(final Consumer<T> setter, final Supplier<T> getter) {
            this.setter = setter;
            this.getter = getter;
            return self();
        }

        public final O setTooltip(final Function<T, Component> tooltip) {
            this.tooltip = tooltip;
            return self();
        }

        public final O requiresRestart() {
            restartRequired = true;
            return self();
        }

        public final O resynchronizeBindingsOnApply() {
            resynchronizeBindings = true;
            return self();
        }

        public final O setApplyPriority(final int priority) {
            applyPriority = priority;
            return self();
        }

        public final int applyPriority() {
            return applyPriority;
        }

        public final boolean restartRequired() {
            return restartRequired;
        }

        public final boolean resynchronizeBindings() {
            return resynchronizeBindings;
        }

        public final Consumer<T> setter() {
            return setter;
        }

        public final Supplier<T> getter() {
            return getter;
        }

        public final T defaultValue() {
            return defaultValue;
        }

        public final Component describe(final T value) {
            return tooltip == null ? super.getTooltip() : tooltip.apply(value);
        }

        @Override
        public final Component getTooltip() {
            return describe(getValidatedValue());
        }

        public final T getValidatedValue() {
            if (valid(draft)) return draft;
            return valid(applied) ? applied : defaultValue;
        }

        public final boolean hasChanged() {
            return !Objects.equals(applied, getValidatedValue());
        }

        public final void modifyValue(final T value) {
            if (valid(value)) draft = value;
        }

        final void stagePresetValue(final T value) {
            if (valid(value)) {
                draft = value;
                stagedPresetValue = value;
            }
        }

        boolean valid(final T value) {
            return value != null;
        }

        final void reset() {
            applied = getter.get();
            draft = applied;
            stagedPresetValue = null;
        }

        final Runnable pendingWrite(boolean applyingPreset) {
            T value = getValidatedValue();
            T baseline = applyingPreset && stagedPresetValue != null ? stagedPresetValue : applied;
            if (!isEnabled() || Objects.equals(baseline, value)) return null;
            return () -> setter.accept(value);
        }
    }

    public static final class BooleanOption extends ValueOption<Boolean, BooleanOption> {
        BooleanOption(final Identifier id) {
            super(id);
        }

        @Override
        protected BooleanOption self() {
            return this;
        }
    }

    public record IntegerRange(int min, int max, int step) {}

    public static final class IntegerOption extends ValueOption<Integer, IntegerOption> {
        private IntegerRange range;
        private Function<Integer, Component> formatter = value -> Component.literal(value.toString());

        IntegerOption(final Identifier id) {
            super(id);
        }

        @Override
        protected IntegerOption self() {
            return this;
        }

        public IntegerOption setRange(final int minimum, final int maximum, final int step) {
            range = new IntegerRange(minimum, maximum, step);
            return this;
        }

        public IntegerOption setValueFormatter(final Function<Integer, Component> formatter) {
            this.formatter = formatter;
            return this;
        }

        public IntegerRange range() {
            return range;
        }

        public Component formatValue(final int value) {
            return formatter.apply(value);
        }

        @Override
        boolean valid(final Integer value) {
            return value != null && value >= range.min && value <= range.max
                    && (value - range.min) % range.step == 0;
        }
    }

    public static final class EnumOption<E extends Enum<E>> extends ValueOption<E, EnumOption<E>> {
        private final Class<E> type;
        private Function<Values, Set<E>> allowed;
        private Function<E, Component> display = value -> Component.literal(value.name());

        EnumOption(final Identifier id, final Class<E> type) {
            super(id);
            this.type = type;
            this.allowed = state -> EnumSet.allOf(type);
        }

        @Override
        protected EnumOption<E> self() {
            return this;
        }

        public EnumOption<E> setAllowedValuesProvider(final Function<Values, Set<E>> allowed) {
            this.allowed = allowed;
            return this;
        }

        public EnumOption<E> setElementNameProvider(final Function<E, Component> display) {
            this.display = display;
            return this;
        }

        public Class<E> getEnumClass() {
            return type;
        }

        public Component getElementName(final E value) {
            return display.apply(value);
        }

        public Set<E> allowedValues(final Values values) {
            return allowed.apply(values);
        }

        public boolean isValueAllowed(final E value) {
            return valid(value);
        }

        @Override
        boolean valid(final E value) {
            return value != null && allowedValues(state()).contains(value);
        }
    }

    public static final class ExternalButtonOption extends Entry<ExternalButtonOption> {
        private Consumer<Screen> action;

        ExternalButtonOption(final Identifier id) {
            super(id);
        }

        @Override
        protected ExternalButtonOption self() {
            return this;
        }

        public ExternalButtonOption setScreenConsumer(final Consumer<Screen> action) {
            this.action = action;
            return this;
        }

        public Consumer<Screen> getCurrentScreenConsumer() {
            return action;
        }
    }

    public static final class OptionGroup {
        private Component name;
        private final List<Entry<?>> options = new ArrayList<>();

        public OptionGroup setName(final Component name) {
            this.name = name;
            return this;
        }

        public OptionGroup addOption(final Entry<?> option) {
            options.add(option);
            return this;
        }

        public Component name() {
            return name;
        }

        public List<Option> options() {
            return List.copyOf(options);
        }
    }

    public static final class Page {
        private Component name;
        private final List<OptionGroup> groups = new ArrayList<>();

        public Page setName(final Component name) {
            this.name = name;
            return this;
        }

        public Page addOptionGroup(final OptionGroup group) {
            groups.add(group);
            return this;
        }

        public Component name() {
            return name;
        }

        public List<OptionGroup> groups() {
            return List.copyOf(groups);
        }
    }

    public static final class Builder {
        private final List<Page> pages = new ArrayList<>();

        public Builder addPage(final Page page) {
            pages.add(page);
            return this;
        }

        public Page createOptionPage() {
            return new Page();
        }

        public OptionGroup createOptionGroup() {
            return new OptionGroup();
        }

        public BooleanOption createBooleanOption(final Identifier id) {
            return new BooleanOption(id);
        }

        public IntegerOption createIntegerOption(final Identifier id) {
            return new IntegerOption(id);
        }

        public <E extends Enum<E>> EnumOption<E> createEnumOption(final Identifier id, final Class<E> type) {
            return new EnumOption<>(id, type);
        }

        public ExternalButtonOption createExternalButtonOption(final Identifier id) {
            return new ExternalButtonOption(id);
        }

        public SettingsDraft build() {
            return new SettingsDraft(pages);
        }
    }

    private final List<Page> pages;
    private final Map<Identifier, Entry<?>> options = new LinkedHashMap<>();
    private final List<ValueOption<?, ?>> values = new ArrayList<>();

    private ValueOption<?, ?> presetSource;

    void stagePresetFrom(ValueOption<?, ?> source) {
        presetSource = source;
    }

    private SettingsDraft(final List<Page> pages) {
        this.pages = List.copyOf(pages);
        Values state = new Values() {
            @Override
            public boolean readBooleanOption(final Identifier id) {
                return options.get(id) instanceof BooleanOption option && option.getValidatedValue();
            }

            @Override
            public <E extends Enum<E>> E readEnumOption(final Identifier id, final Class<E> type) {
                return options.get(id) instanceof EnumOption<?> option ? type.cast(option.getValidatedValue()) : null;
            }
        };
        for (Page page : pages) {
            for (OptionGroup group : page.groups) {
                for (Entry<?> option : group.options) {
                    if (options.putIfAbsent(option.id(), option) != null) {
                        throw new IllegalArgumentException("Duplicate MacLuma setting " + option.id());
                    }
                    option.state = state;
                    if (option instanceof ValueOption<?, ?> value) values.add(value);
                }
            }
        }
    }

    public List<Page> pages() {
        return pages;
    }

    public Option getOption(final Identifier id) {
        return options.get(id);
    }

    public boolean anyOptionChanged() {
        return values.stream().anyMatch(ValueOption::hasChanged);
    }

    public void reset() {
        presetSource = null;
        values.forEach(ValueOption::reset);
    }

    public void applyAllOptions() {
        List<ValueOption<?, ?>> ordered = new ArrayList<>(values);
        ordered.sort(java.util.Comparator.comparingInt(ValueOption::applyPriority));
        List<Runnable> writes = new ArrayList<>();
        // Cycling back to the active preset schedules no preset setter. In that
        // case even a previously disabled control must compare with disk.
        boolean applyingPreset = presetSource != null && presetSource.isEnabled() && presetSource.hasChanged();
        for (ValueOption<?, ?> value : ordered) {
            Runnable write = value.pendingWrite(applyingPreset);
            if (write != null) writes.add(write);
        }
        writes.forEach(Runnable::run);
        reset();
    }
}
