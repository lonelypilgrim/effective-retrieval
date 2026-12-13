package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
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
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 103 (SC-001 / SC-004) — through the real IndexingCoordinator, a profile that configures two
 * {@code java.test} roots makes tests-junit index JUnit methods from BOTH roots (not the single
 * hardcoded {@code src/test/java}); the conventional root-level decoy is NOT indexed (replace-not-merge);
 * and the {@code tests} link still resolves from a configured-root test method to its production target.
 * Generic — neutral module names, no project-specific layout.
 */
class JUnitMultiRootIndexingRuntimeTest {

    @TempDir
    Path projectRoot;

    @Test
    void indexesJUnitTestsFromAllConfiguredJavaTestRootsAndLinksResolve() throws IOException {
        // Production methods so the tests-junit "tests" link has a target (java.method) to resolve to.
        write("api/src/main/java/com/acme/api/ApiService.java",
                "package com.acme.api;\npublic class ApiService {\n  public void handleApi() {}\n}\n");
        write("web/src/main/java/com/acme/web/WebController.java",
                "package com.acme.web;\npublic class WebController {\n  public void handleWeb() {}\n}\n");
        // One test per configured module test root; method name matches the production method by
        // convention (handleApi → handleApi) so the tests link resolves.
        write("api/src/test/java/com/acme/api/ApiServiceTest.java",
                "package com.acme.api;\nimport org.junit.jupiter.api.Test;\n"
                        + "class ApiServiceTest {\n  @Test void handleApi() {}\n}\n");
        write("web/src/test/java/com/acme/web/WebControllerTest.java",
                "package com.acme.web;\nimport org.junit.jupiter.api.Test;\n"
                        + "class WebControllerTest {\n  @Test void handleWeb() {}\n}\n");
        // A conventional root-level test that must NOT be indexed once java.test is configured.
        write("src/test/java/com/acme/decoy/DecoyTest.java",
                "package com.acme.decoy;\nimport org.junit.jupiter.api.Test;\n"
                        + "class DecoyTest {\n  @Test void decoy() {}\n}\n");
        write("retrieval-profile.yml",
                "sourceRoots:\n"
                        + "  java.source: [ api/src/main/java, web/src/main/java ]\n"
                        + "  java.test: [ api/src/test/java, web/src/test/java ]\n");

        IndexingManifest manifest = indexManifest();
        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));

        // SC-001: test methods from BOTH configured roots are indexed.
        assertThat(snapshot.artifacts()).extracting(Artifact::id)
                .contains("test.junit.method:com.acme.api.ApiServiceTest#handleApi",
                        "test.junit.method:com.acme.web.WebControllerTest#handleWeb")
                // replace-not-merge: the conventional root-level decoy is NOT indexed.
                .noneMatch(id -> id.contains("DecoyTest"));

        // SC-004: the tests link still resolves from a configured-root test to its production target.
        assertThat(snapshot.linksFrom("test.junit.method:com.acme.api.ApiServiceTest#handleApi"))
                .extracting(Link::type).contains("tests");
        assertThat(snapshot.linksFrom("test.junit.method:com.acme.api.ApiServiceTest#handleApi"))
                .extracting(Link::targetId)
                .anyMatch(id -> id.contains("com.acme.api.ApiService") && id.contains("handleApi"));

        // The override is reported with origin=profile, and no tests-junit test-root diagnostic fires
        // (both configured roots yielded tests).
        assertThat(manifest.profileRoots()).containsEntry("java.test",
                List.of("api/src/test/java", "web/src/test/java"));
        assertThat(manifest.diagnostics())
                .filteredOn(d -> d.producer().equals("tests-junit"))
                .extracting(d -> d.code())
                .doesNotContain("tests.test_roots_empty", "profile.source_root_fallback");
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

    /**
     * Feature 349 (rule 52, SC-002, TQ-007) — a Gradle module with a {@code src/test/java} and NO
     * explicit profile yields an EXTRACTED JUnit method.
     *
     * <p><b>This is the extraction pair, not the FR-010 guard.</b> Asserting that a {@code java.test}
     * root resolves would satisfy neither TQ-007 nor SC-002's method-count half: a root-only
     * assertion stays green while extraction produces nothing, which is exactly the shape of the
     * `testMethodCount: 0` defect this feature exists to fix. FR-010 itself is guarded by the ORIGIN
     * assertions in the detector tests, because after the complement lands a `src/test/java` resolves
     * as `java.test` either way — only the origin distinguishes who found it.
     */
    @Test
    void aGradleModuleWithNoProfileYieldsAnExtractedJUnitMethodNotJustAResolvedRoot()
            throws IOException {
        write("settings.gradle", "include \"svc\"\n");
        write("svc/build.gradle", "plugins { id 'java' }\n");
        write("svc/src/main/java/com/acme/svc/Service.java",
                "package com.acme.svc;\npublic class Service {\n  public void handle() {}\n}\n");
        write("svc/src/test/java/com/acme/svc/ServiceTest.java",
                "package com.acme.svc;\nimport org.junit.jupiter.api.Test;\n"
                        + "class ServiceTest {\n  @Test void handle() {}\n}\n");

        IndexingManifest manifest = indexManifest();
        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));

        // The method is EXTRACTED. Before feature 349 no java.test root was ever inferred outside
        // Maven, so tests-junit fell back to walking a top-level src/test/java that does not exist
        // here — fineract's shape exactly, and its measured testMethodCount of 0.
        assertThat(snapshot.artifacts()).extracting(Artifact::id)
                .contains("test.junit.method:com.acme.svc.ServiceTest#handle");
        assertThat(manifest.kindCounts()).containsEntry("test.junit.method", 1);

        // And the root that made it reachable was inferred, not configured — there is no profile.
        assertThat(manifest.profileRoots().get("java.test")).contains("svc/src/test/java");
    }
}
