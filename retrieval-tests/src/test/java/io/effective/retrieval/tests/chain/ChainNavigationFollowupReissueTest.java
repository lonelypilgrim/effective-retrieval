package io.effective.retrieval.tests.chain;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.cluster.ClusterPacket;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.StructureFollowup;
import io.effective.retrieval.core.runtime.cluster.ClusterForArtifactRequest;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * Feature 060 US1 (research R7) — follow-up handles surfaced in chain context
 * re-issue deterministically against their target tools.
 *
 * <p>Scope: the FETCH_CLUSTER handle from
 * {@code describe_artifact_structure(chainAction)} re-issues
 * deterministically against {@code cluster_for_artifact} and yields the same
 * cluster id across successive calls. CONTINUE_SECTION + CONTINUE_MEMBERS
 * forced-pagination scenarios are documented but not exercised here — the
 * chain fixture is small enough that no truncation occurs at default bounds,
 * and forcing truncation would require synthetic micro-bounds that don't
 * exercise the chain-narrative value.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ChainNavigationFollowupReissueTest {

    private Path projectRoot;
    private ChainFixtureLoader.Loaded loaded;
    private RetrievalService service;
    private ChainFixtureLoader.ChainConstants ids;

    @BeforeAll
    void indexFixture() throws IOException {
        projectRoot = Files.createTempDirectory("060-chain-followup-");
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
    void fetchClusterHandleReissuesDeterministicallyAgainstClusterForArtifact() {
        // First call to describe_artifact_structure surfaces a FETCH_CLUSTER handle.
        ArtifactStructure structure = service.describeStructure(
                StructureRequest.of(ids.strutsActionWorkspace()).withIncludeRelationships(true));
        StructureFollowup fetchCluster = structure.followupHandles().stream()
                .filter(f -> "FETCH_CLUSTER".equals(f.kind()))
                .findFirst().orElseThrow(() ->
                        new AssertionError("describe_artifact_structure must surface FETCH_CLUSTER for the chain action"));

        Object targetArtifactId = fetchCluster.params().get("artifactId");
        assertThat(targetArtifactId)
                .as("FETCH_CLUSTER handle MUST carry the source artifact id as a re-query parameter")
                .isEqualTo(ids.strutsActionWorkspace());

        // Re-issue three times; the cluster id MUST be the same on every call.
        String clusterIdCallA = service.clusterForArtifact(
                ClusterForArtifactRequest.of((String) targetArtifactId)).cluster().id();
        String clusterIdCallB = service.clusterForArtifact(
                ClusterForArtifactRequest.of((String) targetArtifactId)).cluster().id();
        String clusterIdCallC = service.clusterForArtifact(
                ClusterForArtifactRequest.of((String) targetArtifactId)).cluster().id();

        assertThat(clusterIdCallA).isEqualTo(clusterIdCallB).isEqualTo(clusterIdCallC).isNotBlank();
    }

    @Test
    void describeStructureReissuedWithSameInputProducesSameFollowupHandle() {
        // Determinism on the describe side itself: same input → same handle.
        StructureFollowup firstCall = service.describeStructure(
                        StructureRequest.of(ids.strutsActionWorkspace()).withIncludeRelationships(true))
                .followupHandles().stream().filter(f -> "FETCH_CLUSTER".equals(f.kind()))
                .findFirst().orElseThrow();
        StructureFollowup secondCall = service.describeStructure(
                        StructureRequest.of(ids.strutsActionWorkspace()).withIncludeRelationships(true))
                .followupHandles().stream().filter(f -> "FETCH_CLUSTER".equals(f.kind()))
                .findFirst().orElseThrow();

        // Deterministic handles per FR-058: same input MUST yield identical params.
        assertThat(secondCall.kind()).isEqualTo(firstCall.kind());
        assertThat(secondCall.params()).isEqualTo(firstCall.params());
    }

    @Test
    void clusterForArtifactRoundTripsThroughFetchClusterHandleAndYieldsTheSameClusterAsDirectQuery() {
        // FETCH_CLUSTER's contract: re-issuing it MUST be equivalent to calling
        // cluster_for_artifact directly with the same artifact id.
        ClusterPacket direct = service.clusterForArtifact(
                ClusterForArtifactRequest.of(ids.strutsActionWorkspace()));
        ArtifactStructure structure = service.describeStructure(
                StructureRequest.of(ids.strutsActionWorkspace()).withIncludeRelationships(true));
        StructureFollowup fetchCluster = structure.followupHandles().stream()
                .filter(f -> "FETCH_CLUSTER".equals(f.kind()))
                .findFirst().orElseThrow();
        ClusterPacket viaHandle = service.clusterForArtifact(
                ClusterForArtifactRequest.of((String) fetchCluster.params().get("artifactId")));

        assertThat(viaHandle.cluster().id()).isEqualTo(direct.cluster().id());
    }
}
