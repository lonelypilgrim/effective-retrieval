package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 293 (T022–T026): service-level wiring of the inheritance-hop appendix — guard, diagnostics,
 * response-confidence, combined-index layout, default-off byte-identity, and graphExpand-only parity.
 */
class RetrievalServiceImplExpandTest {
    @TempDir
    Path projectRoot;

    private static final String GEN = "gen-293";

    @Test
    void implExpandOnAppendsConcreteImplementationAsTrailingGraphRow() {
        RetrievalService service = wired(
                List.of(interfaceArtifact(), implArtifact()),
                List.of(implementsLink()));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "IPermissionHandler", null, null, controls().withImplExpand(true));

        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.interface:IPermissionHandler", "java.class:ConcreteBean");
        assertThat(response.data().get(1).matchPhase()).isEqualTo(MatchPhase.GRAPH);
        assertThat(response.data().get(1).explanation())
                .isEqualTo("graph-expanded from java.interface:IPermissionHandler via implements (EXACT)");
    }

    @Test
    void noSnapshotEmitsGraphExpansionSkippedUnderImplExpand() {
        RetrievalService service = wiredWithoutSnapshot(List.of(interfaceArtifact()));

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "PermissionHandler", "java.interface", null, controls().withImplExpand(true));

        assertThat(on.diagnostics()).contains(SearchDiagnosticCodes.GRAPH_EXPANSION_SKIPPED);
        assertThat(on.diagnostics()).doesNotContain(SearchDiagnosticCodes.GRAPH_EXPANSION_EMPTY);
    }

    @Test
    void healthySnapshotZeroImplementersEmitsGraphExpansionEmpty() {
        RetrievalService service = wired(List.of(interfaceArtifact()), List.of());

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "PermissionHandler", "java.interface", null, controls().withImplExpand(true));

        assertThat(on.diagnostics()).contains(SearchDiagnosticCodes.GRAPH_EXPANSION_EMPTY);
        assertThat(on.diagnostics()).doesNotContain(SearchDiagnosticCodes.GRAPH_EXPANSION_SKIPPED);
        assertThat(on.data()).extracting(RankedResult::matchPhase).doesNotContain(MatchPhase.GRAPH);
    }

    @Test
    void onAndOffProduceDistinctContinuationCursors() {
        RetrievalService service = wired(
                List.of(interfaceArtifact(), implArtifact(), callerArtifact()),
                List.of(implementsLink(), callsLink()));
        RetrievalControls smallPage = new RetrievalControls(0.0, 1, 32768, 8, 8, 200, true, Set.of(), Set.of());

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(
                "IPermissionHandler", null, null, smallPage);
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "IPermissionHandler", null, null, smallPage.withImplExpand(true));

        assertThat(off.continuation()).isNotNull();
        assertThat(on.continuation()).isNotNull();
        assertThat(on.continuation().cursor()).isNotEqualTo(off.continuation().cursor());
    }

    @Test
    void kindExcludedInterfaceSeedStillDrivesExpansionEndToEnd() {
        // FR-002c: kindFilter=java.class excludes the interface from visible rows, but the interface is
        // still in the pre-kindFilter seed set and drives expansion; the java.class implementer passes
        // the active kind guard.
        RetrievalService service = wired(
                List.of(interfaceArtifact(), implArtifact()),
                List.of(implementsLink()));

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "IPermissionHandler", "java.class", null, controls().withImplExpand(true));

        assertThat(on.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:ConcreteBean");
        assertThat(on.data().get(0).matchPhase()).isEqualTo(MatchPhase.GRAPH);
        assertThat(on.data().get(0).explanation())
                .isEqualTo("graph-expanded from java.interface:IPermissionHandler via implements (EXACT)");
    }

    @Test
    void appendedInferredImplRowLowersOrDoesNotRaiseResponseBand() {
        RetrievalService service = wired(
                List.of(interfaceArtifact(), implArtifact()),
                List.of(implementsLinkWithConfidence(Confidence.INFERRED)));

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(
                "IPermissionHandler", null, null, controls());
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "IPermissionHandler", null, null, controls().withImplExpand(true));

        assertThat(off.responseConfidence().lowest()).isIn(Confidence.EXACT, Confidence.INFERRED, Confidence.MANUAL);
        assertThat(on.responseConfidence().lowest()).isEqualTo(Confidence.INFERRED);
        assertThat(on.responseConfidence().lowest().weight())
                .isLessThanOrEqualTo(off.responseConfidence().lowest().weight());
    }

    @Test
    void staleSnapshotEmitsGraphExpansionSkippedUnderImplExpand() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(List.of(interfaceArtifact(), implArtifact()), "lucene-gen-NEW");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("snapshot-gen-OLD", "snapshot-gen-OLD",
                        List.of(interfaceArtifact(), implArtifact()), List.of(implementsLink())));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest("snapshot-gen-OLD", 2, Map.of(), List.of(), List.of(),
                        "2026-06-21T00:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                manifestStore, projectRoot);

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(
                "IPermissionHandler", null, null, controls());
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "IPermissionHandler", null, null, controls().withImplExpand(true));

        assertThat(on.diagnostics()).contains(SearchDiagnosticCodes.GRAPH_EXPANSION_SKIPPED);
        assertThat(on.diagnostics()).doesNotContain(SearchDiagnosticCodes.GRAPH_EXPANSION_EMPTY);
        assertThat(on.data()).extracting(RankedResult::matchPhase).doesNotContain(MatchPhase.GRAPH);
        assertThat(on.data()).isEqualTo(off.data());
    }

    @Test
    void combinedListIndexOfAppendedImplIsAtMostTen() {
        RetrievalService service = wired(
                List.of(interfaceArtifact(), implArtifact()),
                List.of(implementsLink()));

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "IPermissionHandler", null, null, controls().withImplExpand(true));

        List<String> ids = on.data().stream().map(RankedResult::artifactId).toList();
        int implIndex = ids.indexOf("java.class:ConcreteBean");
        assertThat(implIndex).isGreaterThanOrEqualTo(0);
        assertThat(implIndex + 1).isLessThanOrEqualTo(10);
    }

    @Test
    void implExpandOffOmitsGraphRowsAndExpansionDiagnostics() {
        RetrievalService service = wired(
                List.of(interfaceArtifact(), implArtifact()),
                List.of(implementsLink()));
        RetrievalControls off = controls();

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "IPermissionHandler", "java.interface", null, off);

        assertThat(response.data()).extracting(RankedResult::matchPhase).doesNotContain(MatchPhase.GRAPH);
        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.interface:IPermissionHandler");
        assertThat(response.diagnostics()).doesNotContain(
                SearchDiagnosticCodes.GRAPH_EXPANSION_SKIPPED, SearchDiagnosticCodes.GRAPH_EXPANSION_EMPTY);
    }

    @Test
    void graphExpandOnlyWholeResponseUnchangedWhenImplExpandOmitted() {
        RetrievalService service = wired(
                List.of(interfaceArtifact(), implArtifact(), callerArtifact()),
                List.of(implementsLink(), callsLink()));
        RetrievalControls graphOnly = controls().withGraphExpand(true);
        RetrievalControls graphOnlyExplicitImplFalse = graphOnly.withImplExpand(false);

        AgentNavigationResponse<RankedResult> omitted = service.searchArtifactsForAgent(
                "IPermissionHandler", null, null, graphOnly);
        AgentNavigationResponse<RankedResult> explicitFalse = service.searchArtifactsForAgent(
                "IPermissionHandler", null, null, graphOnlyExplicitImplFalse);

        assertThat(explicitFalse.data()).isEqualTo(omitted.data());
        assertThat(explicitFalse.continuation()).isEqualTo(omitted.continuation());
        assertThat(explicitFalse.diagnostics()).isEqualTo(omitted.diagnostics());
        assertThat(explicitFalse.responseConfidence()).isEqualTo(omitted.responseConfidence());
    }

    @Test
    void graphExpandOnlyUnchangedNoInheritanceRowsLeak() {
        RetrievalService service = wired(
                List.of(interfaceArtifact(), implArtifact(), callerArtifact()),
                List.of(implementsLink(), callsLink()));

        AgentNavigationResponse<RankedResult> graphOnly = service.searchArtifactsForAgent(
                "IPermissionHandler", null, null, controls().withGraphExpand(true));

        assertThat(graphOnly.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.interface:IPermissionHandler", "java.class:CallerService");
        assertThat(graphOnly.data()).extracting(RankedResult::artifactId)
                .doesNotContain("java.class:ConcreteBean");
    }

    @Test
    void implExpandOffEqualsExplicitFalseWholeResponse() {
        RetrievalService service = wired(
                List.of(interfaceArtifact(), implArtifact()),
                List.of(implementsLink()));

        AgentNavigationResponse<RankedResult> absent = service.searchArtifactsForAgent(
                "IPermissionHandler", "java.interface", null, controls());
        AgentNavigationResponse<RankedResult> explicitFalse = service.searchArtifactsForAgent(
                "IPermissionHandler", "java.interface", null, controls().withImplExpand(false));

        assertThat(explicitFalse.data()).isEqualTo(absent.data());
        assertThat(explicitFalse.continuation()).isEqualTo(absent.continuation());
        assertThat(explicitFalse.diagnostics()).isEqualTo(absent.diagnostics());
        assertThat(explicitFalse.responseConfidence()).isEqualTo(absent.responseConfidence());
    }

    private RetrievalControls controls() {
        return new RetrievalControls(0.0, 20, 32768, 8, 8, 200, true, Set.of(), Set.of());
    }

    private RetrievalService wired(List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-06-21T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private RetrievalService wiredWithoutSnapshot(List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, GEN);
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    private static Artifact interfaceArtifact() {
        Evidence evidence = new Evidence("test", "src/IPermissionHandler.java", 1, 2, "IPermissionHandler",
                "fixture", Confidence.EXACT);
        return new Artifact("java.interface:IPermissionHandler", "java.interface", "root", "IPermissionHandler",
                "com.example.IPermissionHandler", "summary IPermissionHandler",
                "IPermissionHandler interface permission handler IPermissionHandler", "src/IPermissionHandler.java:L1-L2",
                Map.of(), "test", GEN, List.of(evidence));
    }

    private static Artifact implArtifact() {
        Evidence evidence = new Evidence("test", "src/ConcreteBean.java", 1, 2,
                "ConcreteBean", "fixture", Confidence.EXACT);
        return new Artifact("java.class:ConcreteBean", "java.class", "root",
                "ConcreteBean", "com.example.ConcreteBean",
                "summary ConcreteBean", "concrete access control bean implementation",
                "src/ConcreteBean.java:L1-L2", Map.of(), "test", GEN, List.of(evidence));
    }

    private static Artifact callerArtifact() {
        Evidence evidence = new Evidence("test", "src/CallerService.java", 1, 2, "CallerService",
                "fixture", Confidence.EXACT);
        return new Artifact("java.class:CallerService", "java.class", "root", "CallerService",
                "com.example.CallerService", "summary CallerService",
                "CallerService invokes IPermissionHandler permission checks",
                "src/CallerService.java:L1-L2", Map.of(), "test", GEN, List.of(evidence));
    }

    private static Link implementsLink() {
        return implementsLinkWithConfidence(Confidence.EXACT);
    }

    private static Link implementsLinkWithConfidence(Confidence confidence) {
        Evidence evidence = new Evidence("test", "src/ConcreteBean.java", 5, 5,
                "ConcreteBean -> IPermissionHandler", "fixture", confidence);
        return new Link("java.class:ConcreteBean|implements|java.interface:IPermissionHandler",
                "java.class:ConcreteBean", "java.interface:IPermissionHandler", "implements",
                confidence, "fixture", Map.of(), "test", GEN, List.of(evidence));
    }

    private static Link callsLink() {
        Evidence evidence = new Evidence("test", "src/CallerService.java", 5, 5,
                "CallerService -> IPermissionHandler", "fixture", Confidence.INFERRED);
        return new Link("java.class:CallerService|calls|java.interface:IPermissionHandler",
                "java.class:CallerService", "java.interface:IPermissionHandler", "calls",
                Confidence.INFERRED, "fixture", Map.of(), "test", GEN, List.of(evidence));
    }
}
