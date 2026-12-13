package io.effective.retrieval.plugin.springdata;

import io.effective.retrieval.core.api.model.NamespacedName;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T023 (US1, item 18) — the descriptor declares EXACTLY the kinds/links/diagnostics the plugin emits, the
 * configSchema {@code filePatterns} default is {@code ["*.java"]}, the link types and kind satisfy the
 * namespaced regexes, and {@code summarize} is deterministic.
 */
class SpringDataJpaPluginDescriptorTest {

    private final SpringDataJpaRetrievalPlugin plugin = new SpringDataJpaRetrievalPlugin();

    @Test
    void descriptorDeclaresExactlyTheEmittedKindLinksAndDiagnostics() {
        PluginDescriptor descriptor = plugin.descriptor();
        assertThat(descriptor.id()).isEqualTo("spring-data-jpa");
        assertThat(descriptor.artifactKinds()).containsExactly("springdata.repository");
        assertThat(descriptor.linkTypes())
                .containsExactly("repository_for_entity", "queries_entity");
        assertThat(descriptor.diagnostics()).containsExactlyInAnyOrderElementsOf(SpringDataDiagnosticCodes.all());
    }

    @Test
    void linkTypesSatisfyTheNamespacedLinkTypeRegex() {
        for (String type : plugin.descriptor().linkTypes()) {
            assertThat(type).matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");
        }
    }

    @Test
    void artifactKindSatisfiesTheNamespacedNameRegex() {
        for (String kind : plugin.descriptor().artifactKinds()) {
            assertThat(NamespacedName.requireValid(kind, "kind")).isEqualTo(kind);
        }
    }

    @Test
    void filePatternsDefaultIsJavaGlob() {
        PluginConfigKey filePatterns = plugin.descriptor().configSchema().stream()
                .filter(k -> "filePatterns".equals(k.key()))
                .findFirst().orElseThrow();
        assertThat(filePatterns.defaultValue()).isEqualTo(List.of("*.java"));
    }

    @Test
    void summarizeIsDeterministicAndFieldBuilt() {
        var artifact = repoArtifact("com.x.FooRepository", "com.x.Foo",
                "org.springframework.data.jpa.repository.JpaRepository");
        String first = plugin.summarize(artifact);
        assertThat(first).contains("FooRepository").contains("com.x.Foo");
        assertThat(plugin.summarize(artifact)).isEqualTo(first);
    }

    @Test
    void summarizeOnUnresolvedEntityDoesNotEmitAnEntityArrow() {
        var artifact = repoArtifact("com.x.GhostRepository", "",
                "org.springframework.data.jpa.repository.JpaRepository");
        assertThat(plugin.summarize(artifact)).doesNotContain("→ ");
    }

    @Test
    void pluginExposesOneArtifactExtractorOneLinkExtractorAndOneRoleClassifier() {
        assertThat(plugin.artifactExtractors()).hasSize(1);
        assertThat(plugin.linkExtractors()).hasSize(1);
        assertThat(plugin.roleClassifiers()).hasSize(1);
    }

    @Test
    void unknownSettingIsEmittedByCoreConfigValidationForAnUnrecognizedKey() {
        // Finding 4 (T037): springdata.unknown_setting is NOT plugin-emitted — it is emitted by the core
        // PluginConfigValidator on the plugin's behalf, driven by the descriptor's configSchema (the
        // sibling-plugin pattern). Pin that an unrecognized pluginSettings key yields the namespaced
        // springdata.unknown_setting diagnostic, so the code is provably live (not dead) and the descriptor
        // schema is the single source of truth for valid keys.
        List<io.effective.retrieval.core.api.model.Diagnostic> diagnostics = new java.util.ArrayList<>();
        io.effective.retrieval.core.api.plugin.sdk.PluginConfigValidator.validate(
                "spring-data-jpa", plugin.descriptor(),
                java.util.Map.of("bogusKey", "x", "filePatterns", List.of("*.java")),
                diagnostics::add);
        // filePatterns is a recognized schema/framework key → only bogusKey is flagged. The core validator
        // emits <pluginId>.unknown_setting, so the code is spring-data-jpa.unknown_setting (== the declared
        // descriptor code — the descriptor-conformance guard and core emission now agree).
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).code()).isEqualTo("spring-data-jpa.unknown_setting");
        assertThat(diagnostics.get(0).code()).isEqualTo(SpringDataDiagnosticCodes.UNKNOWN_SETTING);
        assertThat(diagnostics.get(0).message()).contains("bogusKey");
    }

    @Test
    void descriptorDoesNotDeclareAQueryMethodKind() {
        // FR-010 roadmap deviation: NO springdata.query_method kind.
        assertThat(plugin.descriptor().artifactKinds()).doesNotContain("springdata.query_method");
    }

    @Test
    void summarizeOnAResolvedEntityUsesTheArrowForm() {
        var artifact = repoArtifact("com.x.OrderRepository", "com.x.Order",
                "org.springframework.data.repository.CrudRepository");
        assertThat(plugin.summarize(artifact)).isEqualTo("Spring Data repository OrderRepository → com.x.Order");
    }

    @Test
    void summarizeOnANonRepositoryKindFallsBackToTheArtifactSummary() {
        var evidence = new io.effective.retrieval.core.api.model.Evidence("java-source", "X.java", 1, 1, "x",
                "x", io.effective.retrieval.core.api.model.Confidence.EXACT);
        var other = new io.effective.retrieval.core.api.model.Artifact("jpa.entity:com.x.Foo", "jpa.entity",
                "root", "Foo", "com.x.Foo", "JPA entity com.x.Foo", "search", "X.java", java.util.Map.of(),
                "jpa-hibernate", "artifacts-1", List.of(evidence));
        assertThat(plugin.summarize(other)).isEqualTo("JPA entity com.x.Foo");
    }

    private static io.effective.retrieval.core.api.model.Artifact repoArtifact(String fqn, String entity,
            String marker) {
        var evidence = new io.effective.retrieval.core.api.model.Evidence("spring-data-jpa",
                "src/main/java/X.java", 1, 1, "x", "x",
                io.effective.retrieval.core.api.model.Confidence.EXACT);
        return new io.effective.retrieval.core.api.model.Artifact(
                "springdata.repository:" + fqn, "springdata.repository", "root",
                fqn.substring(fqn.lastIndexOf('.') + 1), fqn, "summary", "search", "src/main/java/X.java",
                java.util.Map.of("entityType", entity, "markerType", marker,
                        "baseRepositories", List.of(), "testScope", false),
                "spring-data-jpa", "artifacts-1", List.of(evidence));
    }
}
