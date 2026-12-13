package io.effective.retrieval.plugin.annotationentrypoint;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 249 (T025 / D7, FR-009/FR-015) — {@code AnnotationEntrypointConfig.fromSettings} reads
 * {@code annotations} (list of string) and {@code attributeMapping} (string→string map) from
 * {@code pluginSettings.annotation-entrypoint}; a malformed shape → WARN + empty/default; absent → empty.
 */
class AnnotationEntrypointConfigTest {

    private final List<Diagnostic> diagnostics = new ArrayList<>();

    private AnnotationEntrypointConfig from(Map<String, Object> pluginSettings) {
        return AnnotationEntrypointConfig.fromSettings(pluginSettings, diagnostics::add);
    }

    @Test
    void absentSettingsIsEmptyNoDiagnostic() {
        assertThat(from(Map.of()).isEmpty()).isTrue();
        assertThat(from(null).isEmpty()).isTrue();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void readsAnnotationsAndAttributeMapping() {
        AnnotationEntrypointConfig config = from(Map.of("annotation-entrypoint",
                Map.of("annotations", List.of("EntityResource", "WebApiDescription"),
                        "attributeMapping", Map.of("path", "urlPatterns", "method", "httpMethods"))));

        assertThat(config.annotations()).containsExactly("EntityResource", "WebApiDescription");
        assertThat(config.attributeMapping())
                .containsEntry("path", "urlPatterns").containsEntry("method", "httpMethods");
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void deduplicatesAnnotationsPreservingOrder() {
        AnnotationEntrypointConfig config = from(Map.of("annotation-entrypoint",
                Map.of("annotations", List.of("A", "B", "A"))));
        assertThat(config.annotations()).containsExactly("A", "B");
    }

    @Test
    void nonMapBlockWarnsAndReturnsEmpty() {
        AnnotationEntrypointConfig config = from(Map.of("annotation-entrypoint", "not-a-map"));
        assertThat(config.isEmpty()).isTrue();
        assertThat(diagnostics).extracting(Diagnostic::code)
                .containsExactly("annotation-entrypoint.malformed_settings");
    }

    @Test
    void nonListAnnotationsWarnsAndReturnsEmptyAnnotations() {
        AnnotationEntrypointConfig config = from(Map.of("annotation-entrypoint",
                Map.of("annotations", "EntityResource")));
        assertThat(config.annotations()).isEmpty();
        assertThat(diagnostics).extracting(Diagnostic::code)
                .containsExactly("annotation-entrypoint.malformed_settings");
    }

    @Test
    void nonStringAnnotationElementWarnsAndReturnsEmpty() {
        AnnotationEntrypointConfig config = from(Map.of("annotation-entrypoint",
                Map.of("annotations", List.of("A", 42))));
        assertThat(config.annotations()).isEmpty();
        assertThat(diagnostics).extracting(Diagnostic::code)
                .containsExactly("annotation-entrypoint.malformed_settings");
    }

    @Test
    void malformedAttributeMappingWarnsButAnnotationsStillRead() {
        AnnotationEntrypointConfig config = from(Map.of("annotation-entrypoint",
                Map.of("annotations", List.of("A"), "attributeMapping", List.of("oops"))));
        assertThat(config.annotations()).containsExactly("A");
        assertThat(config.attributeMapping()).isEmpty();
        assertThat(diagnostics).extracting(Diagnostic::code)
                .containsExactly("annotation-entrypoint.malformed_settings");
    }
}
