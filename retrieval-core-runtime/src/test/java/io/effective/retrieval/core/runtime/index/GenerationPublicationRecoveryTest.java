package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static io.effective.retrieval.core.runtime.index.GenerationFixture.*;
import static org.assertj.core.api.Assertions.assertThat;

class GenerationPublicationRecoveryTest {
    @TempDir
    Path root;

    @TempDir
    Path oracleRoot;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void lateManifestFailureForcesWarmAndColdRetry(boolean cold) throws Exception {
        AtomicBoolean denySave = new AtomicBoolean();
        AtomicInteger lateWrites = new AtomicInteger();
        var search = new LuceneArtifactSearch();
        var store = new IndexingManifestStore() {
            @Override
            public void save(Path file, IndexingManifest manifest) {
                if (denySave.get()) {
                    assertThat(search.currentGenerationId()).contains(manifest.generationId());
                    var entry = FileFactCache.load(file.getParent()).orElseThrow().entries().get(ALPHA);
                    assertThat(entry.materializedArtifacts()).singleElement()
                            .satisfies(a -> assertThat(a.summary()).contains("editedAlpha"));
                    lateWrites.incrementAndGet();
                    throw new IndexingException("injected manifest save", null);
                }
                super.save(file, manifest);
            }
        };
        String prior;
        try (var writer = new GenerationFixture(root, search, new GraphSnapshotStore(), store)) {
            prior = writer.coordinator.index(root).generationId();
            writer.editAlpha("editedAlpha");
            denySave.set(true);
            // The baseline throws; the fixed surface returns a coded failed attempt. Either way
            // the retry assertion below must exercise the actual false no-op rather than the fault.
            try {
                assertThat(writer.service.indexProject(root).freshness()).isEqualTo("FAILED");
            } catch (IndexingException expected) {
                assertThat(expected.getMessage()).contains("injected manifest save");
            }
            assertThat(lateWrites.get()).isEqualTo(1);
            assertThat(store.load(IndexingCoordinator.manifestPath(root)).orElseThrow().generationId())
                    .isEqualTo(prior);
            denySave.set(false);

            if (!cold) {
                assertRecovers(writer, prior);
            }
        }
        if (cold) {
            try (var restarted = new GenerationFixture(root)) {
                assertRecovers(restarted, prior);
            }
        }
    }

    @Test
    void lateInputReadFailureCannotPublishEmptyHash() throws Exception {
        try (var writer = new GenerationFixture(root)) {
            String prior = writer.coordinator.index(root).generationId();
            writer.editAlpha("editedAlpha");
            AtomicInteger reads = new AtomicInteger();
            writer.coordinator.withInputAccess(new ChangeDetector.InputAccess() {
                @Override
                public String hash(Path file) throws IOException {
                    if (file.equals(root.resolve(ALPHA)) && reads.incrementAndGet() == 2) {
                        assertThat(writer.search.currentGenerationId().orElseThrow()).isNotEqualTo(prior);
                        throw new AccessDeniedException(file.toString());
                    }
                    return ChangeDetector.InputAccess.super.hash(file);
                }
            });

            var failed = writer.service.indexProject(root);

            assertThat(reads.get()).isEqualTo(2);
            assertThat(failed.freshness()).isEqualTo("FAILED");
            assertThat(failed.diagnostics()).extracting(Diagnostic::code).contains("index.input_unreadable");
            assertThat(writer.cache().entries().get(ALPHA).contentHash()).isNotBlank();
            writer.coordinator.withInputAccess(ChangeDetector.FILES);
            assertRecovers(writer, prior);
        }
    }

    @Test
    void repeatedGraphSaveFailureRecoversOnOrdinaryRetry() throws Exception {
        AtomicBoolean denied = new AtomicBoolean();
        GraphSnapshotStore snapshots = new GraphSnapshotStore() {
            @Override
            public void save(Path path, GraphSnapshot snapshot) {
                if (denied.get()) {
                    throw new IndexingException("injected graph save", null);
                }
                super.save(path, snapshot);
            }
        };
        try (var writer = new GenerationFixture(root, new LuceneArtifactSearch(), snapshots, new IndexingManifestStore())) {
            var prior = writer.coordinator.index(root);
            writer.editAlpha("editedAlpha");
            denied.set(true);
            for (int attempt = 0; attempt < 2; attempt++) {
                var failed = writer.service.indexProject(root);
                assertThat(failed.freshness()).isEqualTo("FAILED");
                assertThat(failed.diagnostics()).extracting(Diagnostic::code).contains("index.publication_incomplete");
                assertThat(writer.manifests.load(IndexingCoordinator.manifestPath(root)).orElseThrow().generationId())
                        .isEqualTo(prior.generationId());
            }
            denied.set(false);
            assertRecovers(writer, prior.generationId());
        }
    }

    @Test
    void cacheWriteFailureCannotAuthorizeRetryFromPriorCache() throws Exception {
        try (var writer = new GenerationFixture(root)) {
            var prior = writer.coordinator.index(root);
            writer.editAlpha("editedAlpha");
            writer.coordinator.withCacheSink(out -> new FilterOutputStream(out) {
                @Override
                public void write(byte[] bytes, int start, int length) throws IOException {
                    throw new IOException("injected cache sink");
                }
            });

            var failed = writer.service.indexProject(root);

            assertThat(failed.freshness()).isEqualTo("FAILED");
            assertThat(failed.diagnostics()).extracting(Diagnostic::code).contains("index.publication_incomplete");
            assertThat(writer.cache().entries().get(ALPHA).materializedArtifacts()).singleElement()
                    .satisfies(a -> assertThat(a.summary()).contains("originalAlpha"));
            writer.coordinator.withCacheSink(java.util.function.Function.identity());
            assertRecovers(writer, prior.generationId());
        }
    }

    @Test
    void coherentLegacyGenerationRebuildsCacheOnNormalRetry() throws Exception {
        try (var writer = new GenerationFixture(root)) {
            String prior = writer.coordinator.index(root).generationId();
            Files.deleteIfExists(writer.workspace().resolve("index-publication.json"));

            var rebuilt = writer.coordinator.index(root);

            assertThat(rebuilt.generationId()).isNotEqualTo(prior);
            assertThat(writer.graphIds()).containsExactlyInAnyOrder(A, B);
            assertThat(writer.coordinator.index(root).generationId()).isEqualTo(rebuilt.generationId());
        }
    }

    @Test
    void coherentLegacyGenerationWithDeletedSourceCanRebuild() throws Exception {
        try (var writer = new GenerationFixture(root)) {
            String prior = writer.coordinator.index(root).generationId();
            Files.deleteIfExists(writer.workspace().resolve("index-publication.json"));
            Files.delete(FileFactCache.cachePath(writer.workspace()));
            Files.delete(root.resolve(BETA));

            var rebuilt = writer.coordinator.index(root);

            assertThat(rebuilt.generationId()).isNotEqualTo(prior);
            assertThat(writer.graphIds()).containsExactly(A);
            assertThat(writer.search.getById(B)).isEmpty();
        }
    }

    @Test
    void luceneWriteFailureBlocksAttestationAndRetriesWithoutForce() throws Exception {
        var denied = new AtomicBoolean();
        var search = new LuceneArtifactSearch() {
            @Override
            public synchronized java.util.Set<String> applyIncremental(Path workspace, java.util.List<String> evicted,
                    java.util.List<Artifact> changed, String generation) {
                if (denied.get()) {
                    throw new IllegalStateException("injected Lucene commit failure");
                }
                return super.applyIncremental(workspace, evicted, changed, generation);
            }
        };
        try (var writer = new GenerationFixture(root, search, new GraphSnapshotStore(), new IndexingManifestStore())) {
            var original = writer.coordinator.index(root);
            writer.editAlpha("editedAlpha");
            denied.set(true);
            var failed = writer.service.indexProject(root);
            assertThat(failed.freshness()).isEqualTo("FAILED");
            assertThat(failed.diagnostics()).singleElement().satisfies(d -> {
                assertThat(d.code()).isEqualTo("index.publication_incomplete");
                assertThat(d.details()).containsEntry("stage", "lucene");
            });
            assertThat(LuceneArtifactSearch.liveCommitGeneration(writer.workspace())).contains(original.generationId());
            assertThat(new ManifestStatusReader().manifestDerived(root, null, null).orElseThrow().freshness())
                    .isEqualTo("STALE");
            denied.set(false);
            assertRecovers(writer, original.generationId());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cacheOwnerMismatchOrTruncatedBodyDoesNotAuthorizeANoOp(boolean truncate) throws Exception {
        try (var writer = new GenerationFixture(root)) {
            String prior = writer.coordinator.index(root).generationId();
            Path cache = FileFactCache.cachePath(writer.workspace());
            byte[] original = Files.readAllBytes(cache);
            if (truncate) {
                Files.write(cache, java.util.Arrays.copyOf(original, original.length - 2));
                assertThat(FileFactCache.peekHeader(writer.workspace())).isPresent();
            } else {
                String wrongOwner = "x".repeat(prior.length());
                var contents = writer.cache();
                var header = contents.header();
                var wrong = new FileFactCache.CacheHeader(header.cacheSchemaVersion(), header.indexSchemaVersion(),
                        header.activePluginIds(), header.profileInputHash(), wrongOwner);
                FileFactCache.save(writer.workspace(), FileFactCache.of(wrong, contents.entries(),
                        contents.resolutionKeyIndex(), contents.boundedLinkTypes()));
                // Keep the length proof true so the owner is the only failing check.
                var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
                Path receipt = writer.workspace().resolve("index-publication.json");
                var record = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(receipt.toFile());
                record.put("cacheBytes", Files.size(cache));
                mapper.writeValue(receipt.toFile(), record);
                assertThat(FileFactCache.peekHeader(writer.workspace()).orElseThrow().ownerGenerationId())
                        .isEqualTo(wrongOwner);
            }
            assertThat(GenerationPublication.inspect(root).reusable()).isFalse();
            assertThat(new ManifestStatusReader().manifestDerived(root, null, null).orElseThrow().freshness())
                    .isEqualTo("FRESH");

            var rebuilt = writer.coordinator.index(root);
            assertThat(rebuilt.generationId()).isNotEqualTo(prior);
            assertThat(writer.graphIds()).containsExactlyInAnyOrder(A, B);
            assertThat(writer.cache().header().ownerGenerationId()).isEqualTo(rebuilt.generationId());
            assertThat(writer.coordinator.index(root).generationId()).isEqualTo(rebuilt.generationId());
        }
    }

    @Test
    void checkingRetryReextractsAndCreditsAHealthyEmptyChangedFile() throws Exception {
        try (var writer = new GenerationFixture(root)) {
            var first = writer.coordinator.index(root);
            writer.editAlpha("editedAlpha");
            writer.failAlpha = true;
            assertThat(writer.service.indexProject(root).freshness()).isEqualTo("FAILED");
            assertThat(writer.graphIds()).containsExactlyInAnyOrder(A, B);
            assertThat(GenerationPublication.inspect(root).reusable()).isFalse();

            writer.failAlpha = false;
            writer.emptyAlpha = true;
            var rebuilt = writer.coordinator.index(root);
            assertThat(rebuilt.generationId()).isNotEqualTo(first.generationId());
            assertThat(writer.graphIds()).containsExactly(B);
            assertThat(writer.search.getById(A)).isEmpty();
            assertThat(writer.cache().header().ownerGenerationId()).isEqualTo(rebuilt.generationId());
        }
    }

    @Test
    void legacyWithdrawalRequiresAllKnownOriginsToBeAbsentOrExcluded() throws Exception {
        try (var writer = new GenerationFixture(root)) {
            writer.duplicateAlphaOrigin = true;
            var initial = writer.coordinator.index(root);
            var original = writer.graphs.load(IndexingCoordinator.graphSnapshotPath(root)).artifact(A).orElseThrow();
            assertThat(original.evidence()).extracting(io.effective.retrieval.core.api.model.Evidence::sourcePath)
                    .containsExactlyInAnyOrder(ALPHA, BETA);
            Files.delete(writer.workspace().resolve("index-publication.json"));
            Files.delete(root.resolve(ALPHA));
            writer.duplicateAlphaOrigin = false;

            var refused = writer.coordinator.index(root);
            assertThat(refused.generationId()).isEqualTo(initial.generationId());
            assertThat(refused.diagnostics()).extracting(Diagnostic::code).contains("index.shrink_refused");
            assertThat(writer.graphIds()).containsExactlyInAnyOrder(A, B);
        }
    }

    @Test
    void checkingRetryCannotBootstrapAnOlderBundleOverTheEditedWorkspace() throws Exception {
        String prior;
        try (var writer = new GenerationFixture(root)) {
            prior = writer.coordinator.index(root).generationId();
            writer.editAlpha("editedAlpha");
            writer.failAlpha = true;
            assertThat(writer.service.indexProject(root).freshness()).isEqualTo("FAILED");
            Path bundle = root.resolve(io.effective.retrieval.core.runtime.service.RetrievalService.DEFAULT_BUNDLE_RELATIVE_PATH);
            Files.createDirectories(bundle.getParent());
            new SnapshotBundleStore().export(writer.workspace(), bundle, "fixture");
        }

        try (var restarted = new GenerationFixture(root)) {
            var recovered = restarted.service.indexProject(root);
            assertThat(recovered.artifactGenerationId()).isNotEqualTo(prior);
            assertThat(recovered.diagnostics()).extracting(Diagnostic::code).doesNotContain("snapshot.imported");
            assertThat(restarted.search.getById(A).orElseThrow().summary()).contains("editedAlpha");
        }
    }

    @Test
    void anEditAfterExtractionCannotAuthorizeANoOpOverStaleFacts() throws Exception {
        var search = new LuceneArtifactSearch();
        var arm = new AtomicBoolean();
        var store = new GraphSnapshotStore() {
            @Override
            public void save(Path file, GraphSnapshot snapshot) {
                if (arm.getAndSet(false)) {
                    assertThat(search.getById(A).orElseThrow().summary()).contains("secondVersion");
                    try {
                        Files.writeString(root.resolve(ALPHA), "class Alpha { int thirdVersion; }");
                    } catch (IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                }
                super.save(file, snapshot);
            }
        };
        try (var writer = new GenerationFixture(root, search, store, new IndexingManifestStore())) {
            writer.coordinator.index(root);
            writer.editAlpha("secondVersion");
            arm.set(true);
            var result = writer.service.indexProject(root);
            if ("FRESH".equals(result.freshness())) {
                var retry = writer.coordinator.index(root);
                assertThat(retry.generationId()).isEqualTo(result.artifactGenerationId());
                assertThat(retry.diagnostics()).extracting(Diagnostic::code).contains("index.incremental_noop");
                assertThat(search.getById(A).orElseThrow().summary()).contains("secondVersion");
                throw new AssertionError("the latest input hash authorized an incorrect no-op over stale facts");
            }
            assertThat(result.diagnostics()).extracting(Diagnostic::code).contains("index.input_changed");
            var retry = writer.coordinator.index(root);
            assertThat(retry.diagnostics()).extracting(Diagnostic::code).doesNotContain("index.incremental_noop");
            assertThat(search.getById(A).orElseThrow().summary()).contains("thirdVersion");
        }
    }

    @Test
    void interruptedDeletionUsesStillMatchingPriorGraphAsWithdrawalEvidence() throws Exception {
        var arm = new AtomicBoolean();
        var graph = new GraphSnapshotStore() {
            @Override
            public void save(Path file, GraphSnapshot snapshot) {
                if (arm.getAndSet(false)) {
                    throw new IllegalStateException("graph unavailable during deletion refresh");
                }
                super.save(file, snapshot);
            }
        };
        try (var writer = new GenerationFixture(root, new LuceneArtifactSearch(), graph, new IndexingManifestStore())) {
            var first = writer.coordinator.index(root);
            Files.delete(root.resolve(BETA));
            arm.set(true);
            var refused = writer.service.indexProject(root);
            assertThat(refused.diagnostics()).extracting(Diagnostic::code).contains("index.publication_incomplete");
            assertThat(writer.graphIds()).containsExactlyInAnyOrder(A, B);

            var retry = writer.coordinator.index(root);
            assertThat(retry.generationId()).isNotEqualTo(first.generationId());
            assertThat(writer.graphIds()).containsExactly(A);
            assertThat(writer.search.getById(B)).isEmpty();
        }
    }

    @Test
    void degradedFirstBuildStillRequiresALateReadOfItsSurvivingInputs() throws Exception {
        try (var writer = new GenerationFixture(root)) {
            writer.failAlpha = true;
            var reads = new AtomicInteger();
            writer.coordinator.withInputAccess(new ChangeDetector.InputAccess() {
                @Override
                public String hash(Path file) throws IOException {
                    if (file.equals(root.resolve(BETA)) && reads.incrementAndGet() == 2) {
                        throw new AccessDeniedException(file.toString());
                    }
                    return ChangeDetector.InputAccess.super.hash(file);
                }
            });

            var attempt = writer.service.indexProject(root);
            assertThat(attempt.freshness()).isEqualTo("FAILED");
            assertThat(attempt.diagnostics()).extracting(Diagnostic::code).contains("index.input_unreadable");
            assertThat(GenerationPublication.inspect(root).incomplete()).isTrue();
            assertThat(IndexingCoordinator.manifestPath(root)).doesNotExist();
        }
    }

    private void assertRecovers(GenerationFixture writer, String prior) throws Exception {
        var recovered = writer.coordinator.index(root);
        assertThat(recovered.generationId()).as("ordinary retry must not return the old manifest as a no-op")
                .isNotEqualTo(prior);
        assertThat(recovered.diagnostics()).extracting(Diagnostic::code).doesNotContain("index.incremental_noop");
        assertThat(writer.search.currentGenerationId()).contains(recovered.generationId());
        assertThat(writer.graphs.load(IndexingCoordinator.graphSnapshotPath(root)).graphGenerationId())
                .isEqualTo(recovered.generationId());
        assertThat(writer.graphIds()).containsExactlyInAnyOrder(A, B);
        assertThat(writer.search.getById(A).orElseThrow().summary()).contains("editedAlpha");
        assertThat(writer.cache().entries().get(ALPHA).artifactIds()).containsExactly(A);
        assertThat(writer.coordinator.index(root).generationId()).isEqualTo(recovered.generationId());
        try (var oracle = new GenerationFixture(oracleRoot)) {
            oracle.editAlpha("editedAlpha");
            oracle.coordinator.index(oracleRoot, true);
            var actualGraph = writer.graphs.load(IndexingCoordinator.graphSnapshotPath(root));
            var expectedGraph = oracle.graphs.load(IndexingCoordinator.graphSnapshotPath(oracleRoot));
            assertThat(actualGraph.artifacts()).extracting(Artifact::id)
                    .containsExactlyInAnyOrderElementsOf(
                            java.util.stream.StreamSupport.stream(expectedGraph.artifacts().spliterator(), false)
                                    .map(Artifact::id).toList());
            for (String id : java.util.List.of(A, B)) {
                assertThat(writer.search.getById(id).orElseThrow()).usingRecursiveComparison()
                        .ignoringFields("generationId").isEqualTo(oracle.search.getById(id).orElseThrow());
                assertThat(actualGraph.artifact(id).orElseThrow()).usingRecursiveComparison()
                        .ignoringFields("generationId").isEqualTo(expectedGraph.artifact(id).orElseThrow());
            }
            assertThat(actualGraph.linksFrom(A)).singleElement().satisfies(link -> {
                assertThat(link.id()).isEqualTo(LINK);
                assertThat(link).isEqualTo(expectedGraph.linksFrom(A).iterator().next());
            });
        }
    }
}
