package io.effective.retrieval.plugin.springdata;

import io.effective.retrieval.core.api.model.Artifact;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T016 (US1, SC-001/item 3/13 + M-2 positive + L-2) — the re-parse-light extractor mints exactly one
 * {@code springdata.repository} per detected interface across all four markers + import-confirmed
 * {@code @RepositoryDefinition}, with EXACT id / {@code markerType} / {@code entityType} /
 * {@code baseRepositories} (marker excluded) / declaration-line evidence / {@code searchableText}.
 */
class SpringDataRepositoryExtractorTest {

    private static final Path FIXTURES = Path.of("src/test/resources/fixtures");

    private List<Artifact> extract(String fixture) {
        return new SpringDataRepositoryExtractor().extract(FIXTURES.resolve(fixture));
    }

    private static Artifact repo(List<Artifact> artifacts, String fqn) {
        return artifacts.stream()
                .filter(a -> ("springdata.repository:" + fqn).equals(a.id()))
                .findFirst().orElseThrow(() -> new AssertionError("no springdata.repository for " + fqn));
    }

    @Test
    void jpaRepositoryDirectMarkerMintsExactArtifact() {
        List<Artifact> artifacts = extract("directrepo");
        Artifact patient = repo(artifacts, "com.example.repo.PatientRepository");

        assertThat(patient.kind()).isEqualTo("springdata.repository");
        assertThat(patient.id()).isEqualTo("springdata.repository:com.example.repo.PatientRepository");
        assertThat(patient.fields().get("markerType"))
                .isEqualTo("org.springframework.data.jpa.repository.JpaRepository");
        assertThat(patient.fields().get("entityType")).isEqualTo("com.example.model.Patient");
        assertThat(patient.fields().get("baseRepositories")).isEqualTo(List.of());
        assertThat(patient.fields().get("testScope")).isEqualTo(false);
        // Declaration-line evidence (1-based) on the interface declaration — the `public interface`
        // header is on line 4 of the directrepo PatientRepository fixture (exact, not just non-null).
        assertThat(patient.evidence()).hasSize(1);
        assertThat(patient.evidence().get(0).lineStart()).isEqualTo(4);
        assertThat(patient.evidence().get(0).confidence().name()).isEqualTo("EXACT");
        // searchableText carries the repo + entity simple names.
        assertThat(patient.searchableText()).contains("PatientRepository").contains("Patient");
    }

    @Test
    void allFourMarkerKindsAreDetectedWithCorrectMarkerType() {
        List<Artifact> artifacts = extract("directrepo");

        assertThat(repo(artifacts, "com.example.repo.PatientRepository").fields().get("markerType"))
                .isEqualTo("org.springframework.data.jpa.repository.JpaRepository");
        assertThat(repo(artifacts, "com.example.repo.AuthorRepository").fields().get("markerType"))
                .isEqualTo("org.springframework.data.repository.CrudRepository");
        assertThat(repo(artifacts, "com.example.repo.BookRepository").fields().get("markerType"))
                .isEqualTo("org.springframework.data.repository.PagingAndSortingRepository");
        // Bare Repository marker (item 13).
        assertThat(repo(artifacts, "com.example.repo.CustomerRepository").fields().get("markerType"))
                .isEqualTo("org.springframework.data.repository.Repository");

        // Exactly four repositories, one per detected interface.
        assertThat(artifacts.stream().filter(a -> "springdata.repository".equals(a.kind())).count()).isEqualTo(4);
    }

    @Test
    void repositoryDefinitionPathMintsWithAnnotationMarkerTypeAndClassStrippedEntity() {
        List<Artifact> artifacts = extract("repodef");
        Artifact metric = repo(artifacts, "com.example.repo.MetricRepository");

        // O-2: markerType for an @RepositoryDefinition repository is the annotation FQN.
        assertThat(metric.fields().get("markerType"))
                .isEqualTo("org.springframework.data.repository.RepositoryDefinition");
        // L-2: domainClass arrives as "Metric.class"; ".class" stripped before FQN resolution.
        assertThat(metric.fields().get("entityType")).isEqualTo("com.example.model.Metric");
        assertThat(artifacts.stream().filter(a -> "springdata.repository".equals(a.kind())).count()).isEqualTo(1);
    }

    @Test
    void transitiveCustomBaseExcludesMarkerAndIncludesTheBase() {
        List<Artifact> artifacts = extract("customrepo");
        Artifact order = repo(artifacts, "com.example.repo.OrderRepository");

        assertThat(order.fields().get("entityType")).isEqualTo("com.example.model.Order");
        assertThat(order.fields().get("baseRepositories")).isEqualTo(List.of("com.example.base.BaseRepository"));
        // The @NoRepositoryBean base is NOT minted as a repository (only the concrete repo).
        assertThat(artifacts.stream().filter(a -> "springdata.repository".equals(a.kind())).count()).isEqualTo(1);
        assertThat(maybeRepo(artifacts, "com.example.base.BaseRepository")).isEmpty();
    }

    @Test
    void stereotypeRepositoryImportPlusJpaRepositoryDetectsViaJpaRepository() {
        // M-2 positive: QuoteRepository imports the stereotype @Repository AND extends JpaRepository.
        List<Artifact> artifacts = extract("stereotype");
        Artifact quote = repo(artifacts, "com.example.repo.QuoteRepository");

        assertThat(quote.fields().get("markerType"))
                .isEqualTo("org.springframework.data.jpa.repository.JpaRepository");
        assertThat(quote.fields().get("entityType")).isEqualTo("com.example.model.Quote");
    }

    @Test
    void nestedGenericAtParamZeroEmitsArtifactWithEmptyEntityType() {
        // US2.1a: the splitter must NOT mis-split the inner comma; param 0 is a non-simple-class → unresolved.
        List<Artifact> artifacts = extract("nestedgeneric");
        Artifact nested = repo(artifacts, "com.example.repo.NestedRepository");
        assertThat(nested.fields().get("entityType")).isEqualTo("");
    }

    @Test
    void bareRepositoryMarkerResolvesEntity() {
        List<Artifact> artifacts = extract("barerepo");
        Artifact foo = repo(artifacts, "com.example.repo.FooRepository");
        assertThat(foo.fields().get("entityType")).isEqualTo("com.example.model.Foo");
        assertThat(foo.fields().get("markerType")).isEqualTo("org.springframework.data.repository.Repository");
    }

    @Test
    void deepChainWithinDepthBoundResolvesTheLeafEntityAndOrdersBases() {
        List<Artifact> artifacts = extract("deepchain");
        Artifact l3 = repo(artifacts, "com.example.repo.L3Repository");
        assertThat(l3.fields().get("entityType")).isEqualTo("com.example.model.Deep");
        // The @NoRepositoryBean L2/L1 bases are present in walk order; only L3 is minted.
        assertThat(l3.fields().get("baseRepositories"))
                .isEqualTo(List.of("com.example.repo.L2Repository", "com.example.repo.L1Repository"));
        assertThat(artifacts.stream().filter(a -> "springdata.repository".equals(a.kind())).count()).isEqualTo(1);
    }

    @Test
    void cyclicChainTerminatesAndMintsNothing() {
        // No marker in the cycle → no repository; the walk must not crash (cycle guard).
        List<Artifact> artifacts = extract("cyclic");
        assertThat(artifacts.stream().filter(a -> "springdata.repository".equals(a.kind()))).isEmpty();
    }

    @Test
    void wildcardImportedEntityYieldsEmptyEntityTypeAndCleanSearchableText() {
        List<Artifact> artifacts = extract("wildcard");
        Artifact gadget = repo(artifacts, "com.example.repo.GadgetRepository");
        assertThat(gadget.fields().get("entityType")).isEqualTo("");
        assertThat(gadget.searchableText()).isEqualTo("GadgetRepository");
        assertThat(gadget.fields().get("unresolvedReason")).isEqualTo("springdata.entity_unresolved");
    }

    @Test
    void sameSimpleNameAmbiguityYieldsEmptyEntityTypeWithEntityUnresolvedReason() {
        List<Artifact> artifacts = extract("ambiguity");
        Artifact thing = repo(artifacts, "com.example.repo.ThingRepository");
        assertThat(thing.fields().get("entityType")).isEqualTo("");
        assertThat(thing.fields().get("unresolvedReason")).isEqualTo("springdata.entity_unresolved");
    }

    @Test
    void nestedGenericRecordsHierarchyUnresolvedReason() {
        Artifact nested = repo(extract("nestedgeneric"), "com.example.repo.NestedRepository");
        assertThat(nested.fields().get("unresolvedReason"))
                .isEqualTo("springdata.repository_hierarchy_unresolved");
    }

    @Test
    void methodsInterfaceMintsAndCarriesEntityType() {
        Artifact widget = repo(extract("methods"), "com.example.repo.WidgetRepository");
        assertThat(widget.fields().get("entityType")).isEqualTo("com.example.model.Widget");
        // The module is derived from the source-root path.
        assertThat(widget.module()).isEqualTo("root");
    }

    @Test
    void evidenceCarriesTheProjectRootRelativeSourcePath() {
        Artifact patient = repo(extract("directrepo"), "com.example.repo.PatientRepository");
        assertThat(patient.evidence().get(0).sourcePath())
                .isEqualTo("src/main/java/com/example/repo/PatientRepository.java");
        assertThat(patient.sourceLocation())
                .isEqualTo("src/main/java/com/example/repo/PatientRepository.java");
    }

    private static Optional<Artifact> maybeRepo(List<Artifact> artifacts, String fqn) {
        return artifacts.stream()
                .filter(a -> ("springdata.repository:" + fqn).equals(a.id()))
                .findFirst();
    }
}
