package io.effective.retrieval.core.api.model;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PluginLifecycleRecordTest {
    @Test
    void capturesPluginLifecycleMetadataAndIsolationMode() {
        PluginLifecycleRecord record = new PluginLifecycleRecord("spring-beans", "0.1.0", "[0.1,1.0)",
                List.of("spring.bean"), List.of("spring.injects"), List.of("get_plugin_docs"),
                List.of("overview.md"), "isolated-plugin-classloader-parent-first-core",
                PluginLifecycleState.DOCUMENTATION_REGISTERED, List.of());

        assertThat(record.pluginId()).isEqualTo("spring-beans");
        assertThat(record.artifactKinds()).containsExactly("spring.bean");
        assertThat(record.classloaderIsolationMode()).isEqualTo("isolated-plugin-classloader-parent-first-core");
    }

    @Test
    void failedPluginRequiresStableDiagnostic() {
        assertThatThrownBy(() -> new PluginLifecycleRecord("broken", "0.1.0", "[0.1,1.0)",
                List.of(), List.of(), List.of(), List.of(), "isolated",
                PluginLifecycleState.FAILED, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("diagnostics");
    }
}
