package io.effective.retrieval.plugin.springdata;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 5 edge cases (FR-007/FR-008/FR-012) — link evidence/confidence/reason shapes, the unindexed-entity
 * suppression of BOTH link types even when abstract methods exist, the hierarchy-unresolved diagnostic
 * selection, and the empty-input robustness of the link extractor.
 */
class SpringDataLinkExtractorEdgeTest {

    private final SpringDataLinkExtractor extractor = new SpringDataLinkExtractor();

    private static Artifact repo(String fqn, String entityType, String unresolvedReason) {
        Map<String, Object> fields = new java.util.LinkedHashMap<>();
        fields.put("entityType", entityType);
        fields.put("markerType", "org.springframework.data.jpa.repository.JpaRepository");
        fields.put("baseRepositories", List.of());
        fields.put("testScope", false);
        if (unresolvedReason != null) {
            fields.put("unresolvedReason", unresolvedReason);
        }
        return artifact("springdata.repository:" + fqn, "springdata.repository", fqn, fields);
    }

    private static Artifact method(String containingType, String name) {
        return artifact("java.method:" + containingType + "#" + name + "(String)", "java.method",
                containingType + "#" + name + "(String)",
                Map.of("containingType", containingType, "modifiers", List.of()));
    }

    private static Artifact entity(String fqn) {
        return artifact("jpa.entity:" + fqn, "jpa.entity", fqn, Map.of());
    }

    private static Artifact artifact(String id, String kind, String qualifiedName, Map<String, Object> fields) {
        Evidence evidence = new Evidence("x", "src/main/java/X.java", 3, 3, "x", "decl", Confidence.EXACT);
        return new Artifact(id, kind, "root", qualifiedName.substring(qualifiedName.lastIndexOf('.') + 1),
                qualifiedName, "summary", "search", "src/main/java/X.java", fields, "java-source", "artifacts-1",
                List.of(evidence));
    }

    @Test
    void repositoryForEntityLinkCarriesExactConfidenceAndAReason() {
        List<Artifact> artifacts = List.of(repo("com.x.FooRepository", "com.x.Foo", null), entity("com.x.Foo"));
        Link link = extractor.extract(artifacts, d -> { }).stream()
                .filter(l -> "repository_for_entity".equals(l.type())).findFirst().orElseThrow();
        assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(link.reason()).contains("com.x.Foo");
        assertThat(link.evidence()).hasSize(1);
    }

    @Test
    void abstractMethodGetsQueriesEntityOnlyWhenTheEntityIsIndexed() {
        // Entity NOT indexed: no repository_for_entity AND no queries_entity, even with an abstract method.
        List<Artifact> artifacts = List.of(
                repo("com.x.FooRepository", "com.x.Foo", null),
                method("com.x.FooRepository", "findByName"));
        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Link> links = extractor.extract(artifacts, diagnostics::add);
        assertThat(links).isEmpty();
        assertThat(diagnostics).anyMatch(d -> SpringDataDiagnosticCodes.ENTITY_UNRESOLVED.equals(d.code()));
    }

    @Test
    void abstractAndIndexedYieldsBothLinks() {
        List<Artifact> artifacts = List.of(
                repo("com.x.FooRepository", "com.x.Foo", null),
                method("com.x.FooRepository", "findByName"),
                entity("com.x.Foo"));
        List<Link> links = extractor.extract(artifacts, d -> { });
        assertThat(links).extracting(Link::type)
                .containsExactlyInAnyOrder("repository_for_entity", "queries_entity");
    }

    @Test
    void emptyEntityTypeWithHierarchyReasonEmitsTheHierarchyDiagnostic() {
        List<Artifact> artifacts = List.of(
                repo("com.x.NestedRepository", "", SpringDataDiagnosticCodes.REPOSITORY_HIERARCHY_UNRESOLVED));
        List<Diagnostic> diagnostics = new ArrayList<>();
        extractor.extract(artifacts, diagnostics::add);
        assertThat(diagnostics)
                .anyMatch(d -> SpringDataDiagnosticCodes.REPOSITORY_HIERARCHY_UNRESOLVED.equals(d.code()));
    }

    @Test
    void emptyEntityTypeWithNoReasonDefaultsToEntityUnresolved() {
        List<Artifact> artifacts = List.of(repo("com.x.MysteryRepository", "", null));
        List<Diagnostic> diagnostics = new ArrayList<>();
        extractor.extract(artifacts, diagnostics::add);
        assertThat(diagnostics).anyMatch(d -> SpringDataDiagnosticCodes.ENTITY_UNRESOLVED.equals(d.code()));
    }

    @Test
    void aBodiedMethodOnTheRepoInterfaceGetsNoQueriesEntityLink() {
        Artifact defaultMethod = artifact("java.method:com.x.FooRepository#helper(String)", "java.method",
                "com.x.FooRepository#helper(String)",
                Map.of("containingType", "com.x.FooRepository", "modifiers", List.of("default")));
        List<Artifact> artifacts = List.of(repo("com.x.FooRepository", "com.x.Foo", null),
                defaultMethod, entity("com.x.Foo"));
        List<Link> links = extractor.extract(artifacts, d -> { });
        assertThat(links).noneMatch(l -> "queries_entity".equals(l.type()));
    }

    @Test
    void emptyArtifactListYieldsNoLinks() {
        assertThat(extractor.extract(List.of(), d -> { })).isEmpty();
    }

    @Test
    void aMethodOnADifferentTypeIsNotLinked() {
        // A java.method whose containingType is NOT the repo interface must not get a queries_entity link.
        List<Artifact> artifacts = List.of(
                repo("com.x.FooRepository", "com.x.Foo", null),
                method("com.x.SomeOtherClass", "findByName"),
                entity("com.x.Foo"));
        List<Link> links = extractor.extract(artifacts, d -> { });
        assertThat(links).noneMatch(l -> "queries_entity".equals(l.type()));
    }
}
