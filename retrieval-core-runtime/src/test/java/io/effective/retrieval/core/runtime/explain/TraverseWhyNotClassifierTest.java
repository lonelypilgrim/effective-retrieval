package io.effective.retrieval.core.runtime.explain;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseDirection;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseQuery;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 254 (T004) — the full FR-003 ordered decision tree + guards, exact {@code code} +
 * message/recovery template text (data-model.md §"Message / recovery template text"). Exact
 * assertions only (TQ-003/TQ-004).
 */
class TraverseWhyNotClassifierTest {

    private static Artifact artifact(String id, String kind) {
        return new Artifact(id, kind, "m", id, id, "s", "s", "src/x.java", Map.of(), "p", "gen",
                List.of(new Evidence("p", "src/x.java", 1, 1, "", "f", Confidence.EXACT)));
    }

    private static Link link(String from, String to, String type) {
        return new Link(from + "|" + type + "|" + to, from, to, type, Confidence.EXACT, "r", Map.of(), "p", "gen",
                List.of(new Evidence("p", "src/x.java", 1, 1, "", "f", Confidence.EXACT)));
    }

    private static GraphSnapshot snapshot(List<Artifact> artifacts, List<Link> links) {
        return new GraphSnapshotStore().build("gen", "gen", artifacts, links);
    }

    private static TraverseQuery query(String from, TraverseDirection direction, Set<String> filter) {
        return new TraverseQuery(from, null, 8, 3, filter, direction);
    }

    private static TraverseResult empty() {
        return new TraverseResult("FRESH", List.of(), false, List.of());
    }

    // ---- guards ----

    @Test
    void pathsNonEmptyReturnsEmptyOptional() {
        GraphSnapshot snapshot = snapshot(List.of(artifact("java.class:a.b.C", "java.class")), List.of());
        TraverseResult nonEmpty = new TraverseResult("FRESH",
                List.of(new RetrievalService.TraversePath(List.of("a:1", "a:2"), List.of("calls"), 1, 1.0)),
                false, List.of());

        assertThat(TraverseWhyNotClassifier.classify(
                query("java.class:a.b.C", TraverseDirection.REVERSE, Set.of()), nonEmpty, snapshot))
                .isEmpty();
    }

    @Test
    void nullSnapshotReturnsEmptyOptional() {
        assertThat(TraverseWhyNotClassifier.classify(
                query("java.class:a.b.C", TraverseDirection.REVERSE, Set.of()), empty(), null))
                .isEmpty();
    }

    // ---- rule 1: missing_endpoint ----

    @Test
    void rule1MissingEndpoint_absentIdZeroCandidates() {
        GraphSnapshot snapshot = snapshot(List.of(artifact("java.method:a.b.C#other(Map)", "java.method")), List.of());

        Optional<TraverseWhyNot> whyNot = TraverseWhyNotClassifier.classify(
                query("java.method:x.y.Z#missing", TraverseDirection.FORWARD, Set.of()), empty(), snapshot);

        assertThat(whyNot).isPresent();
        assertThat(whyNot.get().code()).isEqualTo("missing_endpoint");
        assertThat(whyNot.get().message())
                .isEqualTo("from artifact 'java.method:x.y.Z#missing' does not exist in the index.");
        assertThat(whyNot.get().recovery())
                .isEqualTo("Fix the id or re-index; no candidate ids share this prefix in the current snapshot.");
    }

    // ---- rule 2: overloaded_method_id ----

    @Test
    void rule2OverloadedMethodId_orderedCandidateList() {
        GraphSnapshot snapshot = snapshot(List.of(
                artifact("java.method:a.b.C#create(String,Map)", "java.method"),
                artifact("java.method:a.b.C#create(Map)", "java.method")), List.of());

        Optional<TraverseWhyNot> whyNot = TraverseWhyNotClassifier.classify(
                query("java.method:a.b.C#create", TraverseDirection.FORWARD, Set.of()), empty(), snapshot);

        assertThat(whyNot).isPresent();
        assertThat(whyNot.get().code()).isEqualTo("overloaded_method_id");
        assertThat(whyNot.get().message()).isEqualTo(
                "from id 'java.method:a.b.C#create' is a method id without a parameter signature; "
                        + "node ids are signature-qualified.");
        // FR-004 ascending order, ", " delim.
        assertThat(whyNot.get().recovery()).isEqualTo(
                "Retry with one of these candidate ids: java.method:a.b.C#create(Map), "
                        + "java.method:a.b.C#create(String,Map)");
    }

    @Test
    void rule2InnerClassDecoyExcluded() {
        GraphSnapshot snapshot = snapshot(List.of(
                artifact("java.method:a.b.C$Inner#create(Map)", "java.method"),
                artifact("java.method:a.b.C$Inner#create(String,Map)", "java.method"),
                artifact("java.method:a.b.C$Inner2#create(Map)", "java.method")), List.of());

        Optional<TraverseWhyNot> whyNot = TraverseWhyNotClassifier.classify(
                query("java.method:a.b.C$Inner#create", TraverseDirection.FORWARD, Set.of()), empty(), snapshot);

        assertThat(whyNot).isPresent();
        assertThat(whyNot.get().code()).isEqualTo("overloaded_method_id");
        assertThat(whyNot.get().recovery())
                .doesNotContain("C$Inner2")
                .isEqualTo("Retry with one of these candidate ids: java.method:a.b.C$Inner#create(Map), "
                        + "java.method:a.b.C$Inner#create(String,Map)");
    }

    // ---- rule 3: class_node_no_incoming ----

    @Test
    void rule3ClassNodeNoIncoming_reverseWithCallersOnMethods() {
        // Class node exists; its method has a caller, but the CLASS node has no incoming call edges.
        GraphSnapshot snapshot = snapshot(List.of(
                artifact("java.class:a.b.C", "java.class"),
                artifact("java.method:a.b.C#m()", "java.method"),
                artifact("java.method:a.b.Caller#x()", "java.method")),
                List.of(link("java.method:a.b.Caller#x()", "java.method:a.b.C#m()", "calls")));

        Optional<TraverseWhyNot> whyNot = TraverseWhyNotClassifier.classify(
                query("java.class:a.b.C", TraverseDirection.REVERSE, Set.of()), empty(), snapshot);

        assertThat(whyNot).isPresent();
        assertThat(whyNot.get().code()).isEqualTo("class_node_no_incoming");
        assertThat(whyNot.get().message()).isEqualTo(
                "'java.class:a.b.C' is a java.class node; calls edges target its java.method nodes, "
                        + "so a reverse/both traverse from the class has no incoming call edges.");
        assertThat(whyNot.get().recovery())
                .contains("impact()")
                .contains("java.method")
                .isEqualTo("Traverse from a java.method node on this class, or use impact() to find "
                        + "what depends on the class.");
    }

    @Test
    void rule3FilterSemantics_unrelatedIncomingPresentButZeroOfFilterType() {
        // The class node HAS an incoming edge of an unrelated type, but the query filters to "calls"
        // only → zero incoming of the filtered type → still class_node_no_incoming.
        GraphSnapshot snapshot = snapshot(List.of(
                artifact("java.class:a.b.C", "java.class"),
                artifact("java.class:a.b.Other", "java.class")),
                List.of(link("java.class:a.b.Other", "java.class:a.b.C", "extends")));

        Optional<TraverseWhyNot> whyNot = TraverseWhyNotClassifier.classify(
                query("java.class:a.b.C", TraverseDirection.REVERSE, Set.of("calls")), empty(), snapshot);

        assertThat(whyNot).isPresent();
        assertThat(whyNot.get().code()).isEqualTo("class_node_no_incoming");
    }

    @Test
    void rule3FilterEmpty_countsAllIncoming_soAnyIncomingFallsToRule4() {
        // No filter → ALL incoming edges count. The class node HAS an incoming edge → rule 3 does NOT
        // fire (zero-incoming precondition fails) → falls to rule 4.
        GraphSnapshot snapshot = snapshot(List.of(
                artifact("java.class:a.b.C", "java.class"),
                artifact("java.class:a.b.Other", "java.class")),
                List.of(link("java.class:a.b.Other", "java.class:a.b.C", "extends")));

        Optional<TraverseWhyNot> whyNot = TraverseWhyNotClassifier.classify(
                query("java.class:a.b.C", TraverseDirection.REVERSE, Set.of()), empty(), snapshot);

        assertThat(whyNot).isPresent();
        assertThat(whyNot.get().code()).isEqualTo("no_path_within_bounds");
    }

    @Test
    void rule3MalformedFilterIsCleanedLikeTheTraversal_blankEntriesCountAllIncoming() {
        // A filter of only blank entries cleans to empty ⇒ ALL incoming count (matching the BFS). The
        // class node HAS an incoming edge → rule 3 does NOT fire → rule 4 (the classifier must not treat
        // a {""} filter as "filtered, matches nothing", which would wrongly emit class_node_no_incoming).
        GraphSnapshot snapshot = snapshot(List.of(
                artifact("java.class:a.b.C", "java.class"),
                artifact("java.class:a.b.Other", "java.class")),
                List.of(link("java.class:a.b.Other", "java.class:a.b.C", "extends")));

        Set<String> blankFilter = new java.util.HashSet<>();
        blankFilter.add("");
        blankFilter.add("   ");
        Optional<TraverseWhyNot> whyNot = TraverseWhyNotClassifier.classify(
                query("java.class:a.b.C", TraverseDirection.REVERSE, blankFilter), empty(), snapshot);

        assertThat(whyNot).isPresent();
        assertThat(whyNot.get().code()).isEqualTo("no_path_within_bounds");
    }

    @Test
    void rule3BothWins_zeroIncomingAndZeroForward() {
        // TQ-006a: direction=both, class node, zero incoming AND zero forward → reverse cause wins.
        GraphSnapshot snapshot = snapshot(List.of(artifact("java.class:a.b.C", "java.class")), List.of());

        Optional<TraverseWhyNot> whyNot = TraverseWhyNotClassifier.classify(
                query("java.class:a.b.C", TraverseDirection.BOTH, Set.of()), empty(), snapshot);

        assertThat(whyNot).isPresent();
        assertThat(whyNot.get().code()).isEqualTo("class_node_no_incoming");
    }

    // ---- rule 4: no_path_within_bounds ----

    @Test
    void rule4ForwardOnlyClassNode_fallsToNoPath() {
        // TQ-006b: class node, forward-only → rule 3 requires reverse → falls to rule 4.
        GraphSnapshot snapshot = snapshot(List.of(artifact("java.class:a.b.C", "java.class")), List.of());

        Optional<TraverseWhyNot> whyNot = TraverseWhyNotClassifier.classify(
                query("java.class:a.b.C", TraverseDirection.FORWARD, Set.of()), empty(), snapshot);

        assertThat(whyNot).isPresent();
        assertThat(whyNot.get().code()).isEqualTo("no_path_within_bounds");
        assertThat(whyNot.get().message())
                .isEqualTo("No path was found from 'java.class:a.b.C' within the searched depth/path bounds.");
        assertThat(whyNot.get().recovery())
                .isEqualTo("Widen maxDepth, relax linkTypeFilter, or check the id.");
    }

    @Test
    void rule4SingleCandidateBareId_resolvesToRule4NotOverloaded() {
        // Exactly ONE prefix candidate (a method node) → resolves to it → rule 3 (not a class) fails →
        // rule 4. Must NOT be overloaded_method_id and must NOT be silent-none.
        GraphSnapshot snapshot = snapshot(List.of(
                artifact("java.method:a.b.C#create(Map)", "java.method")), List.of());

        Optional<TraverseWhyNot> whyNot = TraverseWhyNotClassifier.classify(
                query("java.method:a.b.C#create", TraverseDirection.FORWARD, Set.of()), empty(), snapshot);

        assertThat(whyNot).isPresent();
        assertThat(whyNot.get().code())
                .isNotEqualTo("overloaded_method_id")
                .isEqualTo("no_path_within_bounds");
    }

    @Test
    void rule4SingleCandidateBareId_resolvedClassReverse_isClassNodeNoIncoming() {
        // The single candidate is a java.class node and direction includes reverse → rule 3 over the
        // RESOLVED node (proves rules 3/4 read the resolved endpoint, not the raw bare request id).
        GraphSnapshot snapshot = snapshot(List.of(artifact("java.class:a.b.C", "java.class")), List.of());

        // A "bare" class id resolving to exactly one candidate (the class id has no '(' so it's bare;
        // but it also exists outright, so existence wins → resolved id is itself).
        Optional<TraverseWhyNot> whyNot = TraverseWhyNotClassifier.classify(
                query("java.class:a.b.C", TraverseDirection.REVERSE, Set.of()), empty(), snapshot);

        assertThat(whyNot).isPresent();
        assertThat(whyNot.get().code()).isEqualTo("class_node_no_incoming");
    }

    @Test
    void nonJavaClassKindFallsToNoPath() {
        // FR-003a: a resolved non-java.class kind never matches rule 3.
        GraphSnapshot snapshot = snapshot(List.of(artifact("db.table:CUSTOMER", "db.table")), List.of());

        Optional<TraverseWhyNot> whyNot = TraverseWhyNotClassifier.classify(
                query("db.table:CUSTOMER", TraverseDirection.REVERSE, Set.of()), empty(), snapshot);

        assertThat(whyNot).isPresent();
        assertThat(whyNot.get().code()).isEqualTo("no_path_within_bounds");
    }

    // ---- rule 2: java.method kind predicate (FR-003 rule 2 "method id") ----

    @Test
    void rule2NonMethodKindPrefixMatchesDoNotEmitOverloaded_fallToRule4() {
        // FR-003 rule 2 normatively requires a METHOD id. A bare id with ≥2 prefix candidates whose
        // candidates are NOT java.method kind (CandidateEnumerator is kind-agnostic) must NOT be
        // classified overloaded_method_id. Here the bare id resolves to two java.class candidates with a
        // shared overload-like prefix (e.g. signature-like text in a non-method kind) → falls through the
        // ordered tree. The bare id is itself absent (not a node) and not a reverse class → rule 4.
        GraphSnapshot snapshot = snapshot(List.of(
                artifact("java.class:a.b.Outer$Gen(Map)", "java.class"),
                artifact("java.class:a.b.Outer$Gen(String,Map)", "java.class")), List.of());

        Optional<TraverseWhyNot> whyNot = TraverseWhyNotClassifier.classify(
                query("java.class:a.b.Outer$Gen", TraverseDirection.FORWARD, Set.of()), empty(), snapshot);

        assertThat(whyNot).isPresent();
        assertThat(whyNot.get().code())
                .isNotEqualTo("overloaded_method_id")
                .isEqualTo("no_path_within_bounds");
    }

    @Test
    void rule2AllMethodKindPrefixMatches_stillEmitOverloaded() {
        // Positive control: when ALL ≥2 candidates ARE java.method kind, rule 2 still fires (guards against
        // the kind predicate over-suppressing the real overload case).
        GraphSnapshot snapshot = snapshot(List.of(
                artifact("java.method:a.b.C#create(Map)", "java.method"),
                artifact("java.method:a.b.C#create(String,Map)", "java.method")), List.of());

        Optional<TraverseWhyNot> whyNot = TraverseWhyNotClassifier.classify(
                query("java.method:a.b.C#create", TraverseDirection.FORWARD, Set.of()), empty(), snapshot);

        assertThat(whyNot).isPresent();
        assertThat(whyNot.get().code()).isEqualTo("overloaded_method_id");
    }
}
