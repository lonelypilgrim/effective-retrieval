package io.effective.retrieval.core.runtime.fixcontext.risk;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 181 (FR-003) — the fact derivation parity: the engine-internal {@code u} set-union/dedup, the
 * {@code unresolvedDistinctPresent} relational predicate, the pre-cap {@code inboundCallerCount}, the three
 * bool graph reads, and {@code edgeCount(type)} over a real fixture snapshot. This logic is NOT rule-expressible.
 */
class RiskFactProviderTest {

    private final RiskFactProvider provider = new RiskFactProvider();

    private static final String SUBJECT = "java.method:com.example.Obs#setPerson(Person)";
    private static final String TYPE = "java.class:com.example.Obs";
    private static final String TYPE_FQN = "com.example.Obs";

    private static TestCoverageView coverage(int callEvidence, int namingOnly, int interfaceAmbiguity) {
        return new TestCoverageView(TestCoverageView.STATUS_OK, SUBJECT, "java.method",
                TestCoverageView.DIRECTION_COVERED_BY, List.of(),
                new TestCoverageView.Notes(callEvidence, namingOnly, interfaceAmbiguity, 0),
                false, 0, null);
    }

    private static Neighbor heuristicDcf(String id) {
        return new Neighbor(id, "java.method", id, "HEURISTIC", "declaring-class-fallback", 1, false);
    }

    private static Neighbor inferred(String id) {
        return new Neighbor(id, "java.method", id, "INFERRED", "exact-member", 1, false);
    }

    private static Neighbor multiCandidate(String id) {
        return new Neighbor(id, "java.method", id, "INFERRED", "single-implementor-interface", 3, false);
    }

    @Test
    void persistedEntityAndDeprecatedGraphReads() {
        GraphSnapshot snapshot = new Snap()
                .art(SUBJECT, "java.method", "setPerson")
                .art(TYPE, "java.class", TYPE_FQN)
                .art("jpa.entity:" + TYPE_FQN, "jpa.entity", TYPE_FQN)
                .art("db.table:obs", "db.table", "obs")
                .art("migration.risk:r1", "migration.risk", "deprecated")
                .link(TYPE, SUBJECT, "declares")
                .link("jpa.entity:" + TYPE_FQN, "db.table:obs", "maps_to")
                .link(SUBJECT, "migration.risk:r1", "has_risk")
                .build();
        RiskFacts facts = provider.derive(snapshot, SUBJECT, null, TYPE, List.of(), List.of(), coverage(1, 0, 0),
                Set.of());
        assertThat(facts.persistedEntityMember()).isTrue();
        assertThat(facts.deprecatedDeclaration()).isTrue();
        assertThat(facts.publicEntrypoint()).isFalse();
    }

    @Test
    void uncertaintyUnitCountDedupesHeuristicDcfAndAddsInterfaceAmbiguity() {
        // Same targetId is BOTH heuristic and dcf — counted ONCE; + interfaceAmbiguity 2 → u = 1 + 2 = 3.
        List<Neighbor> callees = List.of(heuristicDcf("c0"));
        RiskFacts facts = provider.derive(null, SUBJECT, null, TYPE, List.of(), callees, coverage(1, 0, 2), Set.of());
        assertThat(facts.uncertaintyUnitCount()).isEqualTo(3);
        assertThat(facts.interfaceAmbiguityCount()).isEqualTo(2);
    }

    @Test
    void unresolvedDistinctPresentWhenCandidateCountGtOneAndNotInUncertainSet() {
        List<Neighbor> callees = List.of(multiCandidate("c0"));
        RiskFacts facts = provider.derive(null, SUBJECT, null, TYPE, List.of(), callees, coverage(1, 0, 0), Set.of());
        assertThat(facts.unresolvedDistinctPresent()).isTrue();
        assertThat(facts.uncertaintyUnitCount()).isZero(); // multiCandidate is not heuristic/dcf
    }

    @Test
    void unresolvedNotCountedWhenAlsoInUncertainSet() {
        // A heuristic edge with candidateCount>1 is already in the uncertain set → not double-counted as unresolved.
        Neighbor n = new Neighbor("c0", "java.method", "c0", "HEURISTIC", "declaring-class-fallback", 3, false);
        RiskFacts facts = provider.derive(null, SUBJECT, null, TYPE, List.of(), List.of(n), coverage(1, 0, 0), Set.of());
        assertThat(facts.unresolvedDistinctPresent()).isFalse();
        assertThat(facts.uncertaintyUnitCount()).isEqualTo(1);
    }

    @Test
    void inboundCallerCountIsPreCapCallerListSize() {
        List<Neighbor> callers = List.of(inferred("a"), inferred("b"), inferred("c"));
        RiskFacts facts = provider.derive(null, SUBJECT, null, TYPE, callers, List.of(), coverage(1, 0, 0), Set.of());
        assertThat(facts.inboundCallerCount()).isEqualTo(3);
    }

    @Test
    void publicEntrypointViaSpringEndpoint() {
        GraphSnapshot snapshot = new Snap()
                .art(SUBJECT, "java.method", "setPerson")
                .art(TYPE, "java.class", TYPE_FQN)
                .art("spring.endpoint:e1", "spring.endpoint", "GET /x")
                .link(TYPE, SUBJECT, "declares")
                .link("spring.endpoint:e1", SUBJECT, "spring.endpoint.handled_by")
                .build();
        RiskFacts facts = provider.derive(snapshot, SUBJECT, null, TYPE, List.of(), List.of(), coverage(1, 0, 0),
                Set.of());
        assertThat(facts.publicEntrypoint()).isTrue();
    }

    @Test
    void edgeCountCountsIncidentEdgesOfTheRequestedType() {
        GraphSnapshot snapshot = new Snap()
                .art(SUBJECT, "java.method", "setPerson")
                .art("java.method:com.example.A#x()", "java.method", "x")
                .art("java.method:com.example.B#y()", "java.method", "y")
                .link("java.method:com.example.A#x()", SUBJECT, "calls")
                .link(SUBJECT, "java.method:com.example.B#y()", "calls")
                .build();
        RiskFacts facts = provider.derive(snapshot, SUBJECT, null, null, List.of(), List.of(), coverage(1, 0, 0),
                Set.of("calls"));
        // one inbound + one outbound calls edge incident to the subject = 2.
        assertThat(facts.value(RiskRuleCodes.FACT_EDGE_COUNT, "calls")).isEqualTo(2);
    }

    // ===== feature 189 (FR-008/FR-014): the crossed_boundary_count edge matrix =====
    // Semantics = the 155 crossModule projection: distinct non-subject modules over BOTH neighbor
    // lists via targetId(); absent/blank neighbor module → "root"; subject root/blank → 0; never throws.

    private static final String SUBJECT_MODULE = "api";

    private static Artifact subjectIn(String module) {
        return artifact(SUBJECT, module);
    }

    private static Artifact artifact(String id, String module) {
        return new Artifact(id, "java.method", module, "setPerson", "setPerson", "setPerson", "setPerson",
                "a/setPerson.java", Map.of(), "test", "gen-1",
                List.of(new Evidence("test", "a/setPerson.java", 1, 1, "s", "fixture", Confidence.EXACT)));
    }

    /** A snapshot whose neighbor artifacts live in the given modules; neighbor IDs are n0, n1, …. */
    private static GraphSnapshot moduleSnapshot(String... neighborModules) {
        Snap snap = new Snap().artIn(SUBJECT, "java.method", "setPerson", SUBJECT_MODULE);
        for (int i = 0; i < neighborModules.length; i++) {
            snap.artIn("java.method:n" + i, "java.method", "n" + i, neighborModules[i]);
        }
        return snap.build();
    }

    private int boundaryCount(GraphSnapshot snapshot, Artifact subject,
                              List<Neighbor> callers, List<Neighbor> callees) {
        return provider.derive(snapshot, SUBJECT, subject, TYPE, callers, callees, coverage(1, 0, 0),
                Set.of()).crossedBoundaryCount();
    }

    @Test
    void boundaryCountIsDistinctNonSubjectModulesAcrossBothDirections() {
        // api subject; caller in web, callee in service → 2 distinct crossed modules.
        GraphSnapshot snapshot = moduleSnapshot("web", "service");
        int count = boundaryCount(snapshot, subjectIn(SUBJECT_MODULE),
                List.of(inferred("java.method:n0")), List.of(inferred("java.method:n1")));
        assertThat(count).isEqualTo(2);
    }

    @Test
    void boundaryCountDedupesNeighborsInTheSameOtherModule() {
        GraphSnapshot snapshot = moduleSnapshot("web", "web");
        int count = boundaryCount(snapshot, subjectIn(SUBJECT_MODULE),
                List.of(inferred("java.method:n0")), List.of(inferred("java.method:n1")));
        assertThat(count).isEqualTo(1);
    }

    @Test
    void boundaryCountZeroWhenAllNeighborsShareTheSubjectModule() {
        GraphSnapshot snapshot = moduleSnapshot(SUBJECT_MODULE, SUBJECT_MODULE);
        int count = boundaryCount(snapshot, subjectIn(SUBJECT_MODULE),
                List.of(inferred("java.method:n0")), List.of(inferred("java.method:n1")));
        assertThat(count).isZero();
    }

    @Test
    void boundaryCountZeroForRootAndBlankSubjectModules() {
        // No fabricated boundary (the 155 guard): a root/blank-module subject reports 0 even with
        // neighbors in real modules. NOTE: the Artifact constructor coerces blank → "root", and the
        // provider guards null/blank too (a defensive replication of the same rule).
        GraphSnapshot snapshot = moduleSnapshot("web");
        for (String module : new String[]{"root", "", "  "}) {
            int count = boundaryCount(snapshot, subjectIn(module), List.of(inferred("java.method:n0")), List.of());
            assertThat(count).as("subject module '" + module + "'").isZero();
        }
    }

    @Test
    void boundaryCountZeroOnNullSnapshotNullSubjectArtifactNullListsAndNoNeighbors() {
        // The never-throws provider contract (FR-014); each row asserts the exact 0.
        GraphSnapshot snapshot = moduleSnapshot("web");
        assertThat(boundaryCount(null, subjectIn(SUBJECT_MODULE), List.of(inferred("java.method:n0")), List.of()))
                .as("null snapshot").isZero();
        assertThat(boundaryCount(snapshot, null, List.of(inferred("java.method:n0")), List.of()))
                .as("null subjectArtifact").isZero();
        assertThat(boundaryCount(snapshot, subjectIn(SUBJECT_MODULE), null, null))
                .as("null neighbor lists").isZero();
        assertThat(boundaryCount(snapshot, subjectIn(SUBJECT_MODULE), List.of(), List.of()))
                .as("zero neighbors").isZero();
    }

    @Test
    void absentNeighborArtifactReadsAsRootCrossingForANonRootSubject() {
        // n0 exists in web; "ghost" is NOT in the snapshot → module "root" ≠ "api" → counts as a crossing;
        // distinct set = {root, web} → 2.
        GraphSnapshot snapshot = moduleSnapshot("web");
        int count = boundaryCount(snapshot, subjectIn(SUBJECT_MODULE),
                List.of(inferred("java.method:n0")), List.of(inferred("java.method:ghost")));
        assertThat(count).isEqualTo(2);
    }

    @Test
    void callerOnlyAndCalleeOnlyCrossingsBothCountViaTargetId() {
        GraphSnapshot snapshot = moduleSnapshot("web");
        assertThat(boundaryCount(snapshot, subjectIn(SUBJECT_MODULE), List.of(inferred("java.method:n0")), List.of()))
                .as("caller-only").isEqualTo(1);
        assertThat(boundaryCount(snapshot, subjectIn(SUBJECT_MODULE), List.of(), List.of(inferred("java.method:n0"))))
                .as("callee-only").isEqualTo(1);
    }

    @Test
    void boundaryFactValueResolvesThroughTheClosedValueSwitch() {
        GraphSnapshot snapshot = moduleSnapshot("web", "service");
        RiskFacts facts = provider.derive(snapshot, SUBJECT, subjectIn(SUBJECT_MODULE), TYPE,
                List.of(inferred("java.method:n0")), List.of(inferred("java.method:n1")), coverage(1, 0, 0), Set.of());
        assertThat(facts.value(RiskRuleCodes.FACT_CROSSED_BOUNDARY_COUNT, null)).isEqualTo(2L);
    }

    @Test
    void boundaryDerivationIsDeterministicAcrossRepeats() {
        GraphSnapshot snapshot = moduleSnapshot("web", "service", "web");
        List<Neighbor> callers = List.of(inferred("java.method:n0"), inferred("java.method:n2"));
        List<Neighbor> callees = List.of(inferred("java.method:n1"));
        int first = boundaryCount(snapshot, subjectIn(SUBJECT_MODULE), callers, callees);
        assertThat(first).isEqualTo(2);
        for (int i = 0; i < 5; i++) {
            assertThat(boundaryCount(snapshot, subjectIn(SUBJECT_MODULE), callers, callees)).isEqualTo(first);
        }
    }

    /** A minimal local snapshot builder (the shared FixContextFixtures is package-private). */
    private static final class Snap {
        private static final String GEN = "gen-1";
        private final List<Artifact> artifacts = new ArrayList<>();
        private final List<Link> links = new ArrayList<>();

        Snap art(String id, String kind, String name) {
            return artIn(id, kind, name, "root");
        }

        Snap artIn(String id, String kind, String name, String module) {
            artifacts.add(new Artifact(id, kind, module, name, name, name, name, "a/" + name + ".java",
                    Map.of(), "test", GEN,
                    List.of(new Evidence("test", "a/" + name + ".java", 1, 1, "s", "fixture", Confidence.EXACT))));
            return this;
        }

        Snap link(String sourceId, String targetId, String type) {
            links.add(new Link(type + ":" + sourceId + "->" + targetId, sourceId, targetId, type,
                    Confidence.EXACT, "fixture-link", Map.of(), "test", GEN,
                    List.of(new Evidence("test", "Link.java", 1, 1, "s", "fixture", Confidence.EXACT))));
            return this;
        }

        GraphSnapshot build() {
            return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
        }
    }
}
