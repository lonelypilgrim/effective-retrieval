package io.effective.retrieval.core.api.model;

/**
 * A declared config knob in a plugin's self-describing schema (feature 100).
 *
 * <p>Each instance describes ONE accepted {@code pluginSettings.<pluginId>.<key>} entry:
 *
 * <ul>
 *   <li>{@link #key} — the YAML key under {@code pluginSettings.<pluginId>}.</li>
 *   <li>{@link #valueType} — a stable, agent-readable type token: {@code "list<string>"},
 *       {@code "string"}, or {@code "number"}.</li>
 *   <li>{@link #defaultValue} — the effective value when the key is absent; {@code null}
 *       when there is no default (optional key).</li>
 *   <li>{@link #description} — a one-line human/agent-readable explanation of the knob.</li>
 * </ul>
 *
 * @since 100
 */
public record PluginConfigKey(String key, String valueType, Object defaultValue, String description) {

    public PluginConfigKey {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("PluginConfigKey key must not be null or blank");
        }
        if (valueType == null || valueType.isBlank()) {
            throw new IllegalArgumentException("PluginConfigKey valueType must not be null or blank");
        }
        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException("PluginConfigKey description must not be null or blank");
        }
    }
}
