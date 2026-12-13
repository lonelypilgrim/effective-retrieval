package io.effective.retrieval.tests.chain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.effective.retrieval.core.api.model.ChainDiagnosticCodes;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.cluster.ClusterRetrievalService;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseDirection;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseQuery;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseResult;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * Feature 060 — C1 generation-parity + drift read-through contract.
 *
 * <p>Scenarios:
 * <ol>
 *   <li>Fresh index → identical generation ids + freshness FRESH + no drift diagnostic.</li>
 *   <li>Drifted on-disk snapshot loaded via a second service → status() reports PARTIAL +
 *       chain.generation_drift + BOTH generation ids non-null.</li>
 *   <li>(Read-through under drift via traverse) — added by ChainVerificationTest once
 *       the full chain (US4 bean.backs_action + US6 class.implements_statement) is in
 *       place; covered there because it requires real chain edges to assert non-empty
 *       paths.</li>
 * </ol>
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GenerationParityContractTest {

    private Path mainRoot;
    private Path driftedRoot;
    private ChainFixtureLoader.Loaded mainLoaded;

    @BeforeAll
    void indexFixture() throws IOException {
        mainRoot = Files.createTempDirectory("060-chain-main-");
        driftedRoot = Files.createTempDirectory("060-chain-drift-");
        mainLoaded = ChainFixtureLoader.loadInto(mainRoot);
    }

    @AfterAll
    void cleanup() throws IOException {
        deleteRecursively(mainRoot);
        deleteRecursively(driftedRoot);
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (root == null || !Files.exists(root)) return;
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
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
    void freshIndexHasIdenticalGenerationsAndNoDriftDiagnostic() {
        RetrievalStatus status = mainLoaded.service().status();

        assertThat(status.freshness()).isEqualTo("FRESH");
        assertThat(status.artifactGenerationId())
                .isNotBlank()
                .isEqualTo(status.graphGenerationId());
        assertThat(status.diagnostics())
                .extracting(Diagnostic::code)
                .doesNotContain(ChainDiagnosticCodes.GENERATION_DRIFT);
    }

    @Test
    void driftedSnapshotDoesNotAttestEitherComponentAsServed() throws IOException {
        Path freshDrift = Files.createTempDirectory("060-chain-drift-status-");
        copyIndexedTree(mainRoot, freshDrift);
        mutateGraphGenerationToForcedDrift(freshDrift);

        RetrievalService driftedService = freshService(freshDrift);
        assertThat(driftedService.loadStoredIndex(freshDrift).freshness()).isEqualTo("STALE");
        RetrievalStatus status = driftedService.status();
        assertThat(status.freshness()).isEqualTo("STALE");
        assertThat(status.artifactGenerationId()).isNull();
        assertThat(status.graphGenerationId()).isNull();
        assertThat(status.diagnostics()).extracting(Diagnostic::code).containsExactly("index.publication_incomplete");
    }

    @Test
    void traverseAgainstDriftedSnapshotReturnsIntegrityFailureInsteadOfPathOrAbsence() throws IOException {
        Path freshDrift = Files.createTempDirectory("060-chain-drift-traverse-");
        copyIndexedTree(mainRoot, freshDrift);
        mutateGraphGenerationToForcedDrift(freshDrift);
        RetrievalService driftedService = freshService(freshDrift);
        driftedService.loadStoredIndex(freshDrift);
        var query = new TraverseQuery(mainLoaded.constants().strutsActionWorkspace(),
                mainLoaded.constants().tableDocument(), 6, 3, Set.of(), TraverseDirection.FORWARD);

        var failure = org.junit.jupiter.api.Assertions.assertThrows(
                io.effective.retrieval.core.runtime.index.IndexAttemptFailure.class, () -> driftedService.traverse(query));
        assertThat(failure.diagnostic().code()).isEqualTo("index.publication_incomplete");
    }

    private static RetrievalService freshService(Path projectRoot) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        ArtifactStructureService structure = new ArtifactStructureService(StructureProviderRegistry.fromServiceLoader());
        ClusterRetrievalService clusterService = new ClusterRetrievalService();
        return new RetrievalService(null, search, new GraphTraversalService(), graphStore, manifestStore, projectRoot)
                .withStructureService(structure)
                .withClusterRetrievalService(clusterService);
    }

    private static void copyIndexedTree(Path source, Path target) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs)
                    throws IOException {
                Files.createDirectories(target.resolve(source.relativize(dir).toString()));
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                    throws IOException {
                Path rel = source.relativize(file);
                Path dst = target.resolve(rel.toString());
                Files.createDirectories(dst.getParent());
                Files.copy(file, dst);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void mutateGraphGenerationToForcedDrift(Path projectRoot) throws IOException {
        Path snapshot = IndexingCoordinator.graphSnapshotPath(projectRoot);
        // Feature 138: the snapshot is gzip-framed on disk — decompress, rewrite the graphGenerationId,
        // and recompress so the production loader (gzip auto-detect) still reads it.
        String content;
        try (java.util.zip.GZIPInputStream gz =
                new java.util.zip.GZIPInputStream(Files.newInputStream(snapshot))) {
            content = new String(gz.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        String mutated = content.replaceFirst(
                "\"graphGenerationId\"\\s*:\\s*\"[^\"]+\"",
                "\"graphGenerationId\":\"forced-drift\"");
        if (mutated.equals(content)) {
            throw new IllegalStateException("Could not mutate graphGenerationId in snapshot at " + snapshot);
        }
        try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(
                Files.newOutputStream(snapshot, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING))) {
            gz.write(mutated.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    @SuppressWarnings("unused")
    private static List<String> ids(List<RetrievalService.TraversePath> paths) {
        // Helper held for follow-up scenarios; currently unused.
        return paths.stream().flatMap(p -> p.artifactIds().stream()).toList();
    }
}
