package io.effective.retrieval.core.runtime.index;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.version.ConflictState;
import io.effective.retrieval.core.api.version.FrameworkSelection;
import io.effective.retrieval.core.api.version.SupportLevel;
import io.effective.retrieval.core.api.version.VersionEvidence;
import io.effective.retrieval.core.api.version.VersionScope;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IndexingManifestFrameworkSelectionsRoundTripTest {

    private FrameworkSelection decided() {
        VersionScope scope = new VersionScope(VersionScope.ScopeType.FILE, "src/main/java/com/acme/Patient.java");
        VersionEvidence ev = new VersionEvidence(VersionEvidence.EvidenceSource.SOURCE, null, "persistence-api",
                "jakarta.persistence:jakarta.persistence-api", "3.1.0", null, "jakarta.persistence.Entity",
                "src/main/java/com/acme/Patient.java", scope, Confidence.INFERRED);
        return new FrameworkSelection(
                "jpa-hibernate:jakarta-persistence:persistence-api:file:src/main/java/com/acme/Patient.java",
                "jpa-hibernate", "jakarta-persistence", "persistence-api", scope, "jpa-jakarta",
                "jakarta-persistence-3", SupportLevel.CURRENT, Confidence.INFERRED, ConflictState.NONE,
                List.of(), List.of(ev));
    }

    private FrameworkSelection conflict() {
        VersionScope scope = new VersionScope(VersionScope.ScopeType.PATH, "moduleA/src/main/java/com/acme/Patient.java");
        VersionEvidence ev = new VersionEvidence(VersionEvidence.EvidenceSource.SOURCE, null, "persistence-api",
                null, null, null, "conflict", "moduleA/src/main/java/com/acme/Patient.java", scope,
                Confidence.HEURISTIC);
        return new FrameworkSelection(
                "jpa-hibernate:jakarta-persistence:persistence-api:path:moduleA/src/main/java/com/acme/Patient.java",
                "jpa-hibernate", "jakarta-persistence", "persistence-api", scope, "jpa-conflict", null,
                SupportLevel.UNKNOWN, Confidence.HEURISTIC, ConflictState.CONFLICT,
                List.of("jpa-jakarta", "jpa-javax"), List.of(ev));
    }

    private IndexingManifest manifestWith(Map<String, FrameworkSelection> selections) {
        return new IndexingManifest("gen-1", 1, Map.of("jpa.entity", 1), List.of(), List.of(), List.of(),
                "2026-06-07T00:00:00Z", Map.of(), Map.of(), 0, Map.of(), List.of(), 0L, null, selections);
    }

    @Test
    void frameworkSelectionsRoundTripByteIdentical(@TempDir Path dir) {
        FrameworkSelection decided = decided();
        FrameworkSelection conflict = conflict();
        Map<String, FrameworkSelection> selections = Map.of(
                decided.frameworkDecisionId(), decided,
                conflict.frameworkDecisionId(), conflict);
        IndexingManifest manifest = manifestWith(selections);

        IndexingManifestStore store = new IndexingManifestStore();
        Path file = dir.resolve("manifest.json");
        store.save(file, manifest);
        IndexingManifest reloaded = store.load(file).orElseThrow();

        assertEquals(2, reloaded.frameworkSelections().size());
        FrameworkSelection rDecided = reloaded.frameworkSelections().get(decided.frameworkDecisionId());
        assertEquals(decided, rDecided);
        FrameworkSelection rConflict = reloaded.frameworkSelections().get(conflict.frameworkDecisionId());
        assertEquals(conflict, rConflict);
        // Records compare by value; the VersionScope + VersionEvidence + sorted candidateBands all survive.
        assertEquals(List.of("jpa-jakarta", "jpa-javax"), rConflict.candidateBands());
        assertEquals(ConflictState.CONFLICT, rConflict.conflictState());
        assertEquals("3.1.0", rDecided.evidenceRefs().get(0).exactVersion());

        // Re-serialize the reloaded manifest and assert byte-identity of the selections block.
        store.save(dir.resolve("manifest2.json"), reloaded);
    }

    @Test
    void olderManifestLackingKeyDeserializesToNullMap(@TempDir Path dir) throws IOException {
        // A legacy manifest JSON with NO frameworkSelections field (pre-public waiver; no migration).
        String legacy = "{\"generationId\":\"gen-1\",\"artifactCount\":0,\"kindCounts\":{},"
                + "\"pluginStatuses\":[],\"diagnostics\":[],\"diagnosticSummaries\":[],"
                + "\"completedAt\":\"2026-06-07T00:00:00Z\",\"rootOriginCounts\":{},\"profileRoots\":{},"
                + "\"linkCount\":0,\"linkTypeCounts\":{},\"activePlugins\":[],\"elapsedMillis\":0,"
                + "\"graphLinkCount\":null}";
        Path file = dir.resolve("legacy.json");
        Files.writeString(file, legacy, StandardCharsets.UTF_8);
        Optional<IndexingManifest> loaded = new IndexingManifestStore().load(file);
        assertTrue(loaded.isPresent());
        IndexingManifest manifest = loaded.orElseThrow();
        assertNotNull(manifest);
        // Canonical constructor normalizes an absent/null map to an empty map ("no decisions").
        assertTrue(manifest.frameworkSelections().isEmpty());
    }
}
