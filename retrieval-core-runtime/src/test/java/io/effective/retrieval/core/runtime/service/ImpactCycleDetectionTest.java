package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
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
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class ImpactCycleDetectionTest {
    @TempDir
    Path projectRoot;

    @Test
    void givenCyclicGraphImpactDiagnosticCodeIsImpactCycleDetected() {
        ImpactResult result = twoNodeCycleService().impact("artifact:A");

        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("impact.cycle_detected");
        assertThat(result.diagnostics()).extracting(Diagnostic::severity)
                .containsExactly(DiagnosticSeverity.WARN);
    }

    @Test
    void givenCyclicGraphImpactEachArtifactAppearsOnceAndOriginIsNotImpacted() {
        ImpactResult result = twoNodeCycleService().impact("artifact:A");

        assertThat(result.originArtifactId()).isEqualTo("artifact:A");
        assertThat(result.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("artifact:B");
        assertThat(result.impacted()).extracting(ImpactHop::artifactId)
                .doesNotContain("artifact:A");
    }

    @Test
    @Timeout(5)
    void givenLargeCyclicGraphImpactCompletesWithoutHanging() {
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        for (int index = 0; index < 100; index++) {
            artifacts.add(artifact("artifact:N" + index));
            links.add(link("artifact:N" + index, "artifact:N" + ((index + 1) % 100), "calls"));
        }
        RetrievalControls controls = new RetrievalControls(0.25, 200, 32768, 120, 120, 200,
                true, Set.of(), Set.of());
        ImpactResult result = service(artifacts, links).impact(new ImpactQuery("artifact:N0", controls, null));

        assertThat(result.impacted()).hasSize(99);
        assertThat(result.impacted()).extracting(ImpactHop::artifactId).doesNotContain("artifact:N0");
        assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("impact.cycle_detected");
    }

    @Test
    void givenAcyclicGraphImpactHasNoCycleDetectedDiagnostic() {
        Artifact one = artifact("artifact:A");
        Artifact two = artifact("artifact:B");
        Artifact three = artifact("artifact:C");
        ImpactResult result = service(List.of(one, two, three),
                List.of(link(one.id(), two.id(), "calls"), link(two.id(), three.id(), "calls")))
                .impact("artifact:C");

        assertThat(result.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("artifact:B", "artifact:A");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("impact.cycle_detected");
    }

    private RetrievalService twoNodeCycleService() {
        Artifact origin = artifact("artifact:A");
        Artifact dependent = artifact("artifact:B");
        return service(List.of(origin, dependent),
                List.of(link(origin.id(), dependent.id(), "calls"), link(dependent.id(), origin.id(), "calls")));
    }

    private RetrievalService service(List<Artifact> artifacts, List<Link> links) {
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

    private Artifact artifact(String id) {
        String name = id.substring(id.indexOf(':') + 1);
        String sourceLocation = "src/" + name + ".java:L1-L5";
        Evidence evidence = new Evidence("cycle-test", "src/" + name + ".java", 1, 5, name, "fixture",
                Confidence.EXACT);
        return new Artifact(id, "artifact", "cycle", name, name, "summary " + name,
                "search " + name, sourceLocation, Map.of(), "cycle-test", "fixture-generation", List.of(evidence));
    }

    private Link link(String sourceId, String targetId, String type) {
        Evidence evidence = new Evidence("cycle-test", "src/link.xml", 1, 1, type, "fixture", Confidence.EXACT);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "fixture", Map.of(), "cycle-test", "fixture-generation", List.of(evidence));
    }
}
