package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ConfigPropertyRoles;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 296: end-to-end role demoter through {@link RetrievalService}. Compares the served response
 * to the {@link Bm25SuppressionPolicy} oracle on a fixed candidate set so the guarantee rests on an
 * executable assertion, not code-reading alone.
 */
class RetrievalServiceRoleDemoteTest {

    private static final String GUI_A = "config.property:GUI_SQL_A";
    private static final String GUI_B = "config.property:GUI_SQL_B";
    private static final String RUNTIME = "config.property:db.driver";

    @TempDir
    Path projectRoot;

    private static final String GEN = "gen-296";

    private static final Map<String, List<StructuralAttribute>> PROJECTION = Map.of(
            "config.property", List.of(
                    new StructuralAttribute("config.property", "role", Cardinality.SINGLE, MatchStyle.GLOB,
                            Confidence.HEURISTIC)));

    @Test
    void serviceDefaultsRoleDemoteOn() {
        assertThat(controls().roleDemote()).isTrue();
    }

    @Test
    void roleDemotePipelineMatchesPolicyOracleWhenAnchorCoExists() {
        List<RankedResult> candidates = anchoredMessageBundleCandidates();
        String query = "database driver";
        RetrievalControls on = controls();

        List<RankedResult> expected = new Bm25SuppressionPolicy()
                .apply(candidates, query, on.includeFuzzyMatches(), false, true).results();
        assertThat(indexOf(expected, RUNTIME)).isLessThan(indexOf(expected, GUI_A));
        assertThat(indexOf(expected, RUNTIME)).isLessThan(indexOf(expected, GUI_B));
        assertThat(expected.stream().filter(r -> GUI_A.equals(r.artifactId())).findFirst().orElseThrow()
                .confidence()).isEqualTo(Confidence.HEURISTIC);

        RetrievalService service = serviceFor(new FixedCandidateLucene(candidates));
        AgentNavigationResponse<RankedResult> actual =
                service.searchArtifactsForAgent(query, null, null, on);

        assertThat(actual.data().stream().map(RankedResult::artifactId).toList())
                .isEqualTo(expected.stream().map(RankedResult::artifactId).toList());
    }

    @Test
    void roleDemoteOffMatchesPolicyOracleOnServicePath() {
        List<RankedResult> candidates = anchoredMessageBundleCandidates();
        String query = "database driver";
        RetrievalControls off = controls().withRoleDemote(false);

        List<RankedResult> expected = new Bm25SuppressionPolicy()
                .apply(candidates, query, off.includeFuzzyMatches(), false, false).results();

        RetrievalService service = serviceFor(new FixedCandidateLucene(candidates));
        AgentNavigationResponse<RankedResult> actual =
                service.searchArtifactsForAgent(query, null, null, off);

        assertThat(actual.data().stream().map(RankedResult::artifactId).toList())
                .isEqualTo(expected.stream().map(RankedResult::artifactId).toList());
        assertThat(indexOf(actual.data(), GUI_A)).isLessThan(indexOf(actual.data(), RUNTIME));
    }

    @Test
    void anchorlessNlQueryLeavesPolicyOracleUnchangedByRoleDemote() {
        List<RankedResult> candidates = anchorlessMessageBundleCandidates();
        String query = "database driver configuration";
        Bm25SuppressionPolicy policy = new Bm25SuppressionPolicy();
        List<RankedResult> demoteOn = policy.apply(candidates, query, false, false, true).results();
        List<RankedResult> demoteOff = policy.apply(candidates, query, false, false, false).results();
        assertThat(demoteOn.stream().map(RankedResult::artifactId).toList())
                .containsExactlyElementsOf(demoteOff.stream().map(RankedResult::artifactId).toList());

        RetrievalService service = serviceFor(new FixedCandidateLucene(candidates));
        AgentNavigationResponse<RankedResult> on =
                service.searchArtifactsForAgent(query, null, null, controls());
        AgentNavigationResponse<RankedResult> off =
                service.searchArtifactsForAgent(query, null, null, controls().withRoleDemote(false));

        assertThat(on.data().stream().map(RankedResult::artifactId).toList())
                .containsExactlyElementsOf(off.data().stream().map(RankedResult::artifactId).toList());
    }

    private static int indexOf(List<RankedResult> rows, String artifactId) {
        for (int i = 0; i < rows.size(); i++) {
            if (artifactId.equals(rows.get(i).artifactId())) {
                return i;
            }
        }
        return -1;
    }

    private RetrievalControls controls() {
        return new RetrievalControls(0.0, 20, 32768, 8, 8, 200, true, java.util.Set.of(), java.util.Set.of());
    }

    private RetrievalService serviceFor(LuceneArtifactSearch lucene) {
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, 1, Map.of(), List.of(), List.of(), "2026-07-05T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                manifestStore, projectRoot);
    }

    /** Mirrors {@link Bm25SuppressionPolicyTest#messageBundleSunkAndCappedWhenHigherValueCoMatchExists}. */
    private static List<RankedResult> anchoredMessageBundleCandidates() {
        RankedResult anchor = rankedRow("java.class:com.acme.DatabaseConfig", "DatabaseConfig",
                "com.acme.DatabaseConfig", MatchPhase.EXACT, Confidence.EXACT, null);
        RankedResult runtime = rankedRow(RUNTIME, "db.driver", "db.driver", MatchPhase.BM25, Confidence.INFERRED,
                "runtime-config");
        RankedResult i18nA = rankedRow(GUI_A, "GUI_SQL_A", "GUI_SQL_A", MatchPhase.BM25, Confidence.EXACT,
                ConfigPropertyRoles.MESSAGE_BUNDLE);
        RankedResult i18nB = rankedRow(GUI_B, "GUI_SQL_B", "GUI_SQL_B", MatchPhase.BM25, Confidence.INFERRED,
                ConfigPropertyRoles.MESSAGE_BUNDLE);
        return List.of(i18nA, runtime, i18nB, anchor);
    }

    /** All-BM25 HEURISTIC peers — demoter trigger does not fire (r6 falsification path). */
    private static List<RankedResult> anchorlessMessageBundleCandidates() {
        RankedResult runtime = rankedRow(RUNTIME, "db.driver", "db.driver", MatchPhase.BM25, Confidence.HEURISTIC,
                "runtime-config");
        RankedResult i18n = rankedRow(GUI_A, "GUI_SQL_A", "GUI_SQL_A", MatchPhase.BM25, Confidence.HEURISTIC,
                ConfigPropertyRoles.MESSAGE_BUNDLE);
        return List.of(i18n, runtime);
    }

    private static RankedResult rankedRow(String id, String name, String qualifiedName, MatchPhase phase,
            Confidence confidence, String role) {
        String kind = id.contains(":") ? id.substring(0, id.indexOf(':')) : "config.property";
        RankedResult base = new RankedResult(id, id, name, qualifiedName, phase, 1, 1.0, List.of("searchableText"),
                "fixture", true, "explanation", confidence, List.of(), kind, null, null, null);
        return role == null ? base : base.withRole(role);
    }

    /** Returns a fixed candidate list through the Lucene seam for deterministic service-path tests. */
    private static final class FixedCandidateLucene extends LuceneArtifactSearch {
        private final List<RankedResult> candidates;

        private FixedCandidateLucene(List<RankedResult> candidates) {
            this.candidates = List.copyOf(candidates);
            setStructuralAttributeProjection(PROJECTION);
            index(List.of(minimalArtifact()), GEN);
        }

        @Override
        public synchronized List<RankedResult> searchCandidates(
                String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
            return candidates;
        }

        private static Artifact minimalArtifact() {
            Evidence ev = new Evidence("properties", "stub.properties", null, null, "s", "r", Confidence.EXACT);
            return new Artifact(RUNTIME, "config.property", "core", "db.driver", "db.driver", "summary",
                    "database driver", "stub.properties", Map.of("role", "runtime-config"), "properties", GEN,
                    List.of(ev));
        }
    }
}
