package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Feature 443 (SVC-07, FR-004/FR-005): every mutable collaborator field of {@link RetrievalService}
 * is classified, and every LAZILY built one is safely published.
 *
 * <p>The population is computed, never transcribed: every non-static, non-final instance field whose
 * declared type is a project type ({@code io.effective.retrieval.*}). It must be PARTITIONED into
 * <ul>
 *   <li>{@link #LAZY}: built on first use by a getter that reads the field once into a local and
 *       publishes the local. These must be {@code volatile}, or a second thread can see a reference to
 *       a half-built object, or (with a double read) {@code null};
 *   <li>{@link #INJECTED}: assigned only by {@code RetrievalRuntimeFactory}'s {@code with*} chain (or a
 *       field initializer) BEFORE the service escapes. The service is then published through
 *       {@code BoundProjectServiceCache}'s monitor or the facade's volatile {@code activeService}, so
 *       happens-before already covers them. Each names its reason.
 * </ul>
 * A new mutable collaborator fails the build until it is classified by name.
 *
 * <p>The guard checks the MODIFIER. The read-once getter shape (no second read of the field) is
 * review-enforced: a double read is a reordering hazard no single-threaded test can observe.
 */
class RetrievalServicePublicationGuardTest {

    static final Set<String> LAZY = Set.of(
            "agentSearchReadModel", "traverseReadModel", "impactReadModel", "storedIndexLoader",
            "graphQueryReadModel", "reviewContextService", "structuralSearchService", "resolveSymbolService");

    static final Map<String, String> INJECTED = Map.of(
            "structureService", "withStructureService in the factory chain, before publication",
            "clusterRetrievalService", "withClusterRetrievalService in the factory chain, before publication",
            "edgeTypeRegistry", "withEdgeTypeRegistry in the factory chain or the facade constructor",
            "entrypointKindRegistry", "withEntrypointKindRegistry in the factory chain, before publication",
            "structuralPlausibilityRegistry",
            "withStructuralPlausibilityRegistry in the factory chain, before publication",
            "structuralAttributeRegistry",
            "withStructuralAttributeRegistry in the factory chain, before publication",
            "packetExpansionPolicy",
            "withPacketExpansionPolicy in the factory chain, before publication (feature 501)",
            "impactProcessLauncher",
            "withImpactProcessLauncher (feature 531); volatile, null means ProcessLauncher.system(), read once per call");

    /** A field as the guard sees it: its name and whether it is volatile. */
    record Candidate(String name, boolean isVolatile) { }

    static Set<Candidate> population(Class<?> type) {
        return Arrays.stream(type.getDeclaredFields())
                .filter(f -> !Modifier.isStatic(f.getModifiers()) && !Modifier.isFinal(f.getModifiers()))
                .filter(f -> !f.isSynthetic() && f.getType().getName().startsWith("io.effective.retrieval."))
                .map(f -> new Candidate(f.getName(), Modifier.isVolatile(f.getModifiers())))
                .collect(Collectors.toSet());
    }

    /** Named offences; empty means the partition holds and every lazy field is volatile. */
    static Set<String> offences(Set<Candidate> population, Set<String> lazy, Map<String, String> injected) {
        Set<String> found = new TreeSet<>();
        Map<String, Candidate> byName = new TreeMap<>();
        population.forEach(c -> byName.put(c.name(), c));
        for (Candidate candidate : byName.values()) {
            boolean isLazy = lazy.contains(candidate.name());
            boolean isInjected = injected.containsKey(candidate.name());
            if (!isLazy && !isInjected) {
                found.add("unclassified: " + candidate.name());
            }
            if (isLazy && isInjected) {
                found.add("both lazy and injected: " + candidate.name());
            }
            if (isLazy && !candidate.isVolatile()) {
                found.add("lazy but not volatile: " + candidate.name());
            }
        }
        lazy.stream().filter(name -> !byName.containsKey(name)).forEach(name -> found.add("lazy but absent: " + name));
        injected.forEach((name, reason) -> {
            if (!byName.containsKey(name)) {
                found.add("injected but absent: " + name);
            }
            if (reason == null || reason.isBlank()) {
                found.add("injected without a reason: " + name);
            }
        });
        return found;
    }

    @Test
    void everyMutableCollaboratorIsClassifiedAndEveryLazyOneIsVolatile() {
        Set<Candidate> population = population(RetrievalService.class);
        assertThat(population).as("a mistyped filter must not pass vacuously: every classified field is in the population")
                .hasSizeGreaterThanOrEqualTo(LAZY.size() + INJECTED.size());

        assertThat(offences(population, LAZY, INJECTED)).isEmpty();
    }

    @Test
    void eachOffenceIsNamedOnPlantedInputs() {
        Set<Candidate> planted = Set.of(
                new Candidate("lazyOk", true),
                new Candidate("lazyPlain", false),
                new Candidate("injectedOk", false),
                new Candidate("stray", false),
                new Candidate("twice", true),
                new Candidate("blank", false));

        Set<String> found = offences(planted, Set.of("lazyOk", "lazyPlain", "twice", "gone"),
                Map.of("injectedOk", "factory", "twice", "factory", "missing", "factory", "blank", " "));

        assertThat(found).containsExactlyInAnyOrder(
                "lazy but not volatile: lazyPlain",
                "unclassified: stray",
                "both lazy and injected: twice",
                "lazy but absent: gone",
                "injected but absent: missing",
                "injected without a reason: blank");
    }

    @Test
    void thePopulationFilterSeesOnlyMutableProjectTypedInstanceFields() throws Exception {
        Set<String> names = population(Shape.class).stream().map(Candidate::name).collect(Collectors.toSet());

        assertThat(names).containsExactlyInAnyOrder("lazyCollaborator", "plainCollaborator");
        Field plain = Shape.class.getDeclaredField("plainCollaborator");
        assertThat(Modifier.isVolatile(plain.getModifiers())).isFalse();
    }

    // ── US2 AS3/AS4: the behaviour the idiom must keep (plan-gate Important) ─────────────────────

    private static Object lazy(RetrievalService service, String getter) throws Exception {
        java.lang.reflect.Method method = RetrievalService.class.getDeclaredMethod(getter);
        method.setAccessible(true);
        return method.invoke(service);
    }

    private static int capOf(Object resolveSymbolService) throws Exception {
        Field cap = resolveSymbolService.getClass().getDeclaredField("candidateScanCap");
        cap.setAccessible(true);
        return cap.getInt(resolveSymbolService);
    }

    @Test
    void aCapInjectedBeforeTheFirstBuildIsOnTheServiceWhenItIsPublished() throws Exception {
        RetrievalService service = new RetrievalService().withResolveCandidateScanCapForTest(5);

        Object built = lazy(service, "resolveSymbolService");

        assertThat(capOf(built)).as("the published collaborator already carries the cap").isEqualTo(5);
        assertThat(lazy(service, "resolveSymbolService")).as("built once, then reused").isSameAs(built);
    }

    @Test
    void aCapInjectedAfterTheBuildReachesThePublishedService() throws Exception {
        RetrievalService service = new RetrievalService();
        Object built = lazy(service, "resolveSymbolService");
        assertThat(capOf(built)).as("sabotage applied: built uncapped").isEqualTo(Integer.MAX_VALUE);

        service.withResolveCandidateScanCapForTest(7);

        assertThat(capOf(built)).isEqualTo(7);
    }

    @Test
    void aNewStructuralRegistryInvalidatesTheBuiltSearchServiceAndTheNextCallRebuildsIt() throws Exception {
        RetrievalService service = new RetrievalService();
        Object first = lazy(service, "structuralSearchService");
        assertThat(lazy(service, "structuralSearchService")).as("reused while nothing changes").isSameAs(first);

        service.withStructuralAttributeRegistry(
                io.effective.retrieval.core.runtime.schema.StructuralAttributeRegistry.build(
                        java.util.List.of(), Set.of()));
        Object rebuilt = lazy(service, "structuralSearchService");

        assertThat(rebuilt).as("the invalidation forces a rebuild with the new registry").isNotNull()
                .isNotSameAs(first);
        Field registry = rebuilt.getClass().getDeclaredField("registry");
        registry.setAccessible(true);
        Field injected = RetrievalService.class.getDeclaredField("structuralAttributeRegistry");
        injected.setAccessible(true);
        assertThat(registry.get(rebuilt)).isSameAs(injected.get(service));
    }

    @SuppressWarnings("unused")
    private static final class Shape {
        static RetrievalService staticCollaborator;
        final RetrievalService finalCollaborator = null;
        String javaTyped;
        volatile RetrievalService lazyCollaborator;
        RetrievalService plainCollaborator;
    }
}
