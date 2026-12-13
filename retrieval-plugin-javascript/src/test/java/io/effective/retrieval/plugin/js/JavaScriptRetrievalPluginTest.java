package io.effective.retrieval.plugin.js;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import org.junit.jupiter.api.Test;

class JavaScriptRetrievalPluginTest {

    private final JavaScriptRetrievalPlugin plugin = new JavaScriptRetrievalPlugin();

    @Test
    void descriptorAdvertisesNewLinkTypesAndDiagnostic() {
        PluginDescriptor d = plugin.descriptor();

        assertThat(d.linkTypes()).contains("js.calls_endpoint", "js.imports");
        assertThat(d.diagnostics()).contains("javascript.import_unresolved",
                "javascript.unsafe_path", "javascript.defaults_displaced");
        assertThat(d.artifactKinds()).containsExactly("js.file");
    }

    /** Feature 466 FR-009: the name-walk changes the extracted file set, so the version is bumped. */
    @Test
    void descriptorVersionIsBumpedForNameWalk() {
        assertThat(plugin.descriptor().version()).isEqualTo("0.2.0");
    }

    @Test
    void exposesOneLinkExtractor() {
        assertThat(plugin.linkExtractors()).hasSize(1);
    }
}
