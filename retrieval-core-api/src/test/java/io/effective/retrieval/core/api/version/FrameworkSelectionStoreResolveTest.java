package io.effective.retrieval.core.api.version;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.List;
import org.junit.jupiter.api.Test;

class FrameworkSelectionStoreResolveTest {

    private static final String CONFLICT_SENTINEL = "jpa-conflict";

    private VersionScope fileScope(String relpath) {
        return new VersionScope(VersionScope.ScopeType.FILE, relpath);
    }

    private FrameworkSelection band(String decisionId, String relpath, String bandValue, Confidence confidence) {
        VersionScope scope = fileScope(relpath);
        VersionEvidence ev = new VersionEvidence(VersionEvidence.EvidenceSource.SOURCE, null, "persistence-api",
                null, null, null, bandValue, relpath, scope, confidence);
        return new FrameworkSelection(decisionId, "jpa-hibernate", "jakarta-persistence", "persistence-api",
                scope, bandValue, null, SupportLevel.CURRENT, confidence, ConflictState.NONE, List.of(),
                List.of(ev));
    }

    @Test
    void firstWriteInstalls() {
        FrameworkSelectionStore store = FrameworkSelectionStore.empty();
        WriteResult result = store.resolve("k1", band("k1", "A.java", "jpa-jakarta", Confidence.INFERRED),
                CONFLICT_SENTINEL, Confidence.HEURISTIC);
        assertEquals(WriteOutcome.INSTALLED, result.outcome());
        assertEquals("jpa-jakarta", result.current().versionBand());
        assertEquals(ConflictState.NONE, result.current().conflictState());
    }

    @Test
    void sameBandWriteIsIdempotent() {
        FrameworkSelectionStore store = FrameworkSelectionStore.empty();
        store.resolve("k1", band("k1", "A.java", "jpa-jakarta", Confidence.INFERRED),
                CONFLICT_SENTINEL, Confidence.HEURISTIC);
        WriteResult result = store.resolve("k1", band("k1", "A.java", "jpa-jakarta", Confidence.INFERRED),
                CONFLICT_SENTINEL, Confidence.HEURISTIC);
        assertEquals(WriteOutcome.IDEMPOTENT, result.outcome());
        assertEquals("jpa-jakarta", result.current().versionBand());
        assertEquals(ConflictState.NONE, result.current().conflictState());
        assertEquals(List.of(), result.current().candidateBands());
    }

    @Test
    void differentBandWritePromotesToConflictWithCallerSentinel() {
        FrameworkSelectionStore store = FrameworkSelectionStore.empty();
        store.resolve("k1", band("k1", "A.java", "jpa-jakarta", Confidence.INFERRED),
                CONFLICT_SENTINEL, Confidence.HEURISTIC);
        WriteResult result = store.resolve("k1", band("k1", "A.java", "jpa-javax", Confidence.INFERRED),
                CONFLICT_SENTINEL, Confidence.HEURISTIC);
        assertEquals(WriteOutcome.AMBIGUOUS, result.outcome());
        FrameworkSelection current = result.current();
        assertEquals(CONFLICT_SENTINEL, current.versionBand());
        assertEquals(ConflictState.CONFLICT, current.conflictState());
        assertEquals(Confidence.HEURISTIC, current.confidence());
        // candidateBands = SORTED union of both bands.
        assertEquals(List.of("jpa-jakarta", "jpa-javax"), current.candidateBands());
    }

    @Test
    void commutativeForConflict() {
        FrameworkSelectionStore a = FrameworkSelectionStore.empty();
        a.resolve("k", band("k", "A.java", "jpa-jakarta", Confidence.INFERRED), CONFLICT_SENTINEL,
                Confidence.HEURISTIC);
        a.resolve("k", band("k", "A.java", "jpa-javax", Confidence.INFERRED), CONFLICT_SENTINEL,
                Confidence.HEURISTIC);

        FrameworkSelectionStore b = FrameworkSelectionStore.empty();
        b.resolve("k", band("k", "A.java", "jpa-javax", Confidence.INFERRED), CONFLICT_SENTINEL,
                Confidence.HEURISTIC);
        b.resolve("k", band("k", "A.java", "jpa-jakarta", Confidence.INFERRED), CONFLICT_SENTINEL,
                Confidence.HEURISTIC);

        FrameworkSelection fromA = a.get("k").orElseThrow();
        FrameworkSelection fromB = b.get("k").orElseThrow();
        assertEquals(fromA.versionBand(), fromB.versionBand());
        assertEquals(fromA.conflictState(), fromB.conflictState());
        assertEquals(fromA.candidateBands(), fromB.candidateBands());
        assertEquals(List.of("jpa-jakarta", "jpa-javax"), fromA.candidateBands());
    }

    @Test
    void commutativeForIdempotent() {
        FrameworkSelectionStore a = FrameworkSelectionStore.empty();
        a.resolve("k", band("k", "A.java", "jpa-jakarta", Confidence.INFERRED), CONFLICT_SENTINEL,
                Confidence.HEURISTIC);
        a.resolve("k", band("k", "A.java", "jpa-jakarta", Confidence.INFERRED), CONFLICT_SENTINEL,
                Confidence.HEURISTIC);

        FrameworkSelectionStore b = FrameworkSelectionStore.empty();
        b.resolve("k", band("k", "A.java", "jpa-jakarta", Confidence.INFERRED), CONFLICT_SENTINEL,
                Confidence.HEURISTIC);

        assertEquals(a.get("k").orElseThrow().versionBand(), b.get("k").orElseThrow().versionBand());
        assertEquals(a.get("k").orElseThrow().conflictState(), b.get("k").orElseThrow().conflictState());
    }

    @Test
    void thirdDistinctBandKeepsConflictAndExtendsSortedUnion() {
        FrameworkSelectionStore store = FrameworkSelectionStore.empty();
        store.resolve("k", band("k", "A.java", "jpa-javax", Confidence.INFERRED), CONFLICT_SENTINEL,
                Confidence.HEURISTIC);
        store.resolve("k", band("k", "A.java", "jpa-jakarta", Confidence.INFERRED), CONFLICT_SENTINEL,
                Confidence.HEURISTIC);
        WriteResult third = store.resolve("k", band("k", "A.java", "jpa-aaa", Confidence.INFERRED),
                CONFLICT_SENTINEL, Confidence.HEURISTIC);
        assertEquals(WriteOutcome.AMBIGUOUS, third.outcome());
        assertEquals(List.of("jpa-aaa", "jpa-jakarta", "jpa-javax"), third.current().candidateBands());
        assertTrue(third.current().candidateBands().size() >= 2);
    }

    @Test
    void sameBandWriteAfterConflictStaysConflict() {
        FrameworkSelectionStore store = FrameworkSelectionStore.empty();
        store.resolve("k", band("k", "A.java", "jpa-javax", Confidence.INFERRED), CONFLICT_SENTINEL,
                Confidence.HEURISTIC);
        store.resolve("k", band("k", "A.java", "jpa-jakarta", Confidence.INFERRED), CONFLICT_SENTINEL,
                Confidence.HEURISTIC);
        WriteResult repeat = store.resolve("k", band("k", "A.java", "jpa-javax", Confidence.INFERRED),
                CONFLICT_SENTINEL, Confidence.HEURISTIC);
        assertEquals(WriteOutcome.IDEMPOTENT, repeat.outcome());
        assertEquals(ConflictState.CONFLICT, repeat.current().conflictState());
        assertEquals(List.of("jpa-jakarta", "jpa-javax"), repeat.current().candidateBands());
    }
}
