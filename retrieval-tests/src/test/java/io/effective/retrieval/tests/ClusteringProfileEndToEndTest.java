package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 159 (T016, US3, FR-008/FR-010) — profile wiring proven end-to-end through the production
 * composition root ({@link RetrievalRuntimeFactory}). A profile selecting {@code algorithm: wcc}
 * clusters with WCC; a profile with a malformed {@code gamma} TYPE emits exactly one
 * {@code clustering.malformed_settings} WARN and STILL clusters (with the default γ).
 */
class ClusteringProfileEndToEndTest {

    @Test
    void wccAlgorithmProfileClustersEndToEnd(@TempDir Path projectRoot) throws IOException {
        writeLinkedJavaFixture(projectRoot);
        Files.writeString(projectRoot.resolve("retrieval-profile.yml"),
                "pluginSettings:\n  clustering:\n    enabled: true\n    algorithm: wcc\n");

        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.indexProject(projectRoot);

        // a cluster snapshot was produced (WCC ran) and there is no malformed/fallback noise
        assertThat(Files.exists(IndexingCoordinator.clusterSnapshotPath(projectRoot))).isTrue();
        List<Diagnostic> diagnostics = manifestDiagnostics(projectRoot);
        assertThat(byCode(diagnostics, "clustering.malformed_settings")).isEmpty();
        assertThat(byCode(diagnostics, "clustering.algorithm_fallback")).isEmpty();
        assertThat(byCode(diagnostics, "clustering.leiden_run"))
                .as("the wcc path must NOT emit a leiden_run diagnostic")
                .isEmpty();
    }

    @Test
    void leidenAlgorithmProfileEmitsLeidenRun(@TempDir Path projectRoot) throws IOException {
        writeLinkedJavaFixture(projectRoot);
        Files.writeString(projectRoot.resolve("retrieval-profile.yml"),
                "pluginSettings:\n  clustering:\n    enabled: true\n    algorithm: leiden\n");

        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.indexProject(projectRoot);

        assertThat(Files.exists(IndexingCoordinator.clusterSnapshotPath(projectRoot))).isTrue();
        List<Diagnostic> diagnostics = manifestDiagnostics(projectRoot);
        assertThat(byCode(diagnostics, "clustering.leiden_run"))
                .as("the default leiden path emits exactly one leiden_run summary")
                .hasSize(1);
    }

    @Test
    void malformedGammaTypeWarnsAndStillClustersWithDefault(@TempDir Path projectRoot) throws IOException {
        writeLinkedJavaFixture(projectRoot);
        // gamma as a string is the wrong TYPE → one clustering.malformed_settings WARN, default γ used.
        Files.writeString(projectRoot.resolve("retrieval-profile.yml"),
                "pluginSettings:\n  clustering:\n    enabled: true\n    gamma: \"not-a-number\"\n");

        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.indexProject(projectRoot);

        // clustering still produced a snapshot (degraded safely to the default γ)
        assertThat(Files.exists(IndexingCoordinator.clusterSnapshotPath(projectRoot))).isTrue();

        List<Diagnostic> malformed = byCode(manifestDiagnostics(projectRoot), "clustering.malformed_settings");
        assertThat(malformed).hasSize(1);
        assertThat(malformed.get(0).details())
                .containsEntry("key", "pluginSettings.clustering.gamma")
                .containsEntry("observedType", "String");
    }

    private static List<Diagnostic> manifestDiagnostics(Path projectRoot) {
        IndexingManifest manifest = new IndexingManifestStore()
                .load(IndexingCoordinator.manifestPath(projectRoot)).orElseThrow();
        return manifest.diagnostics();
    }

    private static List<Diagnostic> byCode(List<Diagnostic> diagnostics, String code) {
        return diagnostics.stream().filter(d -> code.equals(d.code())).toList();
    }

    private static void writeLinkedJavaFixture(Path projectRoot) throws IOException {
        write(projectRoot, "src/main/java/com/acme/Repo.java",
                "package com.acme;\npublic class Repo {\n    public String load() { return \"x\"; }\n}\n");
        write(projectRoot, "src/main/java/com/acme/Service.java",
                "package com.acme;\npublic class Service {\n    private final Repo repo = new Repo();\n"
                        + "    public String run() { return repo.load(); }\n}\n");
    }

    private static void write(Path projectRoot, String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
