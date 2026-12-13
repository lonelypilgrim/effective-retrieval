package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 110 (US3, SC-004/SC-005/SC-006) — through the real {@code IndexingCoordinator} + ServiceLoader,
 * a hand-authored fixture mixing BDD-named tests (whose method maps to no production method but whose class
 * resolves to a unique production {@code java.class} → {@code HEURISTIC}), a convention-named test (resolves
 * to a unique {@code java.method} → {@code EXACT}), and one genuinely-unresolvable test proves:
 * (i) the total {@code tests} link count is STRICTLY GREATER than the method-only ({@code EXACT}) baseline;
 * (ii) the exact {@code EXACT}/{@code HEURISTIC} mix; (iii) {@code traverse class → tests} and
 * {@code traverse method → tests} both resolve; (iv) the {@code tests.production_target_unresolved} count
 * drops to exactly the one genuinely-unresolvable member. Generic, minimal hand-authored sources.
 */
class TestProductionLinkingRuntimeTest {

    @TempDir
    Path projectRoot;

    @Test
    void classFallbackRaisesTestLinkRecallAndStaysNavigableThroughTheRealCoordinator() throws IOException {
        // Production classes/methods (java-source).
        write("src/main/java/com/acme/PatientService.java",
                "package com.acme;\npublic class PatientService {\n  public void register() {}\n}\n");
        write("src/main/java/com/acme/OrderService.java",
                "package com.acme;\npublic class OrderService {\n  public void submit() {}\n}\n");
        write("src/main/java/com/acme/WidgetService.java",
                "package com.acme;\npublic class WidgetService {\n  public void save() {}\n}\n");
        // No production class/method for "Ghost" — the genuinely-unresolvable case.

        // Two BDD-named tests: method names map to NO production method, classes resolve to a unique
        // java.class → HEURISTIC class-level links.
        write("src/test/java/com/acme/PatientServiceTest.java",
                "package com.acme;\nimport org.junit.jupiter.api.Test;\n"
                        + "class PatientServiceTest {\n  @Test void shouldCreatePatient() {}\n}\n");
        write("src/test/java/com/acme/OrderServiceTest.java",
                "package com.acme;\nimport org.junit.jupiter.api.Test;\n"
                        + "class OrderServiceTest {\n  @Test void shouldPlaceOrder() {}\n}\n");
        // One convention-named test: testSave → save → unique java.method → EXACT.
        write("src/test/java/com/acme/WidgetServiceTest.java",
                "package com.acme;\nimport org.junit.jupiter.api.Test;\n"
                        + "class WidgetServiceTest {\n  @Test void testSave() {}\n}\n");
        // One genuinely-unresolvable test: GhostService has no production class AND no production method.
        write("src/test/java/com/acme/GhostServiceTest.java",
                "package com.acme;\nimport org.junit.jupiter.api.Test;\n"
                        + "class GhostServiceTest {\n  @Test void shouldHaunt() {}\n}\n");

        IndexingManifest manifest = indexManifest();
        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));

        // Gather every "tests" link via per-test linksFrom (bounded; no unbounded scan on the read side).
        List<Link> testsLinks = new ArrayList<>();
        for (var artifact : snapshot.artifacts()) {
            if (artifact.kind().equals("test.junit.method")) {
                for (Link link : snapshot.linksFrom(artifact.id())) {
                    if (link.type().equals("tests")) {
                        testsLinks.add(link);
                    }
                }
            }
        }
        long exactCount = testsLinks.stream().filter(l -> l.confidence() == Confidence.EXACT).count();
        long heuristicCount = testsLinks.stream().filter(l -> l.confidence() == Confidence.HEURISTIC).count();

        // (i) EXACT total = 2 HEURISTIC (BDD class-resolving) + 1 EXACT (convention method-resolving) = 3,
        //     STRICTLY GREATER than the method-only (EXACT) baseline of 1.
        assertThat(testsLinks).hasSize(3);
        assertThat(testsLinks.size()).isGreaterThan((int) exactCount); // recall rose beyond method-only
        // (ii) the EXACT EXACT/HEURISTIC mix.
        assertThat(exactCount).isEqualTo(1);
        assertThat(heuristicCount).isEqualTo(2);

        // (iii) traverse class → tests: the BDD test links to its production class (HEURISTIC).
        assertThat(testsLinksTo(snapshot, "java.class:com.acme.PatientService"))
                .extracting(Link::sourceId)
                .containsExactly("test.junit.method:com.acme.PatientServiceTest#shouldCreatePatient");
        assertThat(testsLinksTo(snapshot, "java.class:com.acme.PatientService"))
                .extracting(Link::confidence).containsExactly(Confidence.HEURISTIC);
        // traverse method → tests: the convention test links to its production method (EXACT).
        assertThat(testsLinksTo(snapshot, "java.method:com.acme.WidgetService#save()"))
                .extracting(Link::sourceId)
                .containsExactly("test.junit.method:com.acme.WidgetServiceTest#testSave");
        assertThat(testsLinksTo(snapshot, "java.method:com.acme.WidgetService#save()"))
                .extracting(Link::confidence).containsExactly(Confidence.EXACT);

        // the inverse test → service direction also resolves (the HEURISTIC coverage is navigable both ways).
        assertThat(linksFromOfType(snapshot,
                "test.junit.method:com.acme.OrderServiceTest#shouldPlaceOrder", "tests"))
                .extracting(Link::targetId).containsExactly("java.class:com.acme.OrderService");

        // (iv) the unresolved diagnostic count drops to EXACTLY the one genuinely-unresolvable member (Ghost);
        //      the two BDD class-resolving tests are NO LONGER counted as unresolved.
        long unresolvedCount = manifest.diagnostics().stream()
                .filter(d -> d.producer().equals("tests-junit"))
                .filter(d -> d.code().equals("tests.production_target_unresolved"))
                .count();
        assertThat(unresolvedCount).isEqualTo(1);
        assertThat(manifest.diagnostics().stream()
                .filter(d -> d.code().equals("tests.production_target_unresolved"))
                .flatMap(d -> d.affectedArtifactIds().stream()))
                .containsExactly("test.junit.method:com.acme.GhostServiceTest#shouldHaunt");
    }

    private static List<Link> testsLinksTo(GraphSnapshot snapshot, String targetId) {
        List<Link> result = new ArrayList<>();
        for (Link link : snapshot.linksTo(targetId)) {
            if (link.type().equals("tests")) {
                result.add(link);
            }
        }
        return result;
    }

    private static List<Link> linksFromOfType(GraphSnapshot snapshot, String sourceId, String type) {
        List<Link> result = new ArrayList<>();
        for (Link link : snapshot.linksFrom(sourceId)) {
            if (link.type().equals(type)) {
                result.add(link);
            }
        }
        return result;
    }

    private IndexingManifest indexManifest() {
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
