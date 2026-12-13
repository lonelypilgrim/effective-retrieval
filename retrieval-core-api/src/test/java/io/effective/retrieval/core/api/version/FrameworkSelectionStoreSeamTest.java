package io.effective.retrieval.core.api.version;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class FrameworkSelectionStoreSeamTest {

    private VersionScope scope(VersionScope.ScopeType type, String key) {
        return new VersionScope(type, key);
    }

    private FrameworkSelection at(VersionScope.ScopeType type, String key, String band) {
        VersionScope sc = scope(type, key);
        String id = FrameworkDecisionId.of("jpa-hibernate", "jakarta-persistence", "persistence-api", type, key);
        VersionEvidence ev = new VersionEvidence(VersionEvidence.EvidenceSource.SOURCE, null, "persistence-api",
                null, null, null, band, type == VersionScope.ScopeType.PROJECT ? "pom.xml" : key, sc,
                Confidence.INFERRED);
        return new FrameworkSelection(id, "jpa-hibernate", "jakarta-persistence", "persistence-api", sc, band,
                null, SupportLevel.CURRENT, Confidence.INFERRED, ConflictState.NONE, List.of(), List.of(ev));
    }

    private FrameworkSelection conflictAt(String pathKey, List<String> bands) {
        VersionScope sc = scope(VersionScope.ScopeType.PATH, pathKey);
        String id = FrameworkDecisionId.of("jpa-hibernate", "jakarta-persistence", "persistence-api",
                VersionScope.ScopeType.PATH, pathKey);
        VersionEvidence ev = new VersionEvidence(VersionEvidence.EvidenceSource.SOURCE, null, "persistence-api",
                null, null, null, "conflict", pathKey, sc, Confidence.HEURISTIC);
        return new FrameworkSelection(id, "jpa-hibernate", "jakarta-persistence", "persistence-api", sc,
                "jpa-conflict", null, SupportLevel.UNKNOWN, Confidence.HEURISTIC, ConflictState.CONFLICT,
                bands, List.of(ev));
    }

    @Test
    void emptyStoreHasNoDecisions() {
        FrameworkSelectionStore store = FrameworkSelectionStore.empty();
        assertTrue(store.snapshot().isEmpty());
        assertTrue(store.get("anything").isEmpty());
    }

    @Test
    void registerConflictIsIdempotentById() {
        FrameworkSelectionStore store = FrameworkSelectionStore.empty();
        FrameworkSelection conflict = conflictAt("src/main/java", List.of("jpa-jakarta", "jpa-javax"));
        FrameworkSelection first = store.registerConflict(conflict.frameworkDecisionId(), conflict);
        FrameworkSelection second = store.registerConflict(conflict.frameworkDecisionId(),
                conflictAt("src/main/java", List.of("jpa-jakarta", "jpa-javax")));
        assertSame(first, second);
        assertEquals(1, store.snapshot().size());
    }

    @Test
    void snapshotReturnsSortedKeyDeterministicCopy() {
        FrameworkSelectionStore store = FrameworkSelectionStore.empty();
        store.resolve("z-key", at(VersionScope.ScopeType.FILE, "z/A.java", "jpa-jakarta"), "jpa-conflict",
                Confidence.HEURISTIC);
        store.resolve("a-key", at(VersionScope.ScopeType.FILE, "a/B.java", "jpa-javax"), "jpa-conflict",
                Confidence.HEURISTIC);
        store.resolve("m-key", at(VersionScope.ScopeType.FILE, "m/C.java", "jpa-jakarta"), "jpa-conflict",
                Confidence.HEURISTIC);
        Map<String, FrameworkSelection> snapshot = store.snapshot();
        assertEquals(List.of("a-key", "m-key", "z-key"), List.copyOf(snapshot.keySet()));
        // Snapshot is a copy: mutating it does not corrupt the store.
        assertThrows(UnsupportedOperationException.class, () -> snapshot.put("x", null));
    }

    @Test
    void mostSpecificPicksFileOverPathOverSourceRootOverProject() {
        FrameworkSelectionStore store = FrameworkSelectionStore.empty();
        // Manually seed every scope tier for the same axis.
        FrameworkSelection project = at(VersionScope.ScopeType.PROJECT, ".", "jpa-javax");
        FrameworkSelection sourceRoot = at(VersionScope.ScopeType.SOURCE_ROOT, "java.source", "jpa-javax");
        FrameworkSelection path = at(VersionScope.ScopeType.PATH, "src/main/java", "jpa-jakarta");
        FrameworkSelection file = at(VersionScope.ScopeType.FILE, "src/main/java/com/acme/Patient.java",
                "jpa-jakarta");
        store.registerConflict(project.frameworkDecisionId(), project);
        store.registerConflict(sourceRoot.frameworkDecisionId(), sourceRoot);
        store.registerConflict(path.frameworkDecisionId(), path);
        store.registerConflict(file.frameworkDecisionId(), file);

        List<VersionScope> candidates = List.of(
                scope(VersionScope.ScopeType.FILE, "src/main/java/com/acme/Patient.java"),
                scope(VersionScope.ScopeType.PATH, "src/main/java"),
                scope(VersionScope.ScopeType.SOURCE_ROOT, "java.source"),
                scope(VersionScope.ScopeType.PROJECT, "."));
        Optional<FrameworkSelection> resolved = store.mostSpecific("jpa-hibernate", "jakarta-persistence",
                "persistence-api", candidates);
        assertTrue(resolved.isPresent());
        assertEquals(file.frameworkDecisionId(), resolved.orElseThrow().frameworkDecisionId());
    }

    @Test
    void mostSpecificFallsBackToBroaderScopeWhenNarrowerAbsent() {
        FrameworkSelectionStore store = FrameworkSelectionStore.empty();
        FrameworkSelection project = at(VersionScope.ScopeType.PROJECT, ".", "jpa-javax");
        store.registerConflict(project.frameworkDecisionId(), project);
        List<VersionScope> candidates = List.of(
                scope(VersionScope.ScopeType.FILE, "src/main/java/com/acme/Patient.java"),
                scope(VersionScope.ScopeType.PROJECT, "."));
        Optional<FrameworkSelection> resolved = store.mostSpecific("jpa-hibernate", "jakarta-persistence",
                "persistence-api", candidates);
        assertTrue(resolved.isPresent());
        assertEquals(project.frameworkDecisionId(), resolved.orElseThrow().frameworkDecisionId());
    }

    @Test
    void mostSpecificEmptyWhenNoCandidateSeeded() {
        FrameworkSelectionStore store = FrameworkSelectionStore.empty();
        List<VersionScope> candidates = List.of(
                scope(VersionScope.ScopeType.FILE, "src/main/java/com/acme/Patient.java"));
        assertFalse(store.mostSpecific("jpa-hibernate", "jakarta-persistence", "persistence-api", candidates)
                .isPresent());
    }
}
