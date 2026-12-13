package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchContentTokens;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 144 (T012/T016/T017/T018): service-level structured-content matching over a real Lucene
 * index — US1 (Liquibase changeset created-table content), US2 (generic non-Liquibase kind), US3
 * (precision negatives + the FR-011 mixed CONTENT+BM25 advisory honesty). Generic {@code com.acme.*} /
 * fixture data; no plugin dependency.
 */
class ContentMatchSearchTest {

    @TempDir
    Path projectRoot;

    /** Changeset that CREATES a table → publishes it as a content token (the 144 producer contract). */
    private static Artifact changesetCreating(String id, String createdTable, String searchableText) {
        return new Artifact(id, "liquibase.changeset", "module", id.substring(id.lastIndexOf(':') + 1),
                id.substring(id.indexOf(':') + 1), "summary", searchableText, "src/db/" + createdTable + ".xml",
                Map.of(SearchContentTokens.FIELD, List.of(createdTable)), "liquibase", "gen-1",
                List.of(new Evidence("liquibase", "src/db/x.xml", 1, 1, "", "fixture", Confidence.EXACT)));
    }

    /** Changeset that only REFERENCES a table (no create) → no content token; BM25 path only. */
    private static Artifact changesetReferencing(String id, String searchableText) {
        return new Artifact(id, "liquibase.changeset", "module", id.substring(id.lastIndexOf(':') + 1),
                id.substring(id.indexOf(':') + 1), "summary", searchableText, "src/db/ref.xml",
                Map.of(), "liquibase", "gen-1",
                List.of(new Evidence("liquibase", "src/db/ref.xml", 1, 1, "", "fixture", Confidence.EXACT)));
    }

    private RetrievalService indexed(List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "gen-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("gen-1", "gen-1", artifacts, List.of()));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest("gen-1", artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-05-27T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(),
                graphStore, manifestStore, projectRoot);
    }

    // ── US1: created-table content returns a deterministic band ──────────────────

    @Test
    void createdTableContentReturnsDeterministicBandWithoutFalsePositiveAdvisory() {
        RetrievalService service = indexed(List.of(
                changesetCreating("liquibase.changeset:db::adam:add-gp", "global_property",
                        "adam add column datatype migration")));

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("global_property", "liquibase.changeset", null, null);

        assertThat(response.data()).hasSize(1);
        RankedResult row = response.data().getFirst();
        assertThat(row.artifactId()).isEqualTo("liquibase.changeset:db::adam:add-gp");
        assertThat(row.matchPhase()).isEqualTo(MatchPhase.CONTENT);                 // SC-001
        assertThat(row.confidence()).isEqualTo(Confidence.EXACT);                   // FR-013 (reused, not capped)
        assertThat(row.matchedFields()).containsExactly("contentToken");            // FR-002 evidence basis
        assertThat(response.diagnostics()).doesNotContain("retrieval.bm25_false_positive_risk");
    }

    @Test
    void changesetThatOnlyReferencesTheTableIsNotPromotedToContentBand() {
        RetrievalService service = indexed(List.of(
                changesetReferencing("liquibase.changeset:db::beth:comment",
                        "comment mentions global_property only")));

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("global_property", "liquibase.changeset", null, null);

        // US1 AC#4: a reference (no create) never content-matches; it stays a BM25 (HEURISTIC) row.
        assertThat(response.data()).noneMatch(r -> r.matchPhase() == MatchPhase.CONTENT);
    }

    // ── US3: precision negatives + mixed-set advisory honesty (FR-011) ───────────

    @Test
    void substringTokenIsNotPromotedToContentBand() {
        RetrievalService service = indexed(List.of(
                changesetCreating("liquibase.changeset:db::carl:cc", "concept_class",
                        "carl add concept_class table")));

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("concept", "liquibase.changeset", null, null);

        assertThat(response.data()).noneMatch(r -> r.matchPhase() == MatchPhase.CONTENT);  // SC-002
    }

    @Test
    void mixedContentAndBm25StillWarnsAndCapsTheBm25Subset() {
        RetrievalService service = indexed(List.of(
                changesetCreating("liquibase.changeset:db::adam:add-gp", "global_property",
                        "adam add column"),
                changesetReferencing("liquibase.changeset:db::beth:comment",
                        "references global_property in a migration comment")));

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("global_property", "liquibase.changeset", null, null);

        RankedResult created = response.data().stream()
                .filter(r -> r.artifactId().endsWith("add-gp")).findFirst().orElseThrow();
        RankedResult referenced = response.data().stream()
                .filter(r -> r.artifactId().endsWith("comment")).findFirst().orElseThrow();

        assertThat(created.matchPhase()).isEqualTo(MatchPhase.CONTENT);
        assertThat(created.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(referenced.matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(referenced.confidence()).isEqualTo(Confidence.HEURISTIC);          // capped (no identity anchor)
        // FR-011: the deterministic CONTENT row does NOT strip the BM25 honesty signal from the set.
        assertThat(response.diagnostics()).contains("retrieval.bm25_false_positive_risk");
        // CONTENT outranks the BM25 lexical row.
        assertThat(response.data().indexOf(created)).isLessThan(response.data().indexOf(referenced));
    }

    @Test
    void contentOnlySetEmitsNoFalsePositiveAdvisory() {
        RetrievalService service = indexed(List.of(
                changesetCreating("liquibase.changeset:db::adam:add-gp", "global_property", "adam add"),
                changesetCreating("liquibase.changeset:db::beth:also-gp", "global_property", "beth add")));

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("global_property", "liquibase.changeset", null, null);

        assertThat(response.data()).allMatch(r -> r.matchPhase() == MatchPhase.CONTENT);
        assertThat(response.diagnostics()).doesNotContain("retrieval.bm25_false_positive_risk");
        assertThat(response.diagnostics()).doesNotContain("retrieval.bm25_suppressed");
    }

    // ── FR-008: pagination / cursor determinism with CONTENT rows present ────────

    @Test
    void contentResultsPaginateDeterministicallyAndCursorReplayAdvances() {
        RetrievalService service = indexed(List.of(
                changesetCreating("liquibase.changeset:db::a:gp1", "global_property", "a add column"),
                changesetCreating("liquibase.changeset:db::b:gp2", "global_property", "b add column"),
                changesetCreating("liquibase.changeset:db::c:gp3", "global_property", "c add column")));
        // Page size 2 forces a continuation cursor on page 1 over the 3 CONTENT rows.
        RetrievalControls page = new RetrievalControls(0.0, 2, 32768, 8, 8, 200, true,
                Set.of(), Set.of(), DetailLevel.FULL, QueryFilters.empty(), false);

        AgentNavigationResponse<RankedResult> p1 =
                service.searchArtifactsForAgent("global_property", "liquibase.changeset", null, page, null);
        assertThat(p1.data()).hasSize(2);
        assertThat(p1.data()).allMatch(r -> r.matchPhase() == MatchPhase.CONTENT);
        assertThat(p1.pageInfo().hasMore()).isTrue();
        String cursor = p1.pageInfo().cursor();
        assertThat(cursor).isNotNull();

        // Replaying the cursor with the same controls advances to page 2 — no parameter mismatch, no reset.
        AgentNavigationResponse<RankedResult> p2 =
                service.searchArtifactsForAgent("global_property", "liquibase.changeset", null, page, cursor);
        assertThat(p2.diagnostics()).doesNotContain("search.cursor_parameter_mismatch");
        assertThat(p2.data()).hasSize(1);
        assertThat(p2.data().getFirst().matchPhase()).isEqualTo(MatchPhase.CONTENT);

        // The two pages partition all three CONTENT rows exactly (suppression-offset interaction correct).
        List<String> all = new ArrayList<>();
        p1.data().forEach(r -> all.add(r.artifactId()));
        p2.data().forEach(r -> all.add(r.artifactId()));
        assertThat(all).doesNotHaveDuplicates().hasSize(3);

        // Determinism: an identical page-1 call yields byte-identical ordered ids.
        AgentNavigationResponse<RankedResult> p1again =
                service.searchArtifactsForAgent("global_property", "liquibase.changeset", null, page, null);
        assertThat(p1again.data()).extracting(RankedResult::artifactId)
                .containsExactlyElementsOf(p1.data().stream().map(RankedResult::artifactId).toList());
    }

    // ── US2: the mechanism is generic, not a Liquibase carve-out ─────────────────

    @Test
    void genericNonLiquibaseKindGetsTheSameContentMatchBehavior() {
        Artifact bundle = new Artifact("config.bundle:com.acme.messages", "config.bundle", "module",
                "messages", "com.acme.messages", "summary", "application message bundle",
                "src/messages.properties",
                Map.of(SearchContentTokens.FIELD, List.of("welcome_title")), "acme-plugin", "gen-1",
                List.of(new Evidence("acme-plugin", "src/messages.properties", 1, 1, "", "fixture",
                        Confidence.EXACT)));
        Artifact noContent = new Artifact("config.bundle:com.acme.errors", "config.bundle", "module",
                "errors", "com.acme.errors", "summary", "error bundle", "src/errors.properties",
                Map.of(), "acme-plugin", "gen-1",
                List.of(new Evidence("acme-plugin", "src/errors.properties", 1, 1, "", "fixture",
                        Confidence.EXACT)));
        RetrievalService service = indexed(List.of(bundle, noContent));

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("welcome_title", "config.bundle", null, null);

        assertThat(response.data()).hasSize(1);
        assertThat(response.data().getFirst().artifactId()).isEqualTo("config.bundle:com.acme.messages");
        assertThat(response.data().getFirst().matchPhase()).isEqualTo(MatchPhase.CONTENT);
        assertThat(response.data().getFirst().confidence()).isEqualTo(Confidence.EXACT);
    }
}
