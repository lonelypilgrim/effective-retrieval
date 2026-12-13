package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.shaping.ResponseEstimator;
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

/**
 * Feature 083 (T011, T012, T012a / FR-001, FR-002, FR-009, C1, TG3, TG4): the unified {@link PageInfo}
 * envelope on {@code impact}. {@code omittedCount = total − nextOffset} (offset-cursor tool: a single
 * oversized hop is permanently SKIPPED and DROPPED via {@code impact.response_item_exceeds_bound}, NOT
 * counted as cursor-retrievable). Cursor round-trip is exact. CONCISE is a documented NO-OP. The impact
 * cursor is a plain Base64-int offset (NOT generation-bound) — TG3 asserts the ACTUAL behavior.
 */
class ImpactPageInfoShapeTest {
    @TempDir
    Path projectRoot;

    @Test
    void overLimitReportsTotalReturnedHasMoreOmittedCountAndCursor() {
        ImpactResult result = serviceWithDependents(10)
                .impact(new ImpactQuery("db.table:orders", controls(3), null));

        PageInfo info = result.pageInfo();
        assertThat(info).isNotNull();
        assertThat(info.total()).isEqualTo(10);
        assertThat(info.returned()).isEqualTo(3);
        assertThat(info.hasMore()).isTrue();
        // nextOffset == returned (no skip) ⇒ omittedCount = 10 − 3 = 7.
        assertThat(info.omittedCount()).isEqualTo(7);
        assertThat(info.cursor()).isNotNull();
        assertThat(info.cursor()).isEqualTo(result.continuation().cursor());
        assertThat(info.byteEstimate()).isEqualTo(ResponseEstimator.impactBytes(result.impacted()));
        assertThat(info.tokenEstimate()).isEqualTo(ResponseEstimator.tokens(info.byteEstimate()));
    }

    @Test
    void atLimitHasNoCursorNoMoreAndNoExceedsBoundDiagnostic() {
        // TG4: total == maxResults exactly.
        ImpactResult result = serviceWithDependents(3)
                .impact(new ImpactQuery("db.table:orders", controls(3), null));

        PageInfo info = result.pageInfo();
        assertThat(info.total()).isEqualTo(3);
        assertThat(info.returned()).isEqualTo(3);
        assertThat(info.hasMore()).isFalse();
        assertThat(info.omittedCount()).isZero();
        assertThat(info.cursor()).isNull();
        assertThat(result.continuation()).isNull();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("impact.response_item_exceeds_bound");
    }

    @Test
    void limitPlusOneReturnsCapWithOneOmittedAndAResumableCursor() {
        ImpactResult result = serviceWithDependents(4)
                .impact(new ImpactQuery("db.table:orders", controls(3), null));

        PageInfo info = result.pageInfo();
        assertThat(info.total()).isEqualTo(4);
        assertThat(info.returned()).isEqualTo(3);
        assertThat(info.hasMore()).isTrue();
        assertThat(info.omittedCount()).isEqualTo(1);
        assertThat(info.cursor()).isNotNull();
    }

    @Test
    void cursorReplayYieldsNonOverlappingRemainderWithNoDrop() {
        RetrievalService service = serviceWithDependents(7);
        ImpactResult page1 = service.impact(new ImpactQuery("db.table:orders", controls(3), null));
        ImpactResult page2 = service.impact(new ImpactQuery("db.table:orders", controls(3),
                page1.pageInfo().cursor()));

        List<String> p1 = page1.impacted().stream().map(ImpactHop::artifactId).toList();
        List<String> p2 = page2.impacted().stream().map(ImpactHop::artifactId).toList();
        assertThat(p1).hasSize(3);
        assertThat(p2).hasSize(3);
        assertThat(p1).doesNotContainAnyElementsOf(p2);
        assertThat(page2.pageInfo().returned()).isEqualTo(3);
        assertThat(page2.pageInfo().omittedCount()).isEqualTo(1); // 7 − nextOffset(6) = 1
        assertThat(page2.pageInfo().hasMore()).isTrue();
    }

    @Test
    void emptyResultIsAWellFormedZeroEnvelope() {
        // an artifact with no incoming reads ⇒ 0 impacted.
        ImpactResult result = serviceWithDependents(3)
                .impact(new ImpactQuery("java.class:Dependent01", controls(3), null));

        PageInfo info = result.pageInfo();
        assertThat(info.total()).isZero();
        assertThat(info.returned()).isZero();
        assertThat(info.hasMore()).isFalse();
        assertThat(info.omittedCount()).isZero();
        assertThat(info.cursor()).isNull();
        assertThat(info.byteEstimate()).isEqualTo(2);
    }

    @Test
    void oversizedHopIsDroppedReturnedZeroOmittedCountExcludesItWithExceedsBoundDiagnostic() {
        // TG1 (impact): one hop, budget below a single hop's structural bytes ⇒ returned=0, nextOffset=1,
        // omittedCount = total − nextOffset = 0 (total=1), DROPPED via impact.response_item_exceeds_bound.
        RetrievalControls tiny = new RetrievalControls(0.25, 4, 64, 8, 8, 200, true, Set.of(), Set.of());
        ImpactResult result = serviceWithDependents(1)
                .impact(new ImpactQuery("db.table:orders", tiny, null));

        PageInfo info = result.pageInfo();
        assertThat(info.total()).isEqualTo(1);
        assertThat(info.returned()).isZero();
        // nextOffset = 1 (the single hop is permanently skipped) ⇒ omittedCount = 1 − 1 = 0; NOT total−returned (=1).
        assertThat(info.omittedCount()).isZero();
        assertThat(info.hasMore()).isFalse();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .contains("impact.response_item_exceeds_bound")
                .doesNotContain("RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY");
    }

    @Test
    void oversizedFirstHopAmongManyIsDroppedAndOmittedCountExcludesIt() {
        // TG1 variant with total > 1 so omittedCount = total − nextOffset is non-trivially less than total.
        RetrievalControls tiny = new RetrievalControls(0.25, 4, 64, 8, 8, 200, true, Set.of(), Set.of());
        ImpactResult result = serviceWithDependents(5)
                .impact(new ImpactQuery("db.table:orders", tiny, null));

        PageInfo info = result.pageInfo();
        assertThat(info.total()).isEqualTo(5);
        assertThat(info.returned()).isZero();
        assertThat(info.hasMore()).isTrue();
        // nextOffset = 1 (first hop skipped) ⇒ omittedCount = 5 − 1 = 4, NOT 5.
        assertThat(info.omittedCount()).isEqualTo(4);
        assertThat(info.omittedCount()).isNotEqualTo(info.total() - info.returned());
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .contains("impact.response_item_exceeds_bound");
    }

    @Test
    void impactCursorIsNotGenerationBoundOffsetIsAppliedToTheRecomputedSet() {
        // TG3: the impact cursor is a plain Base64-int offset (decodeImpactCursor) with NO generation check.
        // A cursor minted at offset 3 is applied to the freshly recomputed impacted set — NOT rejected.
        RetrievalService service = serviceWithDependents(7);
        ImpactResult page1 = service.impact(new ImpactQuery("db.table:orders", controls(3), null));
        String cursor = page1.pageInfo().cursor();

        // Replay the SAME cursor (no generation change needed to prove non-rejection): offset 3 applied.
        ImpactResult replay = service.impact(new ImpactQuery("db.table:orders", controls(3), cursor));

        assertThat(replay.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("java.class:Dependent04", "java.class:Dependent05", "java.class:Dependent06");
        // NO stale-cursor / invalid-cursor diagnostic was emitted (offset accepted as-is).
        assertThat(replay.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("impact.invalid_cursor", "search.stale_cursor");
    }

    @Test
    void onlyNegativeOrNonNumericImpactCursorTriggersInvalidCursorAndReset() {
        // TG3 boundary: a NEGATIVE / non-numeric cursor (NOT a stale generation) is what resets to offset 0.
        RetrievalService service = serviceWithDependents(4);
        String negative = java.util.Base64.getEncoder()
                .encodeToString("-1".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        ImpactResult result = service.impact(new ImpactQuery("db.table:orders", controls(2), negative));

        assertThat(result.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("java.class:Dependent01", "java.class:Dependent02");
        assertThat(result.diagnostics()).extracting(Diagnostic::code).contains("impact.invalid_cursor");
        assertThat(result.pageInfo().returned()).isEqualTo(2);
        assertThat(result.pageInfo().omittedCount()).isEqualTo(2); // 4 − nextOffset(2)
    }

    @Test
    void conciseIsAByteForByteNoOpForImpact() {
        // T012a: ImpactResult carries no presentation-only field, so CONCISE == FULL (documented NO-OP).
        RetrievalService service = serviceWithDependents(5);
        ImpactResult full = service.impact(new ImpactQuery("db.table:orders",
                controls(3).withDetailLevel(DetailLevel.FULL), null));
        ImpactResult concise = service.impact(new ImpactQuery("db.table:orders",
                controls(3).withDetailLevel(DetailLevel.STANDARD), null));

        assertThat(concise).isEqualTo(full);
        assertThat(concise.pageInfo()).isEqualTo(full.pageInfo());
        assertThat(concise.pageInfo()).isNotNull();
    }

    private RetrievalControls controls(int maxResults) {
        return new RetrievalControls(0.25, maxResults, 32768, 8, 8, 200, true, Set.of(), Set.of());
    }

    private RetrievalService serviceWithDependents(int dependentCount) {
        Artifact table = artifact("db.table:orders", "db.table", "ORDERS", "ORDERS", "db/schema.sql:L1-L4");
        List<Artifact> artifacts = new ArrayList<>(List.of(table));
        List<Link> links = new ArrayList<>();
        for (int index = 1; index <= dependentCount; index++) {
            String suffix = "%02d".formatted(index);
            Artifact dependent = artifact("java.class:Dependent" + suffix, "java.class", "Dependent" + suffix,
                    "com.example.Dependent" + suffix, "src/Dependent" + suffix + ".java:L1-L3");
            artifacts.add(dependent);
            links.add(link(dependent.id(), table.id(), "reads"));
        }
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("generation-1",
                artifacts.size(), Map.of(), List.of(), List.of(), "2026-05-17T08:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private Artifact artifact(String id, String kind, String name, String qualifiedName, String sourceLocation) {
        Evidence evidence = new Evidence("pageinfo-test", sourceLocation.substring(0, sourceLocation.indexOf(":L")),
                1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, qualifiedName, "summary " + name,
                "search " + name + " " + qualifiedName, sourceLocation, Map.of(), "pageinfo-test",
                "fixture-generation", List.of(evidence));
    }

    private Link link(String sourceId, String targetId, String type) {
        Evidence evidence = new Evidence("pageinfo-test", "src/link.xml", 1, 1, type, "fixture",
                Confidence.EXACT);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "fixture", Map.of(), "pageinfo-test", "fixture-generation", List.of(evidence));
    }
}
