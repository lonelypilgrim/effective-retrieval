package io.effective.retrieval.core.api.output;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 130 (T007/T010): the compact {@link EvidenceSummary} projection — exact {@code count},
 * {@code bestConfidence}, and {@code primary{path,startLine,endLine,reason}}; null/empty input yields
 * {@code null} (the whole {@code evidence} key is then omitted); {@code primary} is the
 * highest-confidence evidence with null sub-fields dropped.
 */
class EvidenceSummaryTest {

    private static Evidence ev(String path, Integer start, Integer end, String reason, Confidence c) {
        return new Evidence("plugin", path, start, end, null, reason, c);
    }

    @Test
    void nullAndEmptyYieldNullSummary() {
        assertThat(EvidenceSummary.of(null)).isNull();
        assertThat(EvidenceSummary.of(List.of())).isNull();
        assertThat(EvidenceSummary.bestConfidence(List.of())).isNull();
    }

    @Test
    void singleEvidenceProjectsCountAndPrimary() {
        Map<String, Object> s = EvidenceSummary.of(List.of(
                ev("Foo.java", 10, 20, "declares method", Confidence.EXACT)));

        assertThat(s).containsEntry("count", 1).containsEntry("bestConfidence", "EXACT");
        @SuppressWarnings("unchecked")
        Map<String, Object> primary = (Map<String, Object>) s.get("primary");
        assertThat(primary).containsExactly(
                Map.entry("path", "Foo.java"),
                Map.entry("startLine", 10),
                Map.entry("endLine", 20),
                Map.entry("reason", "declares method"));
    }

    @Test
    void primaryIsHighestConfidenceNotFirst() {
        Map<String, Object> s = EvidenceSummary.of(List.of(
                ev("Low.java", 1, 1, "heuristic", Confidence.HEURISTIC),
                ev("Best.java", 5, 9, "exact", Confidence.EXACT),
                ev("Mid.java", 2, 2, "inferred", Confidence.INFERRED)));

        assertThat(s).containsEntry("count", 3).containsEntry("bestConfidence", "EXACT");
        @SuppressWarnings("unchecked")
        Map<String, Object> primary = (Map<String, Object>) s.get("primary");
        assertThat(primary).containsEntry("path", "Best.java");
        assertThat(EvidenceSummary.bestConfidence(List.of(
                ev("Low.java", 1, 1, "h", Confidence.HEURISTIC),
                ev("Best.java", 5, 9, "e", Confidence.EXACT)))).isEqualTo(Confidence.EXACT);
    }

    @Test
    void primaryOmitsNullLineSubFields() {
        Map<String, Object> s = EvidenceSummary.of(List.of(
                ev("File.java", null, null, "file-only", Confidence.INFERRED)));

        @SuppressWarnings("unchecked")
        Map<String, Object> primary = (Map<String, Object>) s.get("primary");
        assertThat(primary).containsExactly(
                Map.entry("path", "File.java"),
                Map.entry("reason", "file-only"));
        assertThat(primary).doesNotContainKeys("startLine", "endLine");
    }

    // ---- T038 post-impl remediation: fullList, all-null-optional primary, tie-break determinism ----

    @Test
    void fullListNullAndEmptyYieldNull() {
        assertThat(EvidenceSummary.fullList(null)).isNull();
        assertThat(EvidenceSummary.fullList(List.of())).isNull();
    }

    @Test
    void fullListSerializesEveryEntryWithAllPresentFieldsAndOmitsNullSubFields() {
        // Entry 0: every optional present (sourcePath/lines/snippet/confidence) → full Map.
        // Entry 1: only the required producer/reason/confidence present + a sourcePath but NO
        // lines and NO snippet → those null sub-fields are absent (Rule 1 will drop them).
        Evidence full = new Evidence("plugin-a", "Full.java", 3, 9, "int x = call();",
                "declares method", Confidence.EXACT);
        Evidence sparse = new Evidence("plugin-b", "Sparse.java", null, null, null,
                "name-only match", Confidence.HEURISTIC);

        List<Map<String, Object>> out = EvidenceSummary.fullList(List.of(full, sparse));

        assertThat(out).hasSize(2);
        // First entry carries ALL fields, exact values, in declared order (snippet is trimmed by
        // the Evidence record's normalization).
        assertThat(out.get(0)).containsExactly(
                Map.entry("producer", "plugin-a"),
                Map.entry("sourcePath", "Full.java"),
                Map.entry("lineStart", 3),
                Map.entry("lineEnd", 9),
                Map.entry("snippet", "int x = call();"),  // snippet stored verbatim (record does not trim)
                Map.entry("reason", "declares method"),
                Map.entry("confidence", "EXACT"));
        // Second entry OMITS lineStart/lineEnd/snippet (null) — only present fields survive.
        assertThat(out.get(1)).containsExactly(
                Map.entry("producer", "plugin-b"),
                Map.entry("sourcePath", "Sparse.java"),
                Map.entry("reason", "name-only match"),
                Map.entry("confidence", "HEURISTIC"));
        assertThat(out.get(1)).doesNotContainKeys("lineStart", "lineEnd", "snippet");
    }

    @Test
    void primaryOfSourcePathlessEvidenceIsReasonOnlyWithNoPathKey() {
        // sourcePath/lineStart/lineEnd/snippet all null (the minimal allowed Evidence shape) →
        // primary collapses to just {reason}, with NO path key.
        Map<String, Object> s = EvidenceSummary.of(List.of(
                ev(null, null, null, "no-locator evidence", Confidence.INFERRED)));

        assertThat(s).containsEntry("count", 1).containsEntry("bestConfidence", "INFERRED");
        @SuppressWarnings("unchecked")
        Map<String, Object> primary = (Map<String, Object>) s.get("primary");
        assertThat(primary).containsExactly(Map.entry("reason", "no-locator evidence"));
        assertThat(primary).doesNotContainKeys("path", "startLine", "endLine");
    }

    @Test
    void tieBreakKeepsFirstOfEqualConfidence() {
        // Two EXACT (equal weight) evidences: the FIRST in list order wins primary (the producer's
        // declared precedence; the loop uses strict > so it never displaces an equal-weight leader).
        Map<String, Object> s = EvidenceSummary.of(List.of(
                ev("First.java", 1, 2, "first exact", Confidence.EXACT),
                ev("Second.java", 3, 4, "second exact", Confidence.EXACT)));

        assertThat(s).containsEntry("count", 2).containsEntry("bestConfidence", "EXACT");
        @SuppressWarnings("unchecked")
        Map<String, Object> primary = (Map<String, Object>) s.get("primary");
        assertThat(primary).containsEntry("path", "First.java").containsEntry("reason", "first exact");
    }
}
