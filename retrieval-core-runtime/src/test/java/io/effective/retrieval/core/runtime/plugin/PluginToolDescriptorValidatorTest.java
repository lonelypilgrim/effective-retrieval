package io.effective.retrieval.core.runtime.plugin;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PluginToolDescriptorValidatorTest {
    @Test
    void rejectsDuplicateInvalidAndUnboundedToolDescriptors() {
        PluginToolCatalog catalog = new PluginToolCatalog();

        assertThat(catalog.validate(java.util.List.of(
                tool("spring-beans.list_beans", 32768),
                tool("spring-beans.list_beans", 32768),
                tool("Bad Tool", 32768),
                tool("sql-schema.find_table_access", 0)))).extracting("code")
                .contains("plugin.tool_duplicate", "plugin.tool_invalid", "plugin.tool_unbounded");
    }

    private PluginToolDescriptor tool(String name, int maxResponseSize) {
        return new PluginToolDescriptor(name, "desc", "input", "output", maxResponseSize,
                "FAST", java.util.List.of(), java.util.List.of("overview"), "AVAILABLE", null);
    }
}
