package io.effective.retrieval.core.api.version;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class FrameworkSelectionTest {

    private VersionScope fileScope() {
        return new VersionScope(VersionScope.ScopeType.FILE, "src/main/java/A.java");
    }

    private VersionEvidence evidence(String marker) {
        return new VersionEvidence(VersionEvidence.EvidenceSource.SOURCE, null, "persistence-api",
                null, null, null, marker, "src/main/java/A.java", fileScope(), Confidence.INFERRED);
    }

    private FrameworkSelection decided(String band, ConflictState state, List<String> candidateBands) {
        return new FrameworkSelection("p:f:a:file:src/main/java/A.java", "p", "f", "a", fileScope(),
                band, "dialect-1", SupportLevel.CURRENT, Confidence.INFERRED, state, candidateBands,
                List.of(evidence("m")));
    }

    @Test
    void mergedEvidenceCapIsEight() {
        assertEquals(8, FrameworkSelection.MERGED_EVIDENCE_CAP);
    }

    @Test
    void nonConflictSelectionHasEmptyCandidateBands() {
        FrameworkSelection selection = decided("jpa-jakarta", ConflictState.NONE, List.of());
        assertEquals("jpa-jakarta", selection.versionBand());
        assertEquals(List.of(), selection.candidateBands());
    }

    @Test
    void conflictSelectionRequiresAtLeastTwoSortedCandidateBands() {
        FrameworkSelection selection = decided("jpa-conflict", ConflictState.CONFLICT,
                List.of("jpa-javax", "jpa-jakarta"));
        // candidateBands stored SORTED regardless of input order.
        assertEquals(List.of("jpa-jakarta", "jpa-javax"), selection.candidateBands());
        assertEquals(ConflictState.CONFLICT, selection.conflictState());
    }

    @Test
    void conflictWithFewerThanTwoCandidateBandsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> decided("jpa-conflict", ConflictState.CONFLICT, List.of("jpa-jakarta")));
        assertThrows(IllegalArgumentException.class,
                () -> decided("jpa-conflict", ConflictState.CONFLICT, List.of()));
    }

    @Test
    void noneStateWithTwoCandidateBandsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> decided("jpa-jakarta", ConflictState.NONE, List.of("jpa-jakarta", "jpa-javax")));
    }

    @Test
    void blankVersionBandRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> decided("  ", ConflictState.NONE, List.of()));
    }

    @Test
    void evidenceRefsCappedAtMergedEvidenceCap() {
        List<VersionEvidence> twelve = IntStream.range(0, 12)
                .mapToObj(i -> evidence("m" + i))
                .toList();
        FrameworkSelection selection = new FrameworkSelection("p:f:a:file:src/main/java/A.java", "p", "f", "a",
                fileScope(), "jpa-jakarta", "dialect-1", SupportLevel.CURRENT, Confidence.INFERRED,
                ConflictState.NONE, List.of(), twelve);
        assertEquals(8, selection.evidenceRefs().size());
        assertEquals("m0", selection.evidenceRefs().get(0).marker());
        assertEquals("m7", selection.evidenceRefs().get(7).marker());
    }

    @Test
    void compactProjectionExposesExactlyThreeFields() {
        FrameworkSelection selection = decided("jpa-jakarta", ConflictState.NONE, List.of());
        Map<String, Object> compact = selection.compactProjection();
        assertEquals(3, compact.size());
        assertEquals("jpa-jakarta", compact.get("versionBand"));
        assertEquals("INFERRED", compact.get("versionConfidence"));
        assertEquals("p:f:a:file:src/main/java/A.java", compact.get("frameworkDecisionId"));
    }

    @Test
    void candidateBandsListIsUnmodifiable() {
        FrameworkSelection selection = decided("jpa-conflict", ConflictState.CONFLICT,
                List.of("jpa-jakarta", "jpa-javax"));
        assertThrows(UnsupportedOperationException.class, () -> selection.candidateBands().add("x"));
    }

    @Test
    void versionConfidenceProjectionUsesConfidenceName() {
        FrameworkSelection selection = new FrameworkSelection("p:f:a:file:src/main/java/A.java", "p", "f", "a",
                fileScope(), "jpa-javax", "dialect-2", SupportLevel.MAINTENANCE, Confidence.EXACT,
                ConflictState.NONE, List.of(), List.of(evidence("m")));
        assertEquals("EXACT", selection.compactProjection().get("versionConfidence"));
        assertTrue(selection.compactProjection().containsKey("frameworkDecisionId"));
    }
}
