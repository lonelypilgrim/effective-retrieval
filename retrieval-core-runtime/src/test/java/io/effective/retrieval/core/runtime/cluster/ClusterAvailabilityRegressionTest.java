package io.effective.retrieval.core.runtime.cluster;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.cluster.ClusterPacket;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.StructureFollowup;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Public compatibility regressions for malformed legacy cluster state. The core index is real;
 * the legacy cluster pair is deliberately hand-authored. New-format producer and transport
 * coverage belongs to the separate persistence/MCP/CLI contract tests.
 */
class ClusterAvailabilityRegressionTest {
    private static final String CONTROLLER = "java.class:com.example.OrderController";
    private static final String SERVICE = "java.class:com.example.OrderService";
    private static final String TABLE = "db.table:ORDERS";
    private static final String CLUSTER = "cluster:orders";
    private static final String ENABLE_ADVICE =
            "Enable clustering via pluginSettings.clustering.enabled=true and reindex.";

    @TempDir
    Path projectRoot;

    @ParameterizedTest(name = "{0} rejects malformed {1}")
    @CsvSource({
            "list, cluster-snapshot.json", "describe, cluster-snapshot.json",
            "for-artifact, cluster-snapshot.json", "list, cluster-lineage.json",
            "describe, cluster-lineage.json", "for-artifact, cluster-lineage.json"
    })
    void allClusterModesReportLoadErrorInsteadOfAbsence(String mode, String damagedFile) throws Exception {
        RetrievalService service = indexedWithLegacyCluster();
        try {
            String generation = service.status().artifactGenerationId();
            ClusterPacket valid = clusterPacket(service, mode);
            assertThat(valid.diagnostics()).noneMatch(d -> d.code().equals("clustering.not_indexed"));
            if (mode.equals("list")) {
                assertThat(valid.clusters()).hasSize(1);
            } else {
                assertThat(valid.cluster()).isNotNull();
                assertThat(valid.cluster().id()).isEqualTo(CLUSTER);
            }
            corrupt(damagedFile);

            ClusterPacket unavailable = clusterPacket(service, mode);

            assertLoadError(unavailable.diagnostics(), generation);
            assertThat(unavailable.cluster()).isNull();
            assertThat(unavailable.summary()).isNull();
            assertThat(unavailable.clusters()).isEmpty();
            assertThat(unavailable.members()).isEmpty();
            assertThat(unavailable.lineage()).isEmpty();
            assertThat(unavailable.nextCursor()).isNull();
            assertThat(unavailable.followupHandles()).isEmpty();
            assertThat(service.getArtifact(CONTROLLER)).isPresent();
        } finally {
            service.release();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"cluster-snapshot.json", "cluster-lineage.json"})
    void architectureRetainsEveryNonclusterFieldWhenLegacyStateIsMalformed(String damagedFile)
            throws Exception {
        RetrievalService service = indexedWithLegacyCluster();
        try {
            ArchitectureOverview before = service.getArchitecture();
            assertThat(before.status()).isEqualTo("ok");
            assertThat(before.totals().artifactCount()).isEqualTo(3);
            assertThat(before.totals().graphLinkCount()).isEqualTo(2);
            assertThat(before.clusters().clusterCount()).isEqualTo(1);
            corrupt(damagedFile);

            ArchitectureOverview unavailable = service.getArchitecture();

            assertThat(unavailable).usingRecursiveComparison().ignoringFields("clusters").isEqualTo(before);
            assertThat(unavailable.clusters().note()).isEqualTo("clustering.load_error");
            assertThat(unavailable.clusters().top()).isEmpty();
            assertRecoveryAdvice(unavailable.clusters().recommendedAction());
        } finally {
            service.release();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"cluster-snapshot.json", "cluster-lineage.json"})
    void structureRetainsNonclusterFactsAndDropsUnavailableClusterFollowup(String damagedFile)
            throws Exception {
        RetrievalService service = indexedWithLegacyCluster();
        try {
            ArtifactStructure before = service.describeStructure(StructureRequest.of(CONTROLLER));
            assertThat(before.artifact()).isNotNull();
            assertThat(before.relationships()).hasSize(1);
            assertThat(before.followupHandles()).contains(
                    new StructureFollowup("FETCH_CLUSTER", Map.of("artifactId", CONTROLLER)));
            corrupt(damagedFile);

            ArtifactStructure unavailable = service.describeStructure(StructureRequest.of(CONTROLLER));

            assertThat(unavailable).usingRecursiveComparison()
                    .ignoringFields("diagnostics", "followupHandles").isEqualTo(before);
            assertThat(nonclusterDiagnostics(unavailable.diagnostics()))
                    .containsExactlyElementsOf(nonclusterDiagnostics(before.diagnostics()));
            assertThat(unavailable.followupHandles()).containsExactlyElementsOf(before.followupHandles()
                    .stream().filter(followup -> !followup.kind().equals("FETCH_CLUSTER")).toList());
            assertLoadError(unavailable.diagnostics(), before.generation());
        } finally {
            service.release();
        }
    }

    private static ClusterPacket clusterPacket(RetrievalService service, String mode) {
        return switch (mode) {
            case "list" -> service.listClusters(ListClustersRequest.defaults());
            case "describe" -> service.describeCluster(DescribeClusterRequest.of(CLUSTER));
            case "for-artifact" -> service.clusterForArtifact(ClusterForArtifactRequest.of(CONTROLLER));
            default -> throw new IllegalArgumentException("Unknown fixture mode: " + mode);
        };
    }

    private static void assertLoadError(List<Diagnostic> diagnostics, String generation) {
        assertThat(diagnostics).extracting(Diagnostic::code)
                .doesNotContain("clustering.not_indexed", "clustering.no_clusters");
        List<Diagnostic> errors = diagnostics.stream()
                .filter(d -> d.code().equals("clustering.load_error")).toList();
        assertThat(errors).as("one explicit cluster availability diagnostic").hasSize(1);
        Diagnostic error = errors.getFirst();
        assertThat(error.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(error.producer()).isEqualTo("core-runtime");
        assertThat(error.generationId()).isEqualTo(generation);
        assertRecoveryAdvice(error.recommendedAction());
        assertThat(diagnostics).extracting(Diagnostic::recommendedAction).doesNotContain(ENABLE_ADVICE);
    }

    private static void assertRecoveryAdvice(String action) {
        assertThat(action).isNotBlank().isNotEqualTo(ENABLE_ADVICE);
        assertThat(action.toLowerCase(Locale.ROOT)).doesNotStartWith("enable clustering");
    }

    private static List<Diagnostic> nonclusterDiagnostics(List<Diagnostic> diagnostics) {
        return diagnostics.stream().filter(d -> !d.code().startsWith("clustering.")).toList();
    }

    private void corrupt(String damagedFile) throws IOException {
        Files.writeString(IndexingCoordinator.workspacePath(projectRoot).resolve(damagedFile), "{");
    }

    private RetrievalService indexedWithLegacyCluster() throws IOException {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifests = new IndexingManifestStore();
        IndexingCoordinator coordinator = new IndexingCoordinator(lucene, graphStore, manifests,
                List.of(fixturePlugin()));
        RetrievalService service = new RetrievalService(coordinator, lucene, new GraphTraversalService(),
                graphStore, manifests, projectRoot);
        try {
            // No enabled profile or cluster step: normal core publication, clustering defaults OFF.
            String generation = coordinator.index(projectRoot).generationId();
            Path workspace = IndexingCoordinator.workspacePath(projectRoot);
            assertThat(workspace.resolve("cluster-snapshot.json")).doesNotExist();
            assertThat(workspace.resolve("cluster-lineage.json")).doesNotExist();
            List<String> members = List.of(CONTROLLER, SERVICE, TABLE);
            ClusterRecord cluster = new ClusterRecord(CLUSTER, "orders-stable", "Orders", members,
                    List.of(), List.of(CONTROLLER), Map.of("java.class", 2, "db.table", 1),
                    List.of("orders"), List.of("ORDERS"), List.of(), List.of(), List.of(),
                    "orders-members", generation, List.of());
            ClusterSnapshot snapshot = new ClusterSnapshot("cluster-snapshot.v1", generation, 1, 3,
                    List.of(cluster), Map.of(
                            CONTROLLER, new ClusterMembership(CONTROLLER, CLUSTER, List.of(), 1.0),
                            SERVICE, new ClusterMembership(SERVICE, CLUSTER, List.of(), 1.0),
                            TABLE, new ClusterMembership(TABLE, CLUSTER, List.of(), 1.0)));
            // Write only the legacy pair: using ClusterPersistence.save would migrate this fixture
            // to the new transaction format when the implementation changes.
            ObjectMapper mapper = new ObjectMapper();
            mapper.writeValue(workspace.resolve("cluster-snapshot.json").toFile(), snapshot);
            mapper.writeValue(workspace.resolve("cluster-lineage.json").toFile(),
                    Map.of("generationId", generation, "entries", List.of()));
            return service;
        } catch (IOException | RuntimeException | Error failure) {
            service.release();
            throw failure;
        }
    }

    private static RetrievalPlugin fixturePlugin() {
        List<Artifact> artifacts = List.of(artifact(CONTROLLER), artifact(SERVICE), artifact(TABLE));
        List<Link> links = List.of(link(CONTROLLER, SERVICE, "calls"), link(SERVICE, TABLE, "reads"));
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("test-plugin", "1.0", List.of(), List.of(),
                        List.of("java.class", "db.table"), List.of("calls", "reads"),
                        List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, context) -> artifacts);
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of(context -> links);
            }
        };
    }

    private static Artifact artifact(String id) {
        String kind = id.substring(0, id.indexOf(':'));
        String qualifiedName = id.substring(id.indexOf(':') + 1);
        String name = qualifiedName.substring(qualifiedName.lastIndexOf('.') + 1);
        return new Artifact(id, kind, "test-module", name, qualifiedName, "summary " + name,
                name + " " + qualifiedName, "Test.java:1", Map.of(), "test-producer", "fixture-generation",
                List.of(evidence(name)));
    }

    private static Link link(String source, String target, String type) {
        return new Link("link:" + source + ":" + type + ":" + target, source, target, type,
                Confidence.INFERRED, type, Map.of(), "test-producer", "fixture-generation",
                List.of(evidence(type)));
    }

    private static Evidence evidence(String excerpt) {
        return new Evidence("test-producer", "Test.java", 1, 1, excerpt, "fixture", Confidence.EXACT);
    }
}
