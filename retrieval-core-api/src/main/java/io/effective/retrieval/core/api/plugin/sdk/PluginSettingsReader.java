package io.effective.retrieval.core.api.plugin.sdk;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Reads a single typed value from a plugin's settings map. Emits exactly
 * one {@code <pluginId>.malformed_settings} WARN diagnostic when the value
 * is the wrong type or fails a range/predicate check; falls back to the
 * configured default in every failure path (including absent key).
 *
 * <p>Built via a fluent builder:
 * <pre>{@code
 * PluginSettingsReader<Double> factor = PluginSettingsReader
 *         .<Double>builder("search")
 *         .key("testDerankingFactor")
 *         .type(Number.class, Number::doubleValue)
 *         .range(0.0, 1.0)
 *         .defaultValue(0.7)
 *         .build();
 * double value = factor.read(profile.pluginSettings(), context::emit);
 * }</pre>
 *
 * <p>Java type erasure prevents element-type verification for
 * parameterised types like {@code List<String>} — only the top-level
 * {@code instanceof} is checked (FR-025).
 *
 * @param <T> the value type returned by {@link #read(Map, Consumer)}.
 * @since 041
 */
public final class PluginSettingsReader<T> {

    private static final String GENERATION_ID = "artifacts-1";
    private static final String SOURCE_LOCATION = "retrieval-profile.yml";

    private final String pluginId;
    private final String key;
    private final Class<?> rawType;
    private final java.util.function.Function<Object, T> coercion;
    private final Predicate<T> rangePredicate;
    private final String rangeDescription;
    private final T defaultValue;

    private PluginSettingsReader(Builder<T> b) {
        this.pluginId = b.pluginId;
        this.key = Objects.requireNonNull(b.key, "key is required");
        this.rawType = Objects.requireNonNull(b.rawType, "type is required");
        this.coercion = Objects.requireNonNull(b.coercion, "coercion is required");
        this.rangePredicate = b.rangePredicate;
        this.rangeDescription = b.rangeDescription;
        this.defaultValue = b.defaultValue;
    }

    public T read(Map<String, Object> settings, Consumer<Diagnostic> diagnosticSink) {
        Map<String, Object> safeSettings = settings == null ? Map.of() : settings;
        Object raw = safeSettings.get(key);
        if (raw == null) {
            return defaultValue;
        }
        if (!rawType.isInstance(raw)) {
            emit(diagnosticSink,
                    "pluginSettings." + pluginId + "." + key + " must be a " + rawType.getSimpleName()
                            + "; observed type: " + simpleType(raw),
                    "Set pluginSettings." + pluginId + "." + key + " to a " + rawType.getSimpleName()
                            + (rangeDescription == null ? "" : " in " + rangeDescription)
                            + "; falling back to default.",
                    Map.of("key", "pluginSettings." + pluginId + "." + key,
                            "observedType", raw.getClass().getSimpleName()));
            return defaultValue;
        }
        T coerced;
        try {
            coerced = coercion.apply(raw);
        } catch (RuntimeException ex) {
            emit(diagnosticSink,
                    "pluginSettings." + pluginId + "." + key + " coercion failed: " + ex.getMessage(),
                    "Set pluginSettings." + pluginId + "." + key + " to a valid value; falling back to default.",
                    Map.of("key", "pluginSettings." + pluginId + "." + key));
            return defaultValue;
        }
        if (rangePredicate != null && !rangePredicate.test(coerced)) {
            emit(diagnosticSink,
                    "pluginSettings." + pluginId + "." + key + " out of range " + rangeDescription
                            + "; observed: " + coerced,
                    "Set pluginSettings." + pluginId + "." + key + " to a value in " + rangeDescription
                            + "; falling back to default.",
                    Map.of("key", "pluginSettings." + pluginId + "." + key,
                            "observedValue", coerced));
            return defaultValue;
        }
        return coerced;
    }

    public static <T> Builder<T> builder(String pluginId) {
        if (pluginId == null || pluginId.isBlank()) {
            throw new IllegalArgumentException("pluginId is required");
        }
        return new Builder<>(pluginId);
    }

    private void emit(Consumer<Diagnostic> sink, String message, String action, Map<String, Object> details) {
        if (sink == null) {
            return;
        }
        sink.accept(new Diagnostic(
                pluginId + ".malformed_settings",
                DiagnosticSeverity.WARN,
                message,
                List.of(),
                SOURCE_LOCATION,
                List.of(),
                action,
                GENERATION_ID,
                pluginId,
                new LinkedHashMap<>(details)));
    }

    private static String simpleType(Object raw) {
        if (raw instanceof List<?>) {
            return "List";
        }
        if (raw instanceof Map<?, ?>) {
            return "Map";
        }
        return raw.getClass().getSimpleName();
    }

    public static final class Builder<T> {
        private final String pluginId;
        private String key;
        private Class<?> rawType;
        private java.util.function.Function<Object, T> coercion;
        private Predicate<T> rangePredicate;
        private String rangeDescription;
        private T defaultValue;

        private Builder(String pluginId) {
            this.pluginId = pluginId;
        }

        public Builder<T> key(String key) {
            this.key = key;
            return this;
        }

        @SuppressWarnings("unchecked")
        public <R> Builder<R> type(Class<R> type) {
            this.rawType = type;
            this.coercion = (java.util.function.Function<Object, T>) (java.util.function.Function<Object, R>) type::cast;
            return (Builder<R>) this;
        }

        @SuppressWarnings("unchecked")
        public <R> Builder<R> type(Class<?> rawType, java.util.function.Function<Object, R> coercion) {
            this.rawType = rawType;
            this.coercion = (java.util.function.Function<Object, T>) coercion;
            return (Builder<R>) this;
        }

        public Builder<T> defaultValue(T value) {
            this.defaultValue = value;
            return this;
        }

        @SuppressWarnings("unchecked")
        public Builder<T> range(Comparable<? super T> minInclusive, Comparable<? super T> maxInclusive) {
            String description = "[" + minInclusive + ", " + maxInclusive + "]";
            this.rangeDescription = description;
            this.rangePredicate = value -> {
                Comparable<Object> min = (Comparable<Object>) minInclusive;
                Comparable<Object> max = (Comparable<Object>) maxInclusive;
                return min.compareTo(value) <= 0 && max.compareTo(value) >= 0;
            };
            return this;
        }

        public Builder<T> predicate(Predicate<T> predicate, String description) {
            this.rangePredicate = predicate;
            this.rangeDescription = description;
            return this;
        }

        public PluginSettingsReader<T> build() {
            return new PluginSettingsReader<>(this);
        }
    }
}
