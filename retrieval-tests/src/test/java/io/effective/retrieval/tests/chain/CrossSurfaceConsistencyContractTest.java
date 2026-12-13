package io.effective.retrieval.tests.chain;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Optional;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * Feature 060 US5 — every surface that exposes a chain artifact agrees on its
 * identity tuple ({@code id}, {@code kind}, {@code name}, {@code sourceLocation}).
 * Implemented per research R6 via {@link SoftAssertions} so all drifts surface
 * in one failure rather than one-at-a-time.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CrossSurfaceConsistencyContractTest {

    private Path projectRoot;
    private ChainFixtureLoader.Loaded loaded;
    private RetrievalService service;
    private ChainFixtureLoader.ChainConstants ids;

    @BeforeAll
    void indexFixture() throws IOException {
        projectRoot = Files.createTempDirectory("060-chain-us5-");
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
    void identityAgreesAcrossGetArtifactAndDescribeStructureForEveryChainArtifact() {
        SoftAssertions soft = new SoftAssertions();
        for (String id : ids.all()) {
            Optional<Artifact> viaGet = service.getArtifact(id);
            soft.assertThat(viaGet).as("%s missing from get_artifact", id).isPresent();
            if (viaGet.isEmpty()) continue;

            ArtifactStructure structure = service.describeStructure(StructureRequest.of(id));
            soft.assertThat(structure.artifact()).as("%s missing from describe_structure", id).isNotNull();
            if (structure.artifact() == null) continue;

            Artifact a = viaGet.get();
            soft.assertThat(structure.artifact().id())
                    .as("%s id should agree across get_artifact and describe_structure", id)
                    .isEqualTo(a.id());
            soft.assertThat(structure.artifact().kind())
                    .as("%s kind should agree across surfaces", id)
                    .isEqualTo(a.kind());
            soft.assertThat(structure.artifact().name())
                    .as("%s name should agree across surfaces", id)
                    .isEqualTo(a.name());
            soft.assertThat(structure.artifact().sourceLocation())
                    .as("%s sourceLocation should agree across surfaces", id)
                    .isEqualTo(a.sourceLocation());
        }
        soft.assertAll();
    }

    @Test
    void everyChainArtifactResolvesToExactlyOneArtifactInGetArtifact() {
        SoftAssertions soft = new SoftAssertions();
        for (String id : ids.all()) {
            Optional<Artifact> hit = service.getArtifact(id);
            soft.assertThat(hit).as("Chain artifact %s should resolve uniquely via get_artifact", id).isPresent();
            if (hit.isPresent()) {
                soft.assertThat(hit.get().id()).as("Returned artifact id mismatch for %s", id).isEqualTo(id);
            }
        }
        soft.assertAll();
    }
}
