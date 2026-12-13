package io.effective.retrieval.plugin.springdata;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T012 (US2, C-1/I-1/O-3/L-1) — the depth-5 cycle-guarded walk + positional type-arg substitution. Pure
 * over an {@link InterfaceHeaderIndex}. Covers: direct marker detection, transitive custom bases,
 * {@code @NoRepositoryBean} bases, depth-bound + cyclic chains, type-arg-unresolvable cases, marker
 * exclusion from {@code baseRepositories}, and multi-marker first-in-source-order selection.
 */
class RepositoryHierarchyResolverTest {

    private static final String JPA_REPO = "org.springframework.data.jpa.repository.JpaRepository";
    private static final String CRUD_REPO = "org.springframework.data.repository.CrudRepository";
    private static final String DATA_REPO = "org.springframework.data.repository.Repository";

    private static Map<String, List<String>> imports(String... normal) {
        return Map.of("normal", List.of(normal), "static", List.of(), "wildcard", List.of());
    }

    private static InterfaceHeader header(String fqn, List<String> extendsStrings,
            Map<String, List<String>> imports, List<String> typeParamNames, String pkg) {
        return new InterfaceHeader(fqn, extendsStrings, imports, List.of(), Map.of(), typeParamNames, pkg, false);
    }

    private static InterfaceHeader header(String fqn, List<String> extendsStrings,
            Map<String, List<String>> imports, List<String> typeParamNames, String pkg,
            List<String> annotations) {
        return new InterfaceHeader(fqn, extendsStrings, imports, annotations, Map.of(), typeParamNames, pkg, false);
    }

    @Test
    void directJpaRepositoryMarkerWithEntityAtParamZero() {
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(header("com.example.PatientRepository", List.of("JpaRepository<Patient,Integer>"),
                imports(JPA_REPO, "com.example.Patient"), List.of(), "com.example"));

        RepositoryHierarchyResolver.Resolution r =
                RepositoryHierarchyResolver.resolve("com.example.PatientRepository", index);

        assertThat(r.detected()).isTrue();
        assertThat(r.markerType()).isEqualTo(JPA_REPO);
        assertThat(r.entityFqn()).isEqualTo("com.example.Patient");
        assertThat(r.baseRepositories()).isEmpty(); // only the marker in the chain, which is excluded
        assertThat(r.unresolved()).isFalse();
    }

    @Test
    void transitiveCustomBasePositionalSubstitutionReadsTheBindingFromInterfacesString() {
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        // OrderRepository extends BaseRepository<Order,Long>; BaseRepository<T,ID> extends JpaRepository<T,ID>.
        index.add(header("com.example.OrderRepository", List.of("BaseRepository<Order,Long>"),
                imports("com.example.base.BaseRepository", "com.example.Order"), List.of(), "com.example"));
        index.add(header("com.example.base.BaseRepository", List.of("JpaRepository<T,ID>"),
                imports(JPA_REPO), List.of("T", "ID"), "com.example.base"));

        RepositoryHierarchyResolver.Resolution r =
                RepositoryHierarchyResolver.resolve("com.example.OrderRepository", index);

        assertThat(r.detected()).isTrue();
        assertThat(r.markerType()).isEqualTo(JPA_REPO);
        assertThat(r.entityFqn()).isEqualTo("com.example.Order");
        // marker excluded, the custom base INCLUDED (O-3).
        assertThat(r.baseRepositories()).containsExactly("com.example.base.BaseRepository");
    }

    @Test
    void noRepositoryBeanBaseIsNotItselfDetectedButIsIncludedInTheConcreteRepoBases() {
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(new InterfaceHeader("com.example.base.BaseRepository", List.of("JpaRepository<T,ID>"),
                imports(JPA_REPO, "org.springframework.data.repository.NoRepositoryBean"),
                List.of("NoRepositoryBean"), Map.of(), List.of("T", "ID"), "com.example.base", false));
        index.add(header("com.example.OrderRepository", List.of("BaseRepository<Order,Long>"),
                imports("com.example.base.BaseRepository", "com.example.Order"), List.of(), "com.example"));

        // The @NoRepositoryBean base is NOT minted as a repository.
        RepositoryHierarchyResolver.Resolution base =
                RepositoryHierarchyResolver.resolve("com.example.base.BaseRepository", index);
        assertThat(base.detected()).isFalse();

        // The concrete repo IS detected; the @NoRepositoryBean base is present in its baseRepositories.
        RepositoryHierarchyResolver.Resolution concrete =
                RepositoryHierarchyResolver.resolve("com.example.OrderRepository", index);
        assertThat(concrete.detected()).isTrue();
        assertThat(concrete.entityFqn()).isEqualTo("com.example.Order");
        assertThat(concrete.baseRepositories()).containsExactly("com.example.base.BaseRepository");
    }

    @Test
    void deepChainWithinDepthBoundResolvesEntity() {
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(header("com.example.L3", List.of("L2<Deep,Long>"),
                imports("com.example.L2", "com.example.Deep"), List.of(), "com.example"));
        index.add(header("com.example.L2", List.of("L1<A,B>"), imports("com.example.L1"),
                List.of("A", "B"), "com.example"));
        index.add(header("com.example.L1", List.of("JpaRepository<X,Y>"), imports(JPA_REPO),
                List.of("X", "Y"), "com.example"));

        RepositoryHierarchyResolver.Resolution r = RepositoryHierarchyResolver.resolve("com.example.L3", index);
        assertThat(r.detected()).isTrue();
        assertThat(r.entityFqn()).isEqualTo("com.example.Deep");
        assertThat(r.baseRepositories()).containsExactly("com.example.L2", "com.example.L1");
    }

    @Test
    void cyclicExtendsTerminatesDeterministicallyViaTheCycleGuard() {
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(header("com.example.A", List.of("B<Foo,Long>"), imports("com.example.B"), List.of(), "com.example"));
        index.add(header("com.example.B", List.of("A<X,Y>"), imports("com.example.A"),
                List.of("X", "Y"), "com.example"));

        // No StackOverflow; deterministic. No marker in the cycle → not detected.
        RepositoryHierarchyResolver.Resolution r = RepositoryHierarchyResolver.resolve("com.example.A", index);
        assertThat(r.detected()).isFalse();
        assertThat(r).isEqualTo(RepositoryHierarchyResolver.resolve("com.example.A", index));
    }

    @Test
    void typeVariableOnlyBindingAtMarkerParamZeroIsHierarchyUnresolved() {
        // OpenEndedRepository<T> extends JpaRepository<T,Long> — T never binds to a concrete type.
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(header("com.example.OpenEndedRepository", List.of("JpaRepository<T,Long>"),
                imports(JPA_REPO), List.of("T"), "com.example"));

        RepositoryHierarchyResolver.Resolution r =
                RepositoryHierarchyResolver.resolve("com.example.OpenEndedRepository", index);
        assertThat(r.detected()).isTrue();
        assertThat(r.unresolved()).isTrue();
        assertThat(r.entityFqn()).isEmpty();
        assertThat(r.diagnosticCode()).isEqualTo(SpringDataDiagnosticCodes.REPOSITORY_HIERARCHY_UNRESOLVED);
    }

    @Test
    void wildcardAtMarkerParamZeroIsHierarchyUnresolved() {
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(header("com.example.WildRepository", List.of("JpaRepository<?,Long>"),
                imports(JPA_REPO), List.of(), "com.example"));

        RepositoryHierarchyResolver.Resolution r =
                RepositoryHierarchyResolver.resolve("com.example.WildRepository", index);
        assertThat(r.detected()).isTrue();
        assertThat(r.unresolved()).isTrue();
        assertThat(r.diagnosticCode()).isEqualTo(SpringDataDiagnosticCodes.REPOSITORY_HIERARCHY_UNRESOLVED);
    }

    @Test
    void nestedGenericNonSimpleClassAtParamZeroIsHierarchyUnresolved() {
        // JpaRepository<Map<String,Foo>,Long> — param 0 is a nested generic, not a simple class.
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(header("com.example.NestedRepository", List.of("JpaRepository<Map<String,Foo>,Long>"),
                imports(JPA_REPO), List.of(), "com.example"));

        RepositoryHierarchyResolver.Resolution r =
                RepositoryHierarchyResolver.resolve("com.example.NestedRepository", index);
        assertThat(r.detected()).isTrue();
        assertThat(r.unresolved()).isTrue();
        assertThat(r.diagnosticCode()).isEqualTo(SpringDataDiagnosticCodes.REPOSITORY_HIERARCHY_UNRESOLVED);
    }

    @Test
    void crudRepositoryMarkerIsAlsoDetected() {
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(header("com.example.FooRepository", List.of("CrudRepository<Foo,Long>"),
                imports(CRUD_REPO, "com.example.Foo"), List.of(), "com.example"));

        RepositoryHierarchyResolver.Resolution r =
                RepositoryHierarchyResolver.resolve("com.example.FooRepository", index);
        assertThat(r.detected()).isTrue();
        assertThat(r.markerType()).isEqualTo(CRUD_REPO);
        assertThat(r.entityFqn()).isEqualTo("com.example.Foo");
    }

    @Test
    void importFqnGuardRejectsNonSpringSimpleNameRepository() {
        // AcmeRepository extends com.acme.Repository<Thing> — simple name "Repository", but the
        // import-confirmed FQN is com.acme.Repository, NOT the Spring marker.
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(header("com.example.AcmeRepository", List.of("Repository<Thing>"),
                imports("com.acme.Repository", "com.example.Thing"), List.of(), "com.example"));

        RepositoryHierarchyResolver.Resolution r =
                RepositoryHierarchyResolver.resolve("com.example.AcmeRepository", index);
        assertThat(r.detected()).isFalse();
    }

    @Test
    void multipleMarkerSupertypesDetectOnTheFirstInExtendsClauseSourceOrder() {
        // extends JpaRepository<A,Long>, CrudRepository<A,Long> — "first" = source order of interfaces.
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(header("com.example.MultiRepository",
                List.of("JpaRepository<A,Long>", "CrudRepository<A,Long>"),
                imports(JPA_REPO, CRUD_REPO, "com.example.A"), List.of(), "com.example"));

        RepositoryHierarchyResolver.Resolution r =
                RepositoryHierarchyResolver.resolve("com.example.MultiRepository", index);
        assertThat(r.detected()).isTrue();
        assertThat(r.markerType()).isEqualTo(JPA_REPO); // first in source order
        assertThat(r.entityFqn()).isEqualTo("com.example.A");
    }

    @Test
    void bareDataRepositoryMarkerIsDetected() {
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(header("com.example.FooRepository", List.of("Repository<Foo,Long>"),
                imports(DATA_REPO, "com.example.Foo"), List.of(), "com.example"));

        RepositoryHierarchyResolver.Resolution r =
                RepositoryHierarchyResolver.resolve("com.example.FooRepository", index);
        assertThat(r.detected()).isTrue();
        assertThat(r.markerType()).isEqualTo(DATA_REPO);
        assertThat(r.entityFqn()).isEqualTo("com.example.Foo");
    }

    @Test
    void stereotypeRepositoryImportDoesNotDetectABareRepositoryExtends() {
        // M-2 (b): the only Repository-named import is the stereotype annotation, NOT the data marker.
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(header("com.example.StereotypeOnlyRepository", List.of("Repository<Foo,Long>"),
                imports("org.springframework.stereotype.Repository", "com.example.Foo"), List.of(), "com.example"));

        RepositoryHierarchyResolver.Resolution r =
                RepositoryHierarchyResolver.resolve("com.example.StereotypeOnlyRepository", index);
        assertThat(r.detected()).isFalse();
    }

    @Test
    void stereotypeRepositoryImportAlongsideJpaRepositoryStillDetectsViaJpaRepository() {
        // M-2 (a): stereotype @Repository import + extends JpaRepository → detected via JpaRepository.
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(header("com.example.QuoteRepository", List.of("JpaRepository<Quote,Long>"),
                imports("org.springframework.stereotype.Repository", JPA_REPO, "com.example.Quote"),
                List.of(), "com.example"));

        RepositoryHierarchyResolver.Resolution r =
                RepositoryHierarchyResolver.resolve("com.example.QuoteRepository", index);
        assertThat(r.detected()).isTrue();
        assertThat(r.markerType()).isEqualTo(JPA_REPO);
        assertThat(r.entityFqn()).isEqualTo("com.example.Quote");
    }

    @Test
    void repositoryDefinitionAnnotationImportConfirmedIsDetected() {
        // O-1/O-2: import-confirmed @RepositoryDefinition with domainClass=Metric.class.
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(new InterfaceHeader("com.example.MetricRepository", List.of(),
                imports("org.springframework.data.repository.RepositoryDefinition", "com.example.Metric"),
                List.of("RepositoryDefinition"),
                Map.of("RepositoryDefinition", Map.of("domainClass", "Metric.class")),
                List.of(), "com.example", false));

        RepositoryHierarchyResolver.Resolution r =
                RepositoryHierarchyResolver.resolve("com.example.MetricRepository", index);
        assertThat(r.detected()).isTrue();
        assertThat(r.markerType()).isEqualTo("org.springframework.data.repository.RepositoryDefinition");
        assertThat(r.entityFqn()).isEqualTo("com.example.Metric"); // ".class" stripped (L-2)
    }

    @Test
    void repositoryDefinitionSameSimpleNameNonSpringIsNotDetected() {
        // O-1 negative: a non-Spring @RepositoryDefinition (no import-confirmation) MUST NOT match.
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(new InterfaceHeader("com.example.FakeRepoDef", List.of(),
                imports("com.acme.RepositoryDefinition", "com.example.Metric"),
                List.of("RepositoryDefinition"),
                Map.of("RepositoryDefinition", Map.of("domainClass", "Metric.class")),
                List.of(), "com.example", false));

        RepositoryHierarchyResolver.Resolution r =
                RepositoryHierarchyResolver.resolve("com.example.FakeRepoDef", index);
        assertThat(r.detected()).isFalse();
    }

    @Test
    void pagingAndSortingRepositoryMarkerIsDetected() {
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(header("com.example.PageRepository", List.of("PagingAndSortingRepository<Foo,Long>"),
                imports("org.springframework.data.repository.PagingAndSortingRepository", "com.example.Foo"),
                List.of(), "com.example"));

        RepositoryHierarchyResolver.Resolution r =
                RepositoryHierarchyResolver.resolve("com.example.PageRepository", index);
        assertThat(r.detected()).isTrue();
        assertThat(r.markerType())
                .isEqualTo("org.springframework.data.repository.PagingAndSortingRepository");
        assertThat(r.entityFqn()).isEqualTo("com.example.Foo");
    }

    @Test
    void resolveOnAnInterfaceNotInTheIndexIsNotDetected() {
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        assertThat(RepositoryHierarchyResolver.resolve("com.example.Missing", index).detected()).isFalse();
    }

    @Test
    void arrayTypeAtParamZeroIsHierarchyUnresolved() {
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(header("com.example.ArrRepository", List.of("JpaRepository<Foo[],Long>"),
                imports(JPA_REPO, "com.example.Foo"), List.of(), "com.example"));
        RepositoryHierarchyResolver.Resolution r =
                RepositoryHierarchyResolver.resolve("com.example.ArrRepository", index);
        assertThat(r.unresolved()).isTrue();
        assertThat(r.diagnosticCode()).isEqualTo(SpringDataDiagnosticCodes.REPOSITORY_HIERARCHY_UNRESOLVED);
    }

    @Test
    void wildcardImportedEntityAtParamZeroIsEntityUnresolvedNotHierarchyUnresolved() {
        // The hierarchy is fine (a concrete simple name Foo at param 0); only the FQN resolution fails.
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(new InterfaceHeader("com.example.WildEntityRepo", List.of("JpaRepository<Foo,Long>"),
                Map.of("normal", List.of(JPA_REPO), "static", List.of(), "wildcard", List.of("com.example.model.*")),
                List.of(), Map.of(), List.of(), "com.example", false));
        RepositoryHierarchyResolver.Resolution r =
                RepositoryHierarchyResolver.resolve("com.example.WildEntityRepo", index);
        assertThat(r.unresolved()).isTrue();
        assertThat(r.diagnosticCode()).isEqualTo(SpringDataDiagnosticCodes.ENTITY_UNRESOLVED);
    }

    @Test
    void repositoryDefinitionWithoutDomainClassIsHierarchyUnresolved() {
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(new InterfaceHeader("com.example.NoDomainRepo", List.of(),
                imports("org.springframework.data.repository.RepositoryDefinition"),
                List.of("RepositoryDefinition"),
                Map.of("RepositoryDefinition", Map.of("idClass", "Long.class")),
                List.of(), "com.example", false));
        RepositoryHierarchyResolver.Resolution r =
                RepositoryHierarchyResolver.resolve("com.example.NoDomainRepo", index);
        assertThat(r.detected()).isTrue();
        assertThat(r.entityFqn()).isEmpty();
        assertThat(r.diagnosticCode()).isEqualTo(SpringDataDiagnosticCodes.REPOSITORY_HIERARCHY_UNRESOLVED);
    }

    @Test
    void aDetectedNonNoRepositoryBeanBaseAppearsInTheConcreteRepoBaseRepositories() {
        // A plain (non-@NoRepositoryBean) base that is ALSO a repository is still listed as a base of the
        // concrete repo, and the marker remains excluded.
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(header("com.example.base.PlainBase", List.of("JpaRepository<T,ID>"),
                imports(JPA_REPO), List.of("T", "ID"), "com.example.base"));
        index.add(header("com.example.ChildRepository", List.of("PlainBase<Foo,Long>"),
                imports("com.example.base.PlainBase", "com.example.Foo"), List.of(), "com.example"));

        RepositoryHierarchyResolver.Resolution child =
                RepositoryHierarchyResolver.resolve("com.example.ChildRepository", index);
        assertThat(child.detected()).isTrue();
        assertThat(child.entityFqn()).isEqualTo("com.example.Foo");
        assertThat(child.baseRepositories()).containsExactly("com.example.base.PlainBase");
    }

    @Test
    void chainExceedingDepthFiveIsHierarchyUnresolvedWhenMarkerIsBeyondBound() {
        // A>B>C>D>E>F>JpaRepository: the marker is 6 hops away (beyond depth-5) → not reached.
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        String[] names = {"A", "B", "C", "D", "E", "F"};
        for (int i = 0; i < names.length; i++) {
            String next = i + 1 < names.length ? "com.example." + names[i + 1] : JPA_REPO;
            String nextSimple = i + 1 < names.length ? names[i + 1] : "JpaRepository";
            Map<String, List<String>> imp = i + 1 < names.length
                    ? imports(next) : imports(JPA_REPO, "com.example.Deep");
            index.add(header("com.example." + names[i], List.of(nextSimple + "<Deep,Long>"),
                    imp, List.of(), "com.example"));
        }
        RepositoryHierarchyResolver.Resolution r = RepositoryHierarchyResolver.resolve("com.example.A", index);
        // The marker is not reachable within depth 5 → not detected (no false positive, no crash).
        assertThat(r.detected()).isFalse();
    }
}
