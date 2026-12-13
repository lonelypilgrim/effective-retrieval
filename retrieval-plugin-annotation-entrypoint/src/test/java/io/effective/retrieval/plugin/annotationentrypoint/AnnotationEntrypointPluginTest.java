package io.effective.retrieval.plugin.annotationentrypoint;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 249 (T026 / D9, FR-016; post-impl H1) — the plugin descriptor declares the
 * {@code entrypoint.annotated} artifact kind + the {@code annotations}/{@code attributeMapping} config keys
 * + the plugin-owned {@code entrypoint.annotated.handled_by} bridge link type, and
 * {@code entrypointKinds()} registers {@code entrypoint.annotated} with the single-hop chain
 * {@code [entrypoint.annotated.handled_by]}.
 */
class AnnotationEntrypointPluginTest {

    private final AnnotationEntrypointRetrievalPlugin plugin = new AnnotationEntrypointRetrievalPlugin();

    @Test
    void descriptorDeclaresArtifactKindAndConfigKeysAndOwnsBridgeLinkType() {
        PluginDescriptor descriptor = plugin.descriptor();
        assertThat(descriptor.id()).isEqualTo("annotation-entrypoint");
        assertThat(descriptor.artifactKinds()).containsExactly("entrypoint.annotated");
        // Post-impl H1: this plugin OWNS the namespaced bridge link type (NOT the shared 'calls' edge), so
        // the entrypoint handler-resolution chain does not pollute reverse-calls consumers.
        assertThat(descriptor.linkTypes()).containsExactly("entrypoint.annotated.handled_by");
        // Feature 517 (D8): the unfoldable-attribute diagnostic is declared, not just emitted.
        assertThat(descriptor.diagnostics()).containsExactly("annotation-entrypoint.malformed_settings",
                "annotation-entrypoint.attribute_unresolved");
        assertThat(descriptor.configSchema()).extracting(PluginConfigKey::key)
                .containsExactlyInAnyOrder("annotations", "attributeMapping");
    }

    @Test
    void entrypointKindsRegistersAnnotatedWithHandledByChain() {
        // Post-impl H1: the handler chain is the single-hop entrypoint.annotated.handled_by (not SELF).
        assertThat(plugin.entrypointKinds()).containsExactly(
                new EntrypointKindDeclaration("entrypoint.annotated",
                        List.of("entrypoint.annotated.handled_by")));
        assertThat(plugin.entrypointKinds().get(0).isSelf()).isFalse();
    }

    @Test
    void declaresExactlyOneArtifactExtractorAndOneLinkExtractorAndOneRoleClassifier() {
        assertThat(plugin.artifactExtractors()).hasSize(1);
        assertThat(plugin.linkExtractors()).hasSize(1);
        assertThat(plugin.roleClassifiers()).hasSize(1);
    }

    @Test
    void summarizeRendersAnnotationEntrypointWithVerbsAndUrls() {
        Artifact withVerb = art("entrypoint.annotated:com.x.R#read()",
                Map.of("httpMethods", List.of("GET"), "urlPatterns", List.of("/r"),
                        "handlerType", "com.x.R", "handlerMethod", "read"));
        assertThat(plugin.summarize(withVerb))
                .isEqualTo("Annotation entrypoint GET /r → com.x.R#read");
    }

    @Test
    void summarizeFallsBackToAllWhenNoVerbsOrUrls() {
        Artifact noVerb = art("entrypoint.annotated:com.x.R#read()",
                Map.of("handlerType", "com.x.R", "handlerMethod", "read"));
        assertThat(plugin.summarize(noVerb)).startsWith("Annotation entrypoint ALL ");
    }

    @Test
    void summarizePassesThroughForOtherKinds() {
        Artifact other = new Artifact("java.method:com.x.R#read()", "java.method", "root", "read",
                "com.x.R#read", "the-summary", "search", "src/R.java:L1", Map.of(), "p", "g",
                List.of(new Evidence("p", "src/R.java", 1, 1, "", "f", Confidence.EXACT)));
        assertThat(plugin.summarize(other)).isEqualTo("the-summary");
    }

    private static Artifact art(String id, Map<String, Object> fields) {
        return new Artifact(id, "entrypoint.annotated", "root", "com.x.R#read", "com.x.R#read", "summary",
                "search", "src/R.java:L1", fields, "annotation-entrypoint", "g",
                List.of(new Evidence("annotation-entrypoint", "src/R.java", 1, 1, "", "f",
                        Confidence.INFERRED)));
    }
}
