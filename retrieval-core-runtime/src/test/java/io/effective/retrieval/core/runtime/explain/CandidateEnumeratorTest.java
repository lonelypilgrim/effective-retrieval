package io.effective.retrieval.core.runtime.explain;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 254 (T003) — pins the SINGLE shared match key + FR-004 order for {@link CandidateEnumerator}:
 * full {@code kind:}-prefixed id, truncate at first {@code (}, string-equal the full bare request id;
 * ascending Unicode code-point order; inner-class {@code $}/{@code #} verbatim (no {@code .}/{@code #}
 * split); verbatim prefix (no normalization); zero matches → empty list.
 */
class CandidateEnumeratorTest {

    private static Artifact method(String id) {
        return new Artifact(id, "java.method", "m", id, id, "s", "s", "src/x.java", Map.of(), "p", "gen",
                List.of(new Evidence("p", "src/x.java", 1, 1, "", "f", Confidence.EXACT)));
    }

    private static GraphSnapshot snapshot(Artifact... artifacts) {
        return new GraphSnapshotStore().build("gen", "gen", List.of(artifacts), List.of());
    }

    @Test
    void bareFullIdMatchesOverloadsTruncatedAtFirstParen() {
        GraphSnapshot snapshot = snapshot(
                method("java.method:a.b.C#create(Map)"),
                method("java.method:a.b.C#create(String,Map)"),
                method("java.method:a.b.C#update(Map)"));

        // Bare full id (no '('); candidates are nodes whose id truncated at first '(' equals it.
        List<String> candidates = CandidateEnumerator.candidates(snapshot, "java.method:a.b.C#create");

        assertThat(candidates).containsExactly(
                "java.method:a.b.C#create(Map)",
                "java.method:a.b.C#create(String,Map)");
    }

    @Test
    void resultIsSortedAscendingUnicodeCodePointOfFullId() {
        // Insertion order is deliberately reversed vs. the expected ascending order.
        GraphSnapshot snapshot = snapshot(
                method("java.method:a.b.C#create(String,Map)"),
                method("java.method:a.b.C#create(Object)"),
                method("java.method:a.b.C#create(Map)"));

        List<String> candidates = CandidateEnumerator.candidates(snapshot, "java.method:a.b.C#create");

        // '(' = 0x28; 'M' 0x4D < 'O' 0x4F < 'S' 0x53 — ascending by full id string.
        assertThat(candidates).containsExactly(
                "java.method:a.b.C#create(Map)",
                "java.method:a.b.C#create(Object)",
                "java.method:a.b.C#create(String,Map)");
    }

    @Test
    void matchKeyComparesFullIdInclKindPrefixVerbatim_prefixedRequestMatches() {
        GraphSnapshot snapshot = snapshot(
                method("java.method:a.b.C#create(Map)"),
                method("java.method:a.b.C#create(String,Map)"));

        // Request id WITH the kind: prefix matches prefixed snapshot ids.
        assertThat(CandidateEnumerator.candidates(snapshot, "java.method:a.b.C#create"))
                .containsExactly(
                        "java.method:a.b.C#create(Map)",
                        "java.method:a.b.C#create(String,Map)");
    }

    @Test
    void matchKeyComparesFullIdVerbatim_bareTailWithoutKindPrefixMatchesNothing() {
        GraphSnapshot snapshot = snapshot(
                method("java.method:a.b.C#create(Map)"),
                method("java.method:a.b.C#create(String,Map)"));

        // A bare tail without the kind: prefix is compared verbatim → matches NOTHING (no normalization).
        assertThat(CandidateEnumerator.candidates(snapshot, "a.b.C#create")).isEmpty();
    }

    @Test
    void zeroMatchesReturnsEmptyList() {
        GraphSnapshot snapshot = snapshot(method("java.method:a.b.C#create(Map)"));

        assertThat(CandidateEnumerator.candidates(snapshot, "java.method:x.y.Z#missing")).isEmpty();
    }

    @Test
    void innerClassDollarHashEdge_decoyExcludedByVerbatimMatchKey() {
        // TQ-006g: inner-class id with a decoy whose class differs only by a trailing digit.
        GraphSnapshot snapshot = snapshot(
                method("java.method:a.b.C$Inner#create(Map)"),
                method("java.method:a.b.C$Inner#create(String,Map)"),
                method("java.method:a.b.C$Inner2#create(Map)")); // decoy: C$Inner2 != C$Inner

        List<String> candidates = CandidateEnumerator.candidates(
                snapshot, "java.method:a.b.C$Inner#create");

        // Verbatim '$'/'#' match key → decoy C$Inner2 excluded; a naive '.'/'#' split would mis-handle it.
        assertThat(candidates).containsExactly(
                "java.method:a.b.C$Inner#create(Map)",
                "java.method:a.b.C$Inner#create(String,Map)");
    }
}
