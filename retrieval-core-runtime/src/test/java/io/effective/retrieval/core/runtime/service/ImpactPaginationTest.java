package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalControls;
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

class ImpactPaginationTest {
    @TempDir
    Path projectRoot;

    @Test
    void givenMoreDependentsThanMaxResultsImpactTruncatesAndSetsContinuationMetadata() {
        RetrievalService service = serviceWithDependents(10);
        RetrievalControls controls = controls(3);

        ImpactResult result = service.impact(new ImpactQuery("db.table:orders", controls, null));

        assertThat(result.impacted()).extracting(ImpactHop::artifactId).containsExactly(
                "java.class:Dependent01", "java.class:Dependent02", "java.class:Dependent03");
        assertThat(result.continuation().hasMore()).isTrue();
        assertThat(result.continuation().cursor()).isNotBlank();
        assertThat(result.continuation().offset()).isEqualTo(3);
        // Feature 412 (FR-002–FR-004, FR-008): the follow-up is er's own impact subcommand carrying page one's
        // non-default --max-results, and the hints name only controls MCP impact accepts.
        assertThat(result.continuation().followupQuery())
                .isEqualTo("impact 'db.table:orders' --max-results 3 --cursor " + result.continuation().cursor());
        assertThat(result.continuation().narrowingHints())
                .containsExactly("lower max_depth", "raise max_results");
        assertThat(result.continuation().diagnostics()).isEmpty();
    }

    @Test
    void givenCursorImpactResumesFromCorrectOffsetWithoutOverlap() {
        RetrievalService service = serviceWithDependents(7);
        RetrievalControls controls = controls(3);

        ImpactResult firstPage = service.impact(new ImpactQuery("db.table:orders", controls, null));
        ImpactResult secondPage = service.impact(new ImpactQuery("db.table:orders", controls,
                firstPage.continuation().cursor()));

        assertThat(firstPage.impacted()).extracting(ImpactHop::artifactId).containsExactly(
                "java.class:Dependent01", "java.class:Dependent02", "java.class:Dependent03");
        assertThat(secondPage.impacted()).extracting(ImpactHop::artifactId).containsExactly(
                "java.class:Dependent04", "java.class:Dependent05", "java.class:Dependent06");
        assertThat(secondPage.impacted()).extracting(ImpactHop::artifactId)
                .doesNotContain(firstPage.impacted().stream().map(ImpactHop::artifactId).toArray(String[]::new));
    }

    @Test
    void givenCursorAtTotalImpactReturnsEmptyPageWithoutContinuation() {
        String cursorAtTotal = java.util.Base64.getEncoder()
                .encodeToString("4".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        ImpactResult result = serviceWithDependents(4)
                .impact(new ImpactQuery("db.table:orders", controls(2), cursorAtTotal));

        assertThat(result.impacted()).isEmpty();
        assertThat(result.continuation()).isNull();
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void givenCursorAtLastItemImpactReturnsLastItemOnly() {
        String cursorAtLastItem = java.util.Base64.getEncoder()
                .encodeToString("3".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        ImpactResult result = serviceWithDependents(4)
                .impact(new ImpactQuery("db.table:orders", controls(2), cursorAtLastItem));

        assertThat(result.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("java.class:Dependent04");
        assertThat(result.continuation()).isNull();
    }

    @Test
    void givenExactlyMaxResultsDependentsImpactHasNullContinuation() {
        ImpactResult result = serviceWithDependents(3)
                .impact(new ImpactQuery("db.table:orders", controls(3), null));

        assertThat(result.impacted()).extracting(ImpactHop::artifactId).containsExactly(
                "java.class:Dependent01", "java.class:Dependent02", "java.class:Dependent03");
        assertThat(result.continuation()).isNull();
    }

    @Test
    void givenFewerDependentsThanMaxResultsImpactHasNullContinuation() {
        ImpactResult result = serviceWithDependents(2)
                .impact(new ImpactQuery("db.table:orders", controls(10), null));

        assertThat(result.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("java.class:Dependent01", "java.class:Dependent02");
        assertThat(result.continuation()).isNull();
    }

    @Test
    void givenCorruptCursorImpactReturnsFromBeginningWithDiagnostic() {
        ImpactResult result = serviceWithDependents(4)
                .impact(new ImpactQuery("db.table:orders", controls(2), "not-base64"));

        assertThat(result.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("java.class:Dependent01", "java.class:Dependent02");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("impact.invalid_cursor");
    }

    @Test
    void givenTamperedNegativeCursorImpactReturnsFromBeginningWithDiagnostic() {
        String negativeOffsetCursor = java.util.Base64.getEncoder()
                .encodeToString("-1".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        ImpactResult result = serviceWithDependents(4)
                .impact(new ImpactQuery("db.table:orders", controls(2), negativeOffsetCursor));

        assertThat(result.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("java.class:Dependent01", "java.class:Dependent02");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("impact.invalid_cursor");
    }

    @Test
    void givenBase64NonIntegerCursorImpactReturnsFromBeginningWithDiagnostic() {
        String nonIntegerCursor = java.util.Base64.getEncoder()
                .encodeToString("two".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        ImpactResult result = serviceWithDependents(4)
                .impact(new ImpactQuery("db.table:orders", controls(2), nonIntegerCursor));

        assertThat(result.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("java.class:Dependent01", "java.class:Dependent02");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("impact.invalid_cursor");
    }

    @Test
    void givenMaxResponseSizeAllowsOnlyOneHopImpactTruncatesAtItemBoundary() {
        RetrievalControls controls = new RetrievalControls(0.25, 4, 172, 8, 8, 200, true,
                Set.of(), Set.of());

        ImpactResult result = serviceWithDependents(4)
                .impact(new ImpactQuery("db.table:orders", controls, null));

        assertThat(result.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("java.class:Dependent01");
        assertThat(result.continuation().hasMore()).isTrue();
        assertThat(result.continuation().offset()).isEqualTo(1);
        assertThat(result.continuation().cursor()).isNotBlank();
    }

    @Test
    void givenSingleHopExceedsMaxResponseSizeImpactReturnsDiagnosticAndNoRepeatingCursor() {
        RetrievalControls controls = new RetrievalControls(0.25, 4, 64, 8, 8, 200, true,
                Set.of(), Set.of());

        ImpactResult result = serviceWithDependents(1)
                .impact(new ImpactQuery("db.table:orders", controls, null));

        assertThat(result.impacted()).isEmpty();
        assertThat(result.continuation()).isNull();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("impact.response_item_exceeds_bound");
    }

    @Test
    void page1UncertaintyReflectsTheFullTraversalNotJustThePage_I2() {
        // I-2 (167 remediation): a HEURISTIC dependent lands on PAGE 2 (Dependent05, maxResults=3). If the
        // uncertainty subset were composed over page.hops() only, page 1 would falsely report clean:true. It is
        // composed over the FULL enriched hop set, so page 1 honestly reports clean:false + heuristicLinkCount=1.
        RetrievalService service = serviceWithHeuristicDependent(7, 5);
        ImpactResult firstPage = service.impact(new ImpactQuery("db.table:orders", controls(3), null));

        // page 1 holds the first 3 (all EXACT) hops, yet its uncertainty reflects the WHOLE traversal.
        assertThat(firstPage.impacted()).extracting(ImpactHop::artifactId).containsExactly(
                "java.class:Dependent01", "java.class:Dependent02", "java.class:Dependent03");
        assertThat(firstPage.uncertainty()).isNotNull();
        assertThat(firstPage.uncertainty().clean()).isFalse();
        assertThat(firstPage.uncertainty().heuristicLinkCount()).isEqualTo(1);

        // and a LATER page reports the SAME full-traversal uncertainty (counts are page-invariant).
        ImpactResult secondPage = service.impact(new ImpactQuery("db.table:orders", controls(3),
                firstPage.continuation().cursor()));
        assertThat(secondPage.uncertainty().clean()).isFalse();
        assertThat(secondPage.uncertainty().heuristicLinkCount()).isEqualTo(1);
    }

    private RetrievalControls controls(int maxResults) {
        return new RetrievalControls(0.25, maxResults, 32768, 8, 8, 200, true, Set.of(), Set.of());
    }

    /** Like {@link #serviceWithDependents(int)} but the dependent at {@code heuristicIndex} reads via a HEURISTIC link. */
    private RetrievalService serviceWithHeuristicDependent(int dependentCount, int heuristicIndex) {
        Artifact table = artifact("db.table:orders", "db.table", "ORDERS", "ORDERS", "db/schema.sql:L1-L4");
        List<Artifact> artifacts = new ArrayList<>(List.of(table));
        List<Link> links = new ArrayList<>();
        for (int index = 1; index <= dependentCount; index++) {
            String suffix = "%02d".formatted(index);
            Artifact dependent = artifact("java.class:Dependent" + suffix, "java.class", "Dependent" + suffix,
                    "com.example.Dependent" + suffix, "src/Dependent" + suffix + ".java:L1-L3");
            artifacts.add(dependent);
            Confidence band = index == heuristicIndex ? Confidence.HEURISTIC : Confidence.EXACT;
            links.add(linkWithConfidence(dependent.id(), table.id(), "reads", band));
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

    private Link linkWithConfidence(String sourceId, String targetId, String type, Confidence confidence) {
        Evidence evidence = new Evidence("pagination-test", "src/link.xml", 1, 1, type, "fixture", confidence);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, confidence,
                "fixture", Map.of(), "pagination-test", "fixture-generation", List.of(evidence));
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
        Evidence evidence = new Evidence("pagination-test", sourceLocation.substring(0, sourceLocation.indexOf(":L")),
                1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, qualifiedName, "summary " + name,
                "search " + name + " " + qualifiedName, sourceLocation, Map.of(), "pagination-test",
                "fixture-generation", List.of(evidence));
    }

    private Link link(String sourceId, String targetId, String type) {
        Evidence evidence = new Evidence("pagination-test", "src/link.xml", 1, 1, type, "fixture",
                Confidence.EXACT);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "fixture", Map.of(), "pagination-test", "fixture-generation", List.of(evidence));
    }
}
