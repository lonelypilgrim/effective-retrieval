package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 236 (T005, FR-008 Option B): a guard that the 225 {@link ReviewSmellDetector} +
 * its untyped {@code List<Map<String,Object>>} review-packet path are LEFT INTACT — the new
 * {@code detect_smells}/{@link io.effective.retrieval.core.runtime.smells.GraphSmellService} surface
 * INDEPENDENTLY composes the shared {@link ArchitectureFactsIndex} accessors and does NOT refactor the
 * review path. This pins the exact review-packet smell shape (untyped map keys + values) so any future
 * accidental migration to the typed {@code SmellFinding} on THIS path trips the gate.
 */
class ReviewSmellDetectorOptionBRegressionTest {

    private static final String GEN = "gen-optionb";

    @Test
    void reviewPacketSmellShapeIsUnchangedUntypedMap() {
        GraphSnapshot g = cyclicHubGraph();
        ArchitectureFactsIndex facts = ArchitectureFactsIndex.of(g);

        // A class that is BOTH in a cyclic module AND a degree hub → both untyped-map findings, ordered.
        List<Map<String, Object>> findings = new ReviewSmellDetector().detect(g, facts, "java.class:a.InA", "modA");

        assertThat(findings).hasSize(2);
        Map<String, Object> cycle = findings.get(0);
        assertThat(cycle.get("smellKind")).isEqualTo("dependency.cycle");
        assertThat(cycle.get("artifactId")).isEqualTo("java.class:a.InA");
        assertThat(cycle.get("smellId")).isEqualTo("dependency.cycle:java.class:a.InA");
        assertThat(cycle.get("severity")).isEqualTo("warning"); // still the untyped 'severity' key, not 'severityBand'
        assertThat(cycle.get("evidence")).isEqualTo(List.of("modA", "modB", "modA"));
        @SuppressWarnings("unchecked")
        Map<String, Object> cycleMetrics = (Map<String, Object>) cycle.get("metrics");
        assertThat(cycleMetrics).containsExactly(Map.entry("cycleLength", 3)); // still 'cycleLength', not 'cycleSize'

        Map<String, Object> hub = findings.get(1);
        assertThat(hub.get("smellKind")).isEqualTo("dependency.hub");
        assertThat(hub.get("severity")).isEqualTo("info");
        @SuppressWarnings("unchecked")
        Map<String, Object> hubMetrics = (Map<String, Object>) hub.get("metrics");
        assertThat(hubMetrics).containsExactly(Map.entry("afferent", 1), Map.entry("efferent", 1));
    }

    private static GraphSnapshot cyclicHubGraph() {
        List<Artifact> arts = new ArrayList<>();
        arts.add(moduleNode("build.maven.module:g:modA", "modA"));
        arts.add(moduleNode("build.maven.module:g:modB", "modB"));
        arts.add(classInModule("java.class:a.InA", "InA", "modA"));
        arts.add(classInModule("java.class:b.InB", "InB", "modB"));
        List<Link> links = new ArrayList<>();
        links.add(dep("build.maven.module:g:modA", "build.maven.module:g:modB"));
        links.add(dep("build.maven.module:g:modB", "build.maven.module:g:modA"));
        links.add(call("java.class:a.InA", "java.class:b.InB"));
        links.add(call("java.class:b.InB", "java.class:a.InA"));
        return new GraphSnapshotStore().build(GEN, GEN, arts, links);
    }

    private static Artifact moduleNode(String id, String modulePath) {
        Evidence ev = new Evidence("test", "pom.xml", 1, 1, "s", "fixture", Confidence.EXACT);
        return new Artifact(id, "build.maven.module", modulePath, modulePath, modulePath, modulePath, modulePath,
                "pom.xml:1", Map.of(), "test", GEN, List.of(ev));
    }

    private static Artifact classInModule(String id, String name, String module) {
        Evidence ev = new Evidence("test", name + ".java", 1, 1, "s", "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", module, name, "com.example." + name, name, name, name + ".java:1",
                Map.of(), "test", GEN, List.of(ev));
    }

    private static Link dep(String from, String to) {
        Evidence ev = new Evidence("test", "pom.xml", 1, 1, "s", "fixture", Confidence.EXACT);
        return new Link("declares_dependency:" + from + "->" + to, from, to, "declares_dependency",
                Confidence.EXACT, "fixture", Map.of(), "test", GEN, List.of(ev));
    }

    private static Link call(String from, String to) {
        Evidence ev = new Evidence("test", "C.java", 1, 1, "s", "fixture", Confidence.EXACT);
        return new Link("calls:" + from + "->" + to, from, to, "calls", Confidence.EXACT, "fixture", Map.of(),
                "test", GEN, List.of(ev));
    }
}
