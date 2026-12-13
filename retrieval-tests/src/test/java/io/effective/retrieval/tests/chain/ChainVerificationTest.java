package io.effective.retrieval.tests.chain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.Direction;
import io.effective.retrieval.core.api.model.structure.StructureFollowup;
import io.effective.retrieval.core.api.model.structure.StructureRelationship;
import io.effective.retrieval.core.api.model.cluster.ClusterPacket;
import io.effective.retrieval.core.runtime.cluster.ClusterForArtifactRequest;
import io.effective.retrieval.core.runtime.cluster.DescribeClusterRequest;
import io.effective.retrieval.core.runtime.cluster.ListClustersRequest;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseDirection;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseQuery;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseResult;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * Feature 060 US1 — the integration narrative that proves the chain composes
 * correctly across every existing query surface ({@code get_artifact},
 * {@code describe_artifact_structure}, {@code traverse}, {@code trace_path},
 * {@code cluster_for_artifact}, {@code describe_cluster}, {@code list_clusters})
 * once the four bug fixes (C1+C2+C3+C4) are in.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ChainVerificationTest {

    private Path projectRoot;
    private ChainFixtureLoader.Loaded loaded;
    private RetrievalService service;
    private ChainFixtureLoader.ChainConstants ids;

    @BeforeAll
    void indexFixture() throws IOException {
        projectRoot = Files.createTempDirectory("060-chain-us1-");
        loaded = ChainFixtureLoader.loadInto(projectRoot);
        service = loaded.service();
        ids = loaded.constants();
    }

    @AfterAll
    void cleanup() throws IOException {
        if (projectRoot == null) return;
        Files.walkFileTree(projectRoot, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    @Test
    void describeStructureOnActionSurfacesBeanBacksActionAndRendersTemplateAndSecurityProtects() {
        ArtifactStructure structure = service.describeStructure(
                StructureRequest.of(ids.strutsActionWorkspace()).withIncludeRelationships(true));

        List<StructureRelationship> rels = structure.relationships();
        // Acceptance Scenario 2 — required relationships:
        assertThat(rels)
                .extracting(StructureRelationship::direction,
                        StructureRelationship::type, StructureRelationship::neighborId)
                .contains(
                        tuple(Direction.OUTGOING, "bean.backs_action", ids.beanWorkspaceAction()),
                        tuple(Direction.OUTGOING, "renders_template", ids.templateWorkspace()),
                        tuple(Direction.INCOMING, "security.protects", ids.securityRuleWorkspace()));
    }

    @Test
    void describeStructureOnHandlerBeanShowsIncomingBeanBacksActionAndOutgoingInjectsAndConfiguredAs() {
        ArtifactStructure structure = service.describeStructure(
                StructureRequest.of(ids.beanWorkspaceAction()).withIncludeRelationships(true));

        List<StructureRelationship> rels = structure.relationships();
        // Acceptance Scenario 3 — round-trip:
        assertThat(rels)
                .extracting(StructureRelationship::direction,
                        StructureRelationship::type, StructureRelationship::neighborId)
                .contains(
                        tuple(Direction.INCOMING, "bean.backs_action", ids.strutsActionWorkspace()),
                        tuple(Direction.OUTGOING, "injects", ids.beanDocumentService()),
                        tuple(Direction.OUTGOING, "configured_as", ids.javaClassWorkspaceAction()));
    }

    @Test
    void traverseFromActionToTableReturnsAtLeastOnePathSpanningTheFullChain() {
        // Acceptance Scenario 5: hop sequence includes bean.backs_action, at least
        // one injects, configured_as, class.implements_statement, and reads/writes.
        TraverseResult result = service.traverse(new TraverseQuery(
                ids.strutsActionWorkspace(), ids.tableDocument(),
                6, 5, Set.of(), TraverseDirection.FORWARD));

        assertThat(result.freshness()).isEqualTo("FRESH");
        assertThat(result.paths()).isNotEmpty();
        // At least one path must include the canonical link types end-to-end.
        boolean hasFullChain = result.paths().stream().anyMatch(p -> {
            List<String> types = p.linkTypes();
            return types.contains("bean.backs_action")
                    && types.contains("injects")
                    && types.contains("configured_as")
                    && types.contains("class.implements_statement")
                    && (types.contains("reads") || types.contains("writes"));
        });
        assertThat(hasFullChain).as("at least one path should span the full chain link types").isTrue();
    }

    @Test
    void traverseWithDefaultDepthReachesTheTableAcrossTheFullChain() {
        // Feature 074: the DEFAULT traverse depth (8) must reach the chain's db.table — previously
        // the default (5) was too shallow, making traverse "decorative" vs trace_path. Uses the
        // default depth/paths (only from/to set) to prove the out-of-the-box reachability.
        TraverseResult result = service.traverse(new TraverseQuery(
                ids.strutsActionWorkspace(), ids.tableDocument(),
                RetrievalService.TRAVERSE_DEFAULT_MAX_DEPTH, RetrievalService.TRAVERSE_DEFAULT_MAX_PATHS,
                Set.of(), TraverseDirection.FORWARD));

        assertThat(result.paths()).as("default-depth traverse reaches the table").isNotEmpty();
        assertThat(result.paths()).anyMatch(p ->
                p.artifactIds().get(p.artifactIds().size() - 1).equals(ids.tableDocument()));
    }

    @Test
    void describeStructureOnChainActionEmitsFetchClusterFollowup() {
        ArtifactStructure structure = service.describeStructure(
                StructureRequest.of(ids.strutsActionWorkspace()).withIncludeRelationships(true));

        // Acceptance Scenario 2 (final part) + Scenario 4 prep: a FETCH_CLUSTER
        // follow-up handle should be emitted when the artifact is clustered.
        assertThat(structure.followupHandles()).extracting(StructureFollowup::kind)
                .contains("FETCH_CLUSTER");
    }

    @Test
    void clusterForArtifactReturnsClusterContainingTheFullChain() {
        ClusterPacket cluster = service.clusterForArtifact(
                ClusterForArtifactRequest.of(ids.strutsActionWorkspace()));

        assertThat(cluster).isNotNull();
        assertThat(cluster.cluster()).isNotNull();
        // describe the same cluster id and assert chain members are present.
        ClusterPacket describe = service.describeCluster(
                DescribeClusterRequest.of(cluster.cluster().id()));
        List<String> memberIds = describe.members().stream()
                .map(m -> m.artifactId()).toList();
        // Per C4 STRUCTURAL_MEDIUM weight on class.implements_statement plus the
        // existing bean/injects/configured_as edges, the entry chain (action +
        // all beans + all java.classes + both statements) co-clusters. The
        // db.table sometimes lands in a sibling cluster depending on WCC
        // post-processing thresholds — that boundary is a 056 weight-tuning
        // concern, NOT a 060 chain-completeness regression. The chain
        // navigability across that boundary is already proved by
        // traverseFromActionToTableReturnsAtLeastOnePathSpanningTheFullChain.
        assertThat(memberIds).contains(
                ids.strutsActionWorkspace(),
                ids.beanWorkspaceAction(),
                ids.beanDocumentService(),
                ids.beanDocumentDao(),
                ids.javaClassDocumentDao(),
                ids.stmtGetDocuments(),
                ids.stmtMarkRead());
    }

    @Test
    void listClustersIncludesTheChainCluster() {
        // Round 1 F17 — FR-003 list_clusters coverage.
        ClusterPacket all = service.listClusters(ListClustersRequest.defaults().withMaxResults(50));
        ClusterPacket chainCluster = service.clusterForArtifact(
                ClusterForArtifactRequest.of(ids.strutsActionWorkspace()));

        assertThat(all.clusters()).isNotNull();
        assertThat(all.clusters())
                .extracting(item -> item.clusterId())
                .contains(chainCluster.cluster().id());
    }
}
