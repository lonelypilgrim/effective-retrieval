package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** Feature 100 — PluginConfigKey construction, validation, and stable valueType tokens. */
class PluginConfigKeyTest {

    @Test
    void constructsWithAllFields() {
        PluginConfigKey key = new PluginConfigKey("filePatterns", "list<string>", null, "Glob patterns");
        assertThat(key.key()).isEqualTo("filePatterns");
        assertThat(key.valueType()).isEqualTo("list<string>");
        assertThat(key.defaultValue()).isNull();
        assertThat(key.description()).isEqualTo("Glob patterns");
    }

    @Test
    void constructsWithDefaultValue() {
        PluginConfigKey key = new PluginConfigKey("timeout", "number", 30, "Timeout in seconds");
        assertThat(key.key()).isEqualTo("timeout");
        assertThat(key.valueType()).isEqualTo("number");
        assertThat(key.defaultValue()).isEqualTo(30);
        assertThat(key.description()).isEqualTo("Timeout in seconds");
    }

    @Test
    void constructsWithStringDefaultValue() {
        PluginConfigKey key = new PluginConfigKey("mode", "string", "auto", "Operation mode");
        assertThat(key.defaultValue()).isEqualTo("auto");
    }

    @Test
    void constructsWithListDefaultValue() {
        PluginConfigKey key = new PluginConfigKey("patterns", "list<string>",
                java.util.List.of("*.xml", "*.yaml"), "Pattern list");
        assertThat(key.defaultValue()).isEqualTo(java.util.List.of("*.xml", "*.yaml"));
    }

    // --- compact-ctor validation: null/blank key rejected ---

    @Test
    void nullKeyRejected() {
        assertThatThrownBy(() -> new PluginConfigKey(null, "string", null, "desc"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("key");
    }

    @Test
    void blankKeyRejected() {
        assertThatThrownBy(() -> new PluginConfigKey("  ", "string", null, "desc"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("key");
    }

    @Test
    void emptyKeyRejected() {
        assertThatThrownBy(() -> new PluginConfigKey("", "string", null, "desc"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("key");
    }

    // --- compact-ctor validation: null/blank valueType rejected ---

    @Test
    void nullValueTypeRejected() {
        assertThatThrownBy(() -> new PluginConfigKey("k", null, null, "desc"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("valueType");
    }

    @Test
    void blankValueTypeRejected() {
        assertThatThrownBy(() -> new PluginConfigKey("k", "  ", null, "desc"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("valueType");
    }

    // --- compact-ctor validation: null/blank description rejected ---

    @Test
    void nullDescriptionRejected() {
        assertThatThrownBy(() -> new PluginConfigKey("k", "string", null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("description");
    }

    @Test
    void blankDescriptionRejected() {
        assertThatThrownBy(() -> new PluginConfigKey("k", "string", null, "   "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("description");
    }

    // --- stable valueType tokens ---

    @Test
    void stableValueTypeTokenListString() {
        PluginConfigKey key = new PluginConfigKey("patterns", "list<string>", null, "desc");
        assertThat(key.valueType()).isEqualTo("list<string>");
    }

    @Test
    void stableValueTypeTokenString() {
        PluginConfigKey key = new PluginConfigKey("mode", "string", null, "desc");
        assertThat(key.valueType()).isEqualTo("string");
    }

    @Test
    void stableValueTypeTokenNumber() {
        PluginConfigKey key = new PluginConfigKey("timeout", "number", null, "desc");
        assertThat(key.valueType()).isEqualTo("number");
    }

    // --- equality and identity ---

    @Test
    void equalityByFields() {
        PluginConfigKey a = new PluginConfigKey("filePatterns", "list<string>", null, "Glob patterns");
        PluginConfigKey b = new PluginConfigKey("filePatterns", "list<string>", null, "Glob patterns");
        assertThat(a).isEqualTo(b);
    }

    @Test
    void differentKeyNotEqual() {
        PluginConfigKey a = new PluginConfigKey("filePatterns", "list<string>", null, "desc");
        PluginConfigKey b = new PluginConfigKey("extensions", "list<string>", null, "desc");
        assertThat(a).isNotEqualTo(b);
    }
}
