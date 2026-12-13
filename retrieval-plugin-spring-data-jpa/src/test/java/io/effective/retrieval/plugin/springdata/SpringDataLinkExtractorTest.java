package io.effective.retrieval.plugin.springdata;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T021 (US1, SC-002/SC-004/item 10/14/I-1) — the link extractor: EXACT {@code repository_for_entity} to an
 * indexed {@code jpa.entity}; EXACT {@code queries_entity} on declared ABSTRACT repo methods only
 * ({@code default}/{@code static} → NO link, I-1); entity-not-indexed (Ghost) → artifact+role kept,
 * {@code springdata.entity_unresolved}, NO link, clean {@code searchableText} (M-4); hierarchy-unresolved →
 * {@code springdata.repository_hierarchy_unresolved}, NO link. NEVER a guessed link.
 */
class SpringDataLinkExtractorTest {

    private final SpringDataLinkExtractor extractor = new SpringDataLinkExtractor();

    private List<Link> links(List<Artifact> artifacts, List<Diagnostic> diagnostics) {
        return extractor.extract(artifacts, diagnostics::add);
    }

    @Test
    void exactRepositoryForEntityLinkToAnIndexedJpaEntity() {
        List<Artifact> artifacts = SpringDataFixtureArtifacts.allFor("directrepo");
        List<Link> links = links(artifacts, new ArrayList<>());

        Link link = repositoryForEntity(links, "springdata.repository:com.example.repo.PatientRepository");
        assertThat(link.targetId()).isEqualTo("jpa.entity:com.example.model.Patient");
        assertThat(link.type()).isEqualTo("repository_for_entity");
        assertThat(link.confidence().name()).isEqualTo("EXACT");
        assertThat(link.id())
                .isEqualTo("springdata.repository:com.example.repo.PatientRepository"
                        + ":repository_for_entity:jpa.entity:com.example.model.Patient");
        // Repo-declaration-line evidence.
        assertThat(link.evidence()).hasSize(1);
        assertThat(link.evidence().get(0).lineStart()).isNotNull();
    }

    @Test
    void queriesEntityOnAbstractMethodOnlyDefaultAndStaticGetNoLink() {
        List<Artifact> artifacts = SpringDataFixtureArtifacts.allFor("methods");
        List<Link> links = links(artifacts, new ArrayList<>());

        List<Link> queries = links.stream().filter(l -> "queries_entity".equals(l.type())).toList();
        // Exactly ONE queries_entity link — on the abstract findByName; NOT on firstOrNull(default)/empty(static).
        assertThat(queries).hasSize(1);
        Link query = queries.get(0);
        assertThat(query.sourceId())
                .isEqualTo("java.method:com.example.repo.WidgetRepository#findByName(String)");
        assertThat(query.targetId()).isEqualTo("jpa.entity:com.example.model.Widget");
        assertThat(query.confidence().name()).isEqualTo("EXACT");
        assertThat(query.evidence()).hasSize(1);
        // Finding 7 (exact-line evidence): the queries_entity evidence is the repo METHOD's own evidence
        // — `Widget findByName(String name);` is on line 5 of the methods fixture WidgetRepository.java.
        assertThat(query.evidence().get(0).lineStart()).isEqualTo(5);
        // Negative: no queries_entity from the default or static method.
        assertThat(links).noneMatch(l -> "queries_entity".equals(l.type())
                && l.sourceId().contains("#firstOrNull"));
        assertThat(links).noneMatch(l -> "queries_entity".equals(l.type())
                && l.sourceId().contains("#empty"));
    }

    @Test
    void entityNotIndexedKeepsArtifactEmitsDiagnosticAndNoLink() {
        List<Artifact> artifacts = SpringDataFixtureArtifacts.allFor("unindexed");
        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Link> links = links(artifacts, diagnostics);

        // The springdata.repository artifact is present (minted by the extractor); Ghost has no @Entity.
        Artifact ghost = artifacts.stream()
                .filter(a -> "springdata.repository:com.example.repo.GhostRepository".equals(a.id()))
                .findFirst().orElseThrow();
        assertThat(ghost.fields().get("entityType")).isEqualTo("com.example.model.Ghost");
        // NO links of either type for the Ghost repo.
        assertThat(links).noneMatch(l -> l.sourceId().contains("GhostRepository"));
        assertThat(links).filteredOn(l -> "queries_entity".equals(l.type())).isEmpty();
        assertThat(links).filteredOn(l -> "repository_for_entity".equals(l.type())).isEmpty();
        // An entity_unresolved diagnostic is recorded.
        assertThat(diagnostics).anyMatch(d -> SpringDataDiagnosticCodes.ENTITY_UNRESOLVED.equals(d.code()));
    }

    @Test
    void ghostRepositorySearchableTextOmitsTheEntityTokenCleanly() {
        // M-4: when entityType resolved-but-unindexed the artifact keeps entityType, but if it were ""
        // the searchableText must omit the entity token. Here Ghost resolves to a FQN (unindexed), so the
        // resolved simple name IS present; assert no double-space / trailing space regardless.
        List<Artifact> artifacts = SpringDataFixtureArtifacts.allFor("unindexed");
        Artifact ghost = artifacts.stream()
                .filter(a -> "springdata.repository:com.example.repo.GhostRepository".equals(a.id()))
                .findFirst().orElseThrow();
        assertThat(ghost.searchableText()).doesNotContain("  ");
        assertThat(ghost.searchableText().strip()).isEqualTo(ghost.searchableText());
    }

    @Test
    void wildcardEntityIsHierarchyResolvedButEntityUnresolvedNoLink() {
        List<Artifact> artifacts = SpringDataFixtureArtifacts.allFor("wildcard");
        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Link> links = links(artifacts, diagnostics);

        Artifact gadget = artifacts.stream()
                .filter(a -> "springdata.repository:com.example.repo.GadgetRepository".equals(a.id()))
                .findFirst().orElseThrow();
        // The entity arg is a concrete simple name but wildcard-imported only → entityType "" (no guess).
        assertThat(gadget.fields().get("entityType")).isEqualTo("");
        assertThat(gadget.searchableText()).isEqualTo("GadgetRepository");
        assertThat(links).filteredOn(l -> l.sourceId().contains("GadgetRepository")).isEmpty();
        assertThat(diagnostics).anyMatch(d -> SpringDataDiagnosticCodes.ENTITY_UNRESOLVED.equals(d.code()));
    }

    @Test
    void hierarchyUnresolvedEmitsHierarchyDiagnosticAndNoLink() {
        List<Artifact> artifacts = SpringDataFixtureArtifacts.allFor("nestedgeneric");
        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Link> links = links(artifacts, diagnostics);

        assertThat(links).filteredOn(l -> l.sourceId().contains("NestedRepository")).isEmpty();
        assertThat(diagnostics)
                .anyMatch(d -> SpringDataDiagnosticCodes.REPOSITORY_HIERARCHY_UNRESOLVED.equals(d.code()));
    }

    @Test
    void inheritedCrudMethodsGetNoQueriesEntityLink() {
        // directrepo's AuthorRepository (CrudRepository) declares NO methods → no java.method → no link.
        List<Artifact> artifacts = SpringDataFixtureArtifacts.allFor("directrepo");
        List<Link> links = links(artifacts, new ArrayList<>());
        assertThat(links).noneMatch(l -> "queries_entity".equals(l.type())
                && l.sourceId().contains("AuthorRepository"));
        // A repository_for_entity link still exists for AuthorRepository (entity Author is indexed).
        assertThat(links).anyMatch(l -> "repository_for_entity".equals(l.type())
                && l.sourceId().equals("springdata.repository:com.example.repo.AuthorRepository"));
    }

    @Test
    void everyDetectedDirectRepoWithAnIndexedEntityGetsExactlyOneRepositoryForEntityLink() {
        List<Artifact> artifacts = SpringDataFixtureArtifacts.allFor("directrepo");
        List<Link> links = links(artifacts, new ArrayList<>());
        // All four repositories resolve to indexed entities → four repository_for_entity links.
        assertThat(links.stream().filter(l -> "repository_for_entity".equals(l.type())).count()).isEqualTo(4);
        assertThat(links).allMatch(l -> "spring-data-jpa".equals(l.producer()));
    }

    @Test
    void repositoryDefinitionAbstractMethodGetsQueriesEntityLink() {
        // The @RepositoryDefinition MetricRepository declares an abstract findByLabel; Metric is indexed.
        List<Artifact> artifacts = SpringDataFixtureArtifacts.allFor("repodef");
        List<Link> links = links(artifacts, new ArrayList<>());
        assertThat(links).anyMatch(l -> "repository_for_entity".equals(l.type())
                && "springdata.repository:com.example.repo.MetricRepository".equals(l.sourceId())
                && "jpa.entity:com.example.model.Metric".equals(l.targetId()));
        assertThat(links).anyMatch(l -> "queries_entity".equals(l.type())
                && l.sourceId().contains("MetricRepository#findByLabel")
                && "jpa.entity:com.example.model.Metric".equals(l.targetId()));
    }

    @Test
    void linkExtractionIsIdempotentAcrossTwoCalls() {
        List<Artifact> artifacts = SpringDataFixtureArtifacts.allFor("methods");
        List<String> first = links(artifacts, new ArrayList<>()).stream().map(Link::id).toList();
        List<String> second = links(artifacts, new ArrayList<>()).stream().map(Link::id).toList();
        assertThat(second).isEqualTo(first);
    }

    @Test
    void linksAreSortedByIdForDeterminism() {
        List<Artifact> artifacts = SpringDataFixtureArtifacts.allFor("directrepo");
        List<String> ids = links(artifacts, new ArrayList<>()).stream().map(Link::id).toList();
        assertThat(ids).isSorted();
    }

    @Test
    void noLinksWhenNoSpringDataRepositoryArtifactsPresent() {
        // Only java-source + jpa artifacts (negative fixture mints no springdata.repository).
        List<Artifact> artifacts = SpringDataFixtureArtifacts.allFor("negative");
        assertThat(links(artifacts, new ArrayList<>())).isEmpty();
    }

    private static Link repositoryForEntity(List<Link> links, String sourceId) {
        return links.stream()
                .filter(l -> "repository_for_entity".equals(l.type()) && sourceId.equals(l.sourceId()))
                .findFirst().orElseThrow(() -> new AssertionError("no repository_for_entity from " + sourceId));
    }
}
