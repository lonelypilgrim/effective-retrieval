package io.effective.retrieval.plugin.maven;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.NamespacedName;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * T020 (FR-001/005/011/020) — the descriptor declares EXACTLY the kinds/links/diagnostics the plugin emits;
 * the kind/link types satisfy the namespaced regexes; configSchema {@code filePatterns} default is
 * {@code ["pom.xml"]}; {@code summarize} is deterministic.
 */
class MavenPluginDescriptorTest {

    private final MavenRetrievalPlugin plugin = new MavenRetrievalPlugin();

    @Test
    void descriptorDeclaresExactlyTheEmittedKindLinksAndDiagnostics() {
        PluginDescriptor descriptor = plugin.descriptor();
        assertThat(descriptor.id()).isEqualTo("maven");
        assertThat(descriptor.artifactKinds()).containsExactly("build.maven.module");
        assertThat(descriptor.linkTypes())
                .containsExactly("declares_dependency", "parent_of", "aggregates");
        assertThat(descriptor.diagnostics()).containsExactlyInAnyOrderElementsOf(MavenDiagnosticCodes.all());
    }

    @Test
    void kindSatisfiesNamespacedNameRegex() {
        for (String kind : plugin.descriptor().artifactKinds()) {
            assertThat(NamespacedName.requireValid(kind, "kind")).isEqualTo(kind);
        }
    }

    @Test
    void linkTypesSatisfyTheNamespacedLinkTypeRegex() {
        for (String type : plugin.descriptor().linkTypes()) {
            assertThat(type).matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");
        }
    }

    @Test
    void filePatternsDefaultIsPomXml() {
        PluginConfigKey filePatterns = plugin.descriptor().configSchema().stream()
                .filter(k -> "filePatterns".equals(k.key())).findFirst().orElseThrow();
        assertThat(filePatterns.defaultValue()).isEqualTo(List.of("pom.xml"));
    }

    @Test
    void exposesOneArtifactExtractorAndOneLinkExtractor() {
        assertThat(plugin.artifactExtractors()).hasSize(1);
        assertThat(plugin.linkExtractors()).hasSize(1);
    }

    @Test
    void summarizeIsDeterministicForAModuleArtifact() {
        io.effective.retrieval.core.api.model.Evidence evidence =
                new io.effective.retrieval.core.api.model.Evidence("maven", "pom.xml", 1, 1, "x", "x",
                        io.effective.retrieval.core.api.model.Confidence.EXACT);
        io.effective.retrieval.core.api.model.Artifact module =
                new io.effective.retrieval.core.api.model.Artifact("build.maven.module:org.x:x", "build.maven.module",
                        "root", "x", "org.x:x", "summary", "org.x x jar", "pom.xml",
                        java.util.Map.of("groupId", "org.x", "artifactId", "x", "packaging", "jar"), "maven",
                        "artifacts-1", List.of(evidence));
        String first = plugin.summarize(module);
        assertThat(first).contains("org.x").contains("x");
        assertThat(plugin.summarize(module)).isEqualTo(first);
    }

    @Test
    void unknownSettingIsEmittedByCoreConfigValidationForAnUnrecognizedKey() {
        List<io.effective.retrieval.core.api.model.Diagnostic> diagnostics = new java.util.ArrayList<>();
        io.effective.retrieval.core.api.plugin.sdk.PluginConfigValidator.validate(
                "maven", plugin.descriptor(),
                java.util.Map.of("bogusKey", "x", "filePatterns", List.of("pom.xml")),
                diagnostics::add);
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).code()).isEqualTo("maven.unknown_setting");
        assertThat(diagnostics.get(0).message()).contains("bogusKey");
    }
}
