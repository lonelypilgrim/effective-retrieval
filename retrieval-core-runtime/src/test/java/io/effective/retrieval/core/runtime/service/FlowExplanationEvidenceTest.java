package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.FlowDiagnosticCodes;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.artifact;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.link;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.saveManifest;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.saveSnapshotOnly;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.service;
import static org.assertj.core.api.Assertions.assertThat;

class FlowExplanationEvidenceTest {
    @TempDir
    Path projectRoot;

    /**
     * Feature 197 (T009, plan D3) — the SINGLE enumerated re-point: this test pinned the OLD
     * truth-table row-3 rule ("WARN iff the Lucene-side lookup missed, even when the snapshot
     * supplied the artifact"). Under FR-004 rule (a) (snapshot-first; WARN iff BOTH sources miss)
     * a snapshot-present/Lucene-absent step serves the snapshot record with NO
     * {@code flow.missing_artifact_detail} — this is now the NEW-rule pin. The {@code role.unknown}
     * blank-role assertion is PRESERVED. The OLD rule stays executable documentation in the frozen
     * {@code FlowExplanationEngineOracle} (see {@code InversionSemanticsPinTest}).
     */
    @Test
    void usesUnknownRoleAndReportsMissingArtifactDetailWhenLuceneDetailIsAbsent() {
        var entry = artifact("java.class:Entry", "java.class", "Entry", "Entry", "role.entry");
        var target = artifact("java.class:Target", "java.class", "Target", "Target", null);
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(List.of(entry), "generation-1");
        GraphSnapshot snapshot = graphStore.build("generation-1", "generation-1", List.of(entry, target),
                List.of(link(entry.id(), target.id(), "calls")));
        saveSnapshotOnly(projectRoot, graphStore, snapshot);
        saveManifest(projectRoot, manifestStore, "generation-1", 2);

        var result = service(projectRoot, lucene, graphStore, manifestStore).explainFlow(entry.id());

        assertThat(result.steps()).extracting(FlowStep::artifactId).containsExactly(target.id());
        assertThat(result.steps()).extracting(FlowStep::architecturalRole).containsExactly("role.unknown");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(FlowDiagnosticCodes.MISSING_ARTIFACT_DETAIL);
    }
}
