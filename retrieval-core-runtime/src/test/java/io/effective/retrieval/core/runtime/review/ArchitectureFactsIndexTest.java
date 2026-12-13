package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.review.ArchitectureSection.HubFact;
import io.effective.retrieval.core.api.model.review.ArchitectureSection.InstabilityFact;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Feature 214 (RC2a): unit tests for the deterministic, snapshot-only architecture facts index. */
class ArchitectureFactsIndexTest {

    private static ArchitectureFactsIndex index() {
        return ArchitectureFactsIndex.of(ReviewFixtures.architectureGraph());
    }

    // ===== instability I = Ce/(Ca+Ce) =====

    @Test
    void instabilityIsEfferentOverTotalModuleDependencies() {
        ArchitectureFactsIndex idx = index();
        InstabilityFact modA = idx.instability("modA"); // Ce=1(->modB), Ca=2(modB,modC)
        assertThat(modA.ce()).isEqualTo(1);
        assertThat(modA.ca()).isEqualTo(2);
        assertThat(modA.value()).isCloseTo(0.333, within(0.001));
        InstabilityFact modB = idx.instability("modB"); // Ce=1 Ca=1
        assertThat(modB.value()).isCloseTo(0.5, within(0.001));
        InstabilityFact modC = idx.instability("modC"); // Ce=1 Ca=0 -> maximally unstable
        assertThat(modC.ce()).isEqualTo(1);
        assertThat(modC.ca()).isEqualTo(0);
        assertThat(modC.value()).isCloseTo(1.0, within(0.001));
    }

    @Test
    void instabilityIsNullForUnknownModuleAndForZeroDependencyModule() {
        ArchitectureFactsIndex idx = index();
        assertThat(idx.instability("does-not-exist")).isNull();
        assertThat(idx.instability("root")).isNull(); // no module node for the root label
        // a module node with zero declares_dependency edges → Ce+Ca==0 → null
        GraphSnapshot iso = new GraphSnapshotStore().build(ReviewFixtures.GEN, ReviewFixtures.GEN,
                List.of(moduleNode("build.maven.module:g:iso", "iso")), List.of());
        assertThat(ArchitectureFactsIndex.of(iso).instability("iso")).isNull();
    }

    @Test
    void stableModuleWithOnlyAfferentDependenciesHasInstabilityZeroNotNull() {
        // modS has 2 incoming declares_dependency, 0 outgoing → Ce=0, Ca=2 → I=0.0 (fully stable), a REAL
        // value distinct from null (not-derivable).
        List<Artifact> arts = List.of(
                moduleNode("build.maven.module:g:modS", "modS"),
                moduleNode("build.maven.module:g:modX", "modX"),
                moduleNode("build.maven.module:g:modY", "modY"));
        List<Link> links = List.of(
                dep("build.maven.module:g:modX", "build.maven.module:g:modS"),
                dep("build.maven.module:g:modY", "build.maven.module:g:modS"));
        InstabilityFact s = ArchitectureFactsIndex.of(
                new GraphSnapshotStore().build(ReviewFixtures.GEN, ReviewFixtures.GEN, arts, links))
                .instability("modS");
        assertThat(s).isNotNull();
        assertThat(s.ce()).isEqualTo(0);
        assertThat(s.ca()).isEqualTo(2);
        assertThat(s.value()).isCloseTo(0.0, within(0.001));
    }

    // ===== cycle detection =====

    @Test
    void moduleCycleIsDetectedWithExactModulePathEvidence() {
        ArchitectureFactsIndex idx = index();
        ArchitectureFactsIndex.CycleResult a = idx.cycle("modA");
        assertThat(a.cyclic()).isTrue();
        assertThat(a.path()).containsExactly("modA", "modB", "modA");
        assertThat(a.truncated()).isFalse();
    }

    @Test
    void cleanModuleIsNotCyclic() {
        ArchitectureFactsIndex.CycleResult c = index().cycle("modC"); // modC->modA, never returns to modC
        assertThat(c.cyclic()).isFalse();
        assertThat(c.path()).isEmpty();
    }

    @Test
    void multiNodeCycleReportsDeterministicPathInTraversalOrder() {
        // modP -> modQ -> modR -> modP : a 3-module cycle. From modP the DFS follows sorted out-edges and
        // returns the full ring closed back to the start.
        List<Artifact> arts = List.of(
                moduleNode("build.maven.module:g:modP", "modP"),
                moduleNode("build.maven.module:g:modQ", "modQ"),
                moduleNode("build.maven.module:g:modR", "modR"));
        List<Link> links = List.of(
                dep("build.maven.module:g:modP", "build.maven.module:g:modQ"),
                dep("build.maven.module:g:modQ", "build.maven.module:g:modR"),
                dep("build.maven.module:g:modR", "build.maven.module:g:modP"));
        ArchitectureFactsIndex.CycleResult r = ArchitectureFactsIndex.of(
                new GraphSnapshotStore().build(ReviewFixtures.GEN, ReviewFixtures.GEN, arts, links))
                .cycle("modP");
        assertThat(r.cyclic()).isTrue();
        assertThat(r.path()).containsExactly("modP", "modQ", "modR", "modP");
    }

    @Test
    void foundCycleIsNotMarkedTruncatedEvenWhenASiblingBranchExceedsTheCap() {
        // C1 regression: modH has a SHORT cycle (modH->modI->modH) AND a long acyclic branch
        // (modH->modDeep0->...->modDeep17) that the DFS explores first (sorted: "modDeep0" < "modI") and
        // abandons at the cap. The found short cycle must be reported truncated=false (complete evidence),
        // NOT polluted by the sibling branch's cap hit.
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(moduleNode("build.maven.module:g:modH", "modH"));
        arts.add(moduleNode("build.maven.module:g:modI", "modI"));
        links.add(dep("build.maven.module:g:modH", "build.maven.module:g:modI"));
        links.add(dep("build.maven.module:g:modI", "build.maven.module:g:modH")); // short cycle
        for (int i = 0; i < 20; i++) {
            arts.add(moduleNode("build.maven.module:g:modDeep" + i, "modDeep" + i));
        }
        links.add(dep("build.maven.module:g:modH", "build.maven.module:g:modDeep0")); // deep branch start
        for (int i = 0; i < 19; i++) {
            links.add(dep("build.maven.module:g:modDeep" + i, "build.maven.module:g:modDeep" + (i + 1)));
        }
        ArchitectureFactsIndex.CycleResult r = ArchitectureFactsIndex.of(
                new GraphSnapshotStore().build(ReviewFixtures.GEN, ReviewFixtures.GEN, arts, links))
                .cycle("modH");
        assertThat(r.cyclic()).isTrue();
        assertThat(r.path()).containsExactly("modH", "modI", "modH");
        assertThat(r.truncated()).isFalse();
    }

    @Test
    void selfLoopIsHandledDefensively() {
        // The Maven reactor extractor drops self-deps, so A->A is synthetic — assert the DFS still detects it.
        GraphSnapshot selfLoop = new GraphSnapshotStore().build(ReviewFixtures.GEN, ReviewFixtures.GEN,
                List.of(moduleNode("build.maven.module:g:solo", "solo")),
                List.of(dep("build.maven.module:g:solo", "build.maven.module:g:solo")));
        ArchitectureFactsIndex.CycleResult r = ArchitectureFactsIndex.of(selfLoop).cycle("solo");
        assertThat(r.cyclic()).isTrue();
        assertThat(r.path()).containsExactly("solo", "solo");
    }

    @Test
    void cyclePathBeyondTheBuildTimeCapReportsTruncatedNotSilent() {
        // A cycle of length 18 (> CYCLE_PATH_CAP=16): the bounded DFS cannot close the ring within the cap, so
        // it reports truncated=true (honest about the bound) rather than silently claiming acyclic.
        int n = 18;
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            arts.add(moduleNode("build.maven.module:g:c" + i, "c" + i));
        }
        for (int i = 0; i < n; i++) {
            links.add(dep("build.maven.module:g:c" + i, "build.maven.module:g:c" + ((i + 1) % n)));
        }
        ArchitectureFactsIndex.CycleResult r = ArchitectureFactsIndex.of(
                new GraphSnapshotStore().build(ReviewFixtures.GEN, ReviewFixtures.GEN, arts, links))
                .cycle("c0");
        assertThat(r.truncated()).isTrue();
        assertThat(r.cyclic()).isFalse(); // could not confirm the ring within the build-time cap
    }

    // ===== hub =====

    @Test
    void hubReportsExactAfferentEfferentAndTopNMembership() {
        ArchitectureFactsIndex idx = index();
        GraphSnapshot g = ReviewFixtures.architectureGraph();
        HubFact inA = idx.hub(g, ReviewFixtures.CLASS_IN_A); // calls InC (eff) + called by InC (aff)
        assertThat(inA.efferent()).isEqualTo(1);
        assertThat(inA.afferent()).isEqualTo(1);
        assertThat(inA.isHub()).isTrue(); // positive degree, small graph → within top-N
        HubFact noLinks = idx.hub(g, ReviewFixtures.CLASS_NO_MODULE);
        assertThat(noLinks.afferent()).isEqualTo(0);
        assertThat(noLinks.efferent()).isEqualTo(0);
        assertThat(noLinks.isHub()).isFalse(); // zero degree → never a hub
    }

    @Test
    void hubCountsAfferentAndEfferentDegreeSeparately() {
        // src --calls--> sink : src has efferent=1/afferent=0; sink has afferent=1/efferent=0.
        List<Artifact> arts = List.of(plainClass("java.class:d.Src", "Src"), plainClass("java.class:d.Sink", "Sink"));
        List<Link> links = List.of(call("java.class:d.Src", "java.class:d.Sink"));
        GraphSnapshot g = new GraphSnapshotStore().build(ReviewFixtures.GEN, ReviewFixtures.GEN, arts, links);
        ArchitectureFactsIndex idx = ArchitectureFactsIndex.of(g);
        HubFact src = idx.hub(g, "java.class:d.Src");
        assertThat(src.efferent()).isEqualTo(1);
        assertThat(src.afferent()).isEqualTo(0);
        HubFact sink = idx.hub(g, "java.class:d.Sink");
        assertThat(sink.afferent()).isEqualTo(1);
        assertThat(sink.efferent()).isEqualTo(0);
    }

    @Test
    void hubTopNCutoffExcludesLowerDegreeArtifactsBeyondTheCap() {
        // 30 nodes each with degree 2 (a self-ish chain) + 1 node with degree 1 → the degree-1 node is below
        // the top-25 cutoff and is NOT a hub even though its degree is positive.
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            arts.add(plainClass("java.class:hub.N" + i, "N" + i));
        }
        arts.add(plainClass("java.class:hub.Low", "Low"));
        arts.add(plainClass("java.class:hub.Sink", "Sink"));
        // each Ni has 2 links (to Sink and from Sink) → degree 2; Low has 1 link → degree 1.
        for (int i = 0; i < 30; i++) {
            links.add(call("java.class:hub.N" + i, "java.class:hub.Sink"));
            links.add(call("java.class:hub.Sink", "java.class:hub.N" + i));
        }
        links.add(call("java.class:hub.Low", "java.class:hub.Sink"));
        GraphSnapshot g = new GraphSnapshotStore().build(ReviewFixtures.GEN, ReviewFixtures.GEN, arts, links);
        ArchitectureFactsIndex idx = ArchitectureFactsIndex.of(g);
        assertThat(idx.hub(g, "java.class:hub.Low").isHub()).isFalse();
        assertThat(idx.hub(g, "java.class:hub.N0").isHub()).isTrue();
    }

    // ===== helpers =====

    private static Artifact moduleNode(String id, String modulePath) {
        Evidence ev = new Evidence("test", "pom.xml", 1, 1, "s", "fixture", Confidence.EXACT);
        return new Artifact(id, "build.maven.module", modulePath, modulePath, modulePath, modulePath,
                modulePath, "pom.xml:1", Map.of(), "test", ReviewFixtures.GEN, List.of(ev));
    }

    private static Artifact plainClass(String id, String name) {
        Evidence ev = new Evidence("test", name + ".java", 1, 1, "s", "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", "root", name, "com.example." + name, name, name, name + ".java:1",
                Map.of(), "test", ReviewFixtures.GEN, List.of(ev));
    }

    private static Link dep(String from, String to) {
        Evidence ev = new Evidence("test", "pom.xml", 1, 1, "s", "fixture", Confidence.EXACT);
        return new Link("declares_dependency:" + from + "->" + to, from, to, "declares_dependency",
                Confidence.EXACT, "fixture", Map.of(), "test", ReviewFixtures.GEN, List.of(ev));
    }

    private static Link call(String from, String to) {
        Evidence ev = new Evidence("test", "C.java", 1, 1, "s", "fixture", Confidence.EXACT);
        return new Link("calls:" + from + "->" + to, from, to, "calls", Confidence.EXACT, "fixture",
                Map.of(), "test", ReviewFixtures.GEN, List.of(ev));
    }
}
