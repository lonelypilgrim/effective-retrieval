package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.cluster.ClusterPacket;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview;
import io.effective.retrieval.core.runtime.cluster.ClusterForArtifactRequest;
import io.effective.retrieval.core.runtime.cluster.DescribeClusterRequest;
import io.effective.retrieval.core.runtime.cluster.ListClustersRequest;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 203 (T005, US1) — the uniform, actionable not-indexed signal plus the distinct honest-zero
 * across the three cluster-reading surfaces, exercised end-to-end through the production composition
 * root ({@link RetrievalRuntimeFactory}). All assertions are exact per
 * {@code contracts/cluster-diagnostics.md}:
 *
 * <ul>
 *   <li>(a) {@code get_cluster_info} (all three modes) on a clustering-DISABLED index →
 *       {@code clustering.not_indexed} WARN with the byte-exact canonical recommendedAction.</li>
 *   <li>(b) {@code get_architecture} on a disabled index → {@code ClustersSummary.note ==
 *       "clustering.not_indexed"} AND a recommendedAction naming {@code pluginSettings.clustering.enabled}.</li>
 *   <li>(c) {@code describe_artifact_structure} on a disabled index → {@code clustering.not_indexed}
 *       INFO with the canonical recommendedAction.</li>
 *   <li>(d) honest-zero: a clustering-ENABLED index that yields zero clusters → {@code
 *       clustering.no_clusters} INFO and NOT {@code not_indexed}.</li>
 *   <li>(e) a clustering-ENABLED index with clusters → NEITHER code (no false positives).</li>
 * </ul>
 */
class ClusterNotIndexedDiagnosticContractTest {

    private static final String CANONICAL_RECOMMENDED_ACTION =
            "Enable clustering via pluginSettings.clustering.enabled=true and reindex.";

    // ===== (a)/(b)/(c): clustering-DISABLED index → uniform not-indexed signal =====

    @Test
    void getClusterInfoAllModesEmitNotIndexedWarnWithCanonicalAction(@TempDir Path projectRoot)
            throws IOException {
        RetrievalService service = disabledIndex(projectRoot);

        for (ClusterPacket packet : List.of(
                service.listClusters(ListClustersRequest.defaults()),
                service.describeCluster(DescribeClusterRequest.of("any-cluster")),
                service.clusterForArtifact(ClusterForArtifactRequest.of("java.class:com.acme.A")))) {
            Diagnostic notIndexed = onlyByCode(packet.diagnostics(), "clustering.not_indexed");
            assertThat(notIndexed.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(notIndexed.recommendedAction()).isEqualTo(CANONICAL_RECOMMENDED_ACTION);
            assertThat(notIndexed.producer()).isEqualTo("core-runtime");
            assertThat(packet.clusters()).isEmpty();
        }
    }

    @Test
    void getArchitectureCarriesStructuredActionableNotIndexedSignal(@TempDir Path projectRoot)
            throws IOException {
        RetrievalService service = disabledIndex(projectRoot);

        ArchitectureOverview.ClustersSummary clusters = service.getArchitecture().clusters();

        assertThat(clusters.note()).isEqualTo("clustering.not_indexed");
        assertThat(clusters.recommendedAction()).isEqualTo(CANONICAL_RECOMMENDED_ACTION);
        assertThat(clusters.recommendedAction()).contains("pluginSettings.clustering.enabled");
    }

    @Test
    void describeArtifactStructureCarriesNotIndexedInfo(@TempDir Path projectRoot) throws IOException {
        RetrievalService service = disabledIndex(projectRoot);
        String artifactId = "java.class:com.acme.A";

        ArtifactStructure structure = service.describeStructure(StructureRequest.of(artifactId));

        Diagnostic notIndexed = onlyByCode(structure.diagnostics(), "clustering.not_indexed");
        assertThat(notIndexed.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(notIndexed.recommendedAction()).isEqualTo(CANONICAL_RECOMMENDED_ACTION);
        assertThat(notIndexed.producer()).isEqualTo("core-runtime");
    }

    // ===== (d): clustering-ENABLED but zero clusters → honest-zero, NOT not-indexed =====

    @Test
    void enabledButZeroClustersEmitsHonestZeroNotNotIndexed(@TempDir Path projectRoot) throws IOException {
        // Two isolated classes with no calls between methods → no clusterable edges → zero clusters,
        // but the enabled pipeline STILL persists a snapshot (clusterCount == 0). D4 honest-zero path.
        write(projectRoot, "src/main/java/com/acme/Lonely.java",
                "package com.acme;\npublic class Lonely {\n    public int v() { return 1; }\n}\n");
        write(projectRoot, "src/main/java/com/acme/Solo.java",
                "package com.acme;\npublic class Solo {\n    public int w() { return 2; }\n}\n");
        Files.writeString(projectRoot.resolve("retrieval-profile.yml"),
                "pluginSettings:\n  clustering:\n    enabled: true\n");
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.indexProject(projectRoot);

        ClusterPacket list = service.listClusters(ListClustersRequest.defaults());

        Diagnostic honestZero = onlyByCode(list.diagnostics(), "clustering.no_clusters");
        assertThat(honestZero.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(byCode(list.diagnostics(), "clustering.not_indexed")).isEmpty();
        assertThat(list.clusters()).isEmpty();
    }

    // ===== (e): clustering-ENABLED with clusters → neither code (no false positives) =====

    @Test
    void enabledWithClustersEmitsNeitherCode(@TempDir Path projectRoot) throws IOException {
        ClusterRegressionGateFixture.write(projectRoot);
        Files.writeString(projectRoot.resolve("retrieval-profile.yml"),
                "pluginSettings:\n  clustering:\n    enabled: true\n");
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.indexProject(projectRoot);

        ClusterPacket list = service.listClusters(ListClustersRequest.defaults());

        assertThat(byCode(list.diagnostics(), "clustering.not_indexed")).isEmpty();
        assertThat(byCode(list.diagnostics(), "clustering.no_clusters")).isEmpty();
        assertThat(list.clusters()).isNotEmpty();
    }

    // ===== helpers =====

    private static RetrievalService disabledIndex(Path projectRoot) throws IOException {
        // Default index — clustering opt-in defaults false → no cluster snapshot is written.
        write(projectRoot, "src/main/java/com/acme/A.java",
                "package com.acme;\npublic class A {\n    public int a() { return 1; }\n}\n");
        write(projectRoot, "src/main/java/com/acme/B.java",
                "package com.acme;\npublic class B {\n    public int b() { return 2; }\n}\n");
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.indexProject(projectRoot);
        return service;
    }

    private static List<Diagnostic> byCode(List<Diagnostic> diagnostics, String code) {
        return diagnostics.stream().filter(d -> code.equals(d.code())).toList();
    }

    private static Diagnostic onlyByCode(List<Diagnostic> diagnostics, String code) {
        List<Diagnostic> hits = byCode(diagnostics, code);
        assertThat(hits).as("exactly one " + code).hasSize(1);
        return hits.get(0);
    }

    private static void write(Path projectRoot, String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
