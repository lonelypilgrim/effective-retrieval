package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.context.RankedResource;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static io.effective.retrieval.core.runtime.index.GenerationFixture.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GenerationReadWindowTest {
    @TempDir
    Path root;

    @Test
    void manifestAndLuceneAgreementCannotHideGraphDrift() throws Exception {
        try (var writer = new GenerationFixture(root)) {
            var prior = writer.coordinator.index(root);
            byte[] graph = Files.readAllBytes(IndexingCoordinator.graphSnapshotPath(root));
            writer.editAlpha("zebrafactory");
            var newer = writer.coordinator.index(root);
            assertThat(newer.generationId()).isNotEqualTo(prior.generationId());
            Files.write(IndexingCoordinator.graphSnapshotPath(root), graph);

            var status = new ManifestStatusReader().manifestDerived(root, null, null).orElseThrow();

            assertThat(status.freshness()).isNotEqualTo("FRESH");
            assertThat(status.diagnostics()).extracting(Diagnostic::code).contains("index.publication_incomplete");
            try (var reopened = new GenerationFixture(root)) {
                assertThat(reopened.service.loadStoredIndex(root).freshness()).isNotEqualTo("FRESH");
            }
        }
    }

    @Test
    void inProgressPublicationWithholdsGenerationDependentReads() throws Exception {
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var armed = new AtomicBoolean();
        var writerGraph = new GraphSnapshotStore() {
            @Override
            public void save(Path file, GraphSnapshot snapshot) {
                if (armed.get()) {
                    entered.countDown();
                    waitFor(resume);
                }
                super.save(file, snapshot);
            }
        };
        try (var writer = new GenerationFixture(root, new LuceneArtifactSearch(), writerGraph,
                new IndexingManifestStore()); var reader = new GenerationFixture(root);
                var executor = Executors.newSingleThreadExecutor()) {
            writer.coordinator.index(root);
            assertThat(reader.service.loadStoredIndex(root).freshness()).isEqualTo("FRESH");
            writer.editAlpha("zebrafactory");
            armed.set(true);
            var task = executor.submit(() -> writer.coordinator.index(root));
            try {
                waitFor(entered);
                assertThatThrownBy(() -> reader.service.assembleRelatedContext(RelatedContextRequest.of("Alpha")))
                        .isInstanceOf(IndexAttemptFailure.class)
                        .satisfies(ex -> assertThat(((IndexAttemptFailure) ex).diagnostic().code())
                                .isEqualTo("index.publication_incomplete"));
            } finally {
                resume.countDown();
            }
            var committed = task.get(10, TimeUnit.SECONDS);
            assertThat(reader.service.assembleRelatedContext(RelatedContextRequest.of("Alpha")).generationId())
                    .isEqualTo(committed.generationId());
        }
    }

    @Test
    void completedWriterCannotMixOldGraphWithNewSeed() throws Exception {
        var decoded = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var armed = new AtomicBoolean();
        var readerGraph = new GraphSnapshotStore() {
            @Override
            public GraphSnapshot load(Path file) {
                GraphSnapshot snapshot = super.load(file);
                if (armed.getAndSet(false)) {
                    decoded.countDown();
                    waitFor(resume);
                }
                return snapshot;
            }
        };
        try (var writer = new GenerationFixture(root);
                var reader = new GenerationFixture(root, new LuceneArtifactSearch(), readerGraph,
                        new IndexingManifestStore());
                var executor = Executors.newSingleThreadExecutor()) {
            String prior = writer.coordinator.index(root).generationId();
            assertThat(reader.service.loadStoredIndex(root).freshness()).isEqualTo("FRESH");
            var request = RelatedContextRequest.of("ZebraFactory");
            assertThat(reader.service.assembleRelatedContext(request).rankedResources())
                    .extracting(RankedResource::artifactId).doesNotContain(A);
            armed.set(true);
            var result = executor.submit(() -> reader.service.assembleRelatedContext(request));
            try {
                waitFor(decoded);
                writer.editAlpha("zebrafactory");
                writer.renameAlpha = true;
                assertThat(writer.coordinator.index(root).generationId()).isNotEqualTo(prior);
            } finally {
                resume.countDown();
            }
            try {
                var packet = result.get(10, TimeUnit.SECONDS);
                assertThat(packet.generationId()).as("the baseline packet retained the already loaded graph")
                        .isEqualTo(prior);
                assertThat(packet.rankedResources()).extracting(RankedResource::artifactId)
                        .as("the baseline packet took its Alpha seed from the later commit").contains(A);
                throw new AssertionError("crossed publication returned a mixed generation");
            } catch (ExecutionException ex) {
                assertThat(ex.getCause()).isInstanceOf(IndexAttemptFailure.class);
                assertThat(((IndexAttemptFailure) ex.getCause()).diagnostic().code())
                        .isEqualTo("index.publication_incomplete");
            }
        }
    }

    @Test
    void concurrentReadersBindTheSameNewGenerationOnlyOnce() throws Exception {
        var firstOpen = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        var opens = new java.util.concurrent.atomic.AtomicInteger();
        var armed = new AtomicBoolean();
        var lucene = new LuceneArtifactSearch() {
            @Override
            public void loadLive(Path workspace) {
                if (armed.get() && opens.incrementAndGet() == 1) {
                    firstOpen.countDown();
                    waitFor(releaseFirst);
                }
                super.loadLive(workspace);
            }
        };
        try (var writer = new GenerationFixture(root);
                var reader = new GenerationFixture(root, lucene, new GraphSnapshotStore(), new IndexingManifestStore());
                var executor = Executors.newSingleThreadExecutor()) {
            String prior = writer.coordinator.index(root).generationId();
            assertThat(reader.search.currentGenerationId()).isEmpty();
            writer.editAlpha("reboundAlpha");
            String current = writer.coordinator.index(root).generationId();
            assertThat(current).isNotEqualTo(prior);
            armed.set(true);
            var first = executor.submit(() -> reader.service.getArtifact(A).orElseThrow());
            var second = new java.util.concurrent.FutureTask<>(() -> reader.service.getArtifact(A).orElseThrow());
            try {
                waitFor(firstOpen);
                var contender = Thread.ofPlatform().daemon().start(second);
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (contender.getState() != Thread.State.BLOCKED && !second.isDone()
                        && System.nanoTime() < deadline) {
                    Thread.sleep(1);
                }
                assertThat(contender.getState() == Thread.State.BLOCKED || second.isDone()).isTrue();
            } finally {
                releaseFirst.countDown();
            }
            assertThat(first.get(10, TimeUnit.SECONDS).summary()).contains("reboundAlpha");
            assertThat(second.get(10, TimeUnit.SECONDS).summary()).contains("reboundAlpha");
            assertThat(reader.search.currentGenerationId()).contains(current);
            assertThat(opens.get()).isEqualTo(1);
        }
    }

    @Test
    void noOpReindexDoesNotInvalidateAReadOfTheSamePublishedFacts() throws Exception {
        try (var writer = new GenerationFixture(root); var reader = new GenerationFixture(root)) {
            var initial = writer.coordinator.index(root);
            assertThat(reader.service.loadStoredIndex(root).freshness()).isEqualTo("FRESH");
            var before = GenerationPublication.inspect(root);

            var alpha = reader.service.readVerified(() -> {
                var artifact = reader.service.getArtifact(A).orElseThrow();
                var checked = writer.coordinator.index(root);
                assertThat(checked.generationId()).isEqualTo(initial.generationId());
                assertThat(checked.diagnostics()).extracting(Diagnostic::code).contains("index.incremental_noop");
                return artifact;
            });

            assertThat(alpha.summary()).contains("originalAlpha");
            assertThat(GenerationPublication.inspect(root).epoch()).isNotEqualTo(before.epoch());
        }
    }

    @Test
    void importedSurvivorsKeepTheirDegradedStatusAndRetryWithoutForce() throws Exception {
        try (var source = new GenerationFixture(Files.createDirectories(root.resolve("source")));
                var target = new GenerationFixture(Files.createDirectories(root.resolve("target")))) {
            source.failAlpha = true;
            assertThat(source.service.indexProject(source.root).freshness()).isEqualTo("PARTIAL");
            Path bundle = root.resolve("survivors.bundle");
            var exported = source.service.exportSnapshot(bundle);
            assertThat(exported.freshness()).isEqualTo("PARTIAL");
            assertThat(exported.diagnostics()).extracting(Diagnostic::code).contains("index.artifact_extraction_incomplete");

            var imported = target.service.importSnapshot(bundle, true);

            assertThat(imported.freshness()).isEqualTo("PARTIAL");
            assertThat(imported.diagnostics()).extracting(Diagnostic::code).contains("index.artifact_extraction_incomplete");
            assertThat(target.graphIds()).containsExactly(B);
            assertThat(GenerationPublication.inspect(target.root).reusable()).isFalse();
            assertThat(target.service.indexProject(target.root).freshness()).isEqualTo("FRESH");
            assertThat(target.graphIds()).containsExactlyInAnyOrder(A, B);
        }
    }

    @Test
    void malformedManifestWithMatchingGenerationIdsDoesNotReachPromotion() throws Exception {
        try (var source = new GenerationFixture(Files.createDirectories(root.resolve("source")));
                var target = new GenerationFixture(Files.createDirectories(root.resolve("target")))) {
            var original = target.coordinator.index(target.root);
            var bundled = source.coordinator.index(source.root);
            assertThat(GenerationPublication.servingMatches(source.workspace(), bundled.generationId())).isTrue();
            Path bundle = root.resolve("malformed.bundle");
            var bundles = new SnapshotBundleStore();
            bundles.export(source.workspace(), bundle, "fixture");
            var entries = SnapshotBundleTestFixtures.readZip(bundle);
            var mapper = SnapshotBundleTestFixtures.JSON;
            var json = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(
                    entries.get(SnapshotBundleTestFixtures.MANIFEST));
            json.put("artifactCount", "invalid count");
            entries.put(SnapshotBundleTestFixtures.MANIFEST, mapper.writeValueAsBytes(json));
            SnapshotBundleTestFixtures.redigest(entries);
            SnapshotBundleTestFixtures.writeZip(bundle, entries);

            assertThat(bundles.verify(bundle)).extracting(Diagnostic::code)
                    .containsExactly(SnapshotDiagnosticCodes.GENERATION_INCOHERENT);
            assertThat(bundles.importInto(bundle, target.workspace(), true)).extracting(Diagnostic::code)
                    .containsExactly(SnapshotDiagnosticCodes.GENERATION_INCOHERENT);
            assertThat(target.service.status().artifactGenerationId()).isEqualTo(original.generationId());
        }
    }

    @Test
    void incoherentLegacyBundleCannotReplaceAnAttestedWorkspace() throws Exception {
        try (var source = new GenerationFixture(Files.createDirectories(root.resolve("source")));
                var target = new GenerationFixture(Files.createDirectories(root.resolve("target")))) {
            var original = target.coordinator.index(target.root);
            byte[] manifest = Files.readAllBytes(IndexingCoordinator.manifestPath(target.root));
            var bundled = source.coordinator.index(source.root);
            assertThat(bundled.generationId()).isNotEqualTo(original.generationId());
            Path bundle = root.resolve("legacy.bundle");
            var bundles = new SnapshotBundleStore();
            bundles.export(source.workspace(), bundle, "fixture");
            var entries = SnapshotBundleTestFixtures.readZip(bundle);
            var originalBundleManifest = SnapshotBundleTestFixtures.bundleManifest(entries);
            Path lucene = source.workspace().resolve("lucene/artifacts");
            try (var directory = org.apache.lucene.store.FSDirectory.open(lucene);
                    var writer = new org.apache.lucene.index.IndexWriter(directory,
                            new org.apache.lucene.index.IndexWriterConfig(new org.apache.lucene.analysis.standard.StandardAnalyzer()))) {
                writer.setLiveCommitData(java.util.Map.<String, String>of().entrySet());
                writer.commit();
            }
            assertThat(GenerationPublication.servingMatches(source.workspace(), bundled.generationId())).isFalse();
            entries.keySet().removeIf(name -> name.startsWith("lucene/artifacts/"));
            try (var files = Files.list(lucene)) {
                for (Path file : files.filter(path -> !path.getFileName().toString().equals("write.lock")).toList()) {
                    entries.put("lucene/artifacts/" + file.getFileName(), Files.readAllBytes(file));
                }
            }
            var luceneNames = entries.keySet().stream().filter(name -> name.startsWith("lucene/artifacts/")).sorted().toList();
            var members = new java.util.ArrayList<>(luceneNames);
            members.add(SnapshotBundleTestFixtures.GRAPH);
            members.add(SnapshotBundleTestFixtures.MANIFEST);
            if (entries.containsKey(BundleArchive.RECEIPTS)) { // Feature 533 (D11): the optional last member
                members.add(BundleArchive.RECEIPTS);
            }
            entries.put(SnapshotBundleTestFixtures.BUNDLE, SnapshotBundleTestFixtures.JSON.writeValueAsBytes(
                    new BundleManifest(originalBundleManifest.envelopeVersion(), originalBundleManifest.generationId(),
                            originalBundleManifest.profileHash(), BundleDigest.digestEntries(entries, luceneNames), members)));
            SnapshotBundleTestFixtures.writeZip(bundle, entries);

            assertThat(bundles.verify(bundle)).extracting(Diagnostic::code)
                    .containsExactly(SnapshotDiagnosticCodes.GENERATION_INCOHERENT);
            assertThat(bundles.importInto(bundle, target.workspace(), true)).extracting(Diagnostic::code)
                    .containsExactly(SnapshotDiagnosticCodes.GENERATION_INCOHERENT);
            assertThat(Files.readAllBytes(IndexingCoordinator.manifestPath(target.root))).isEqualTo(manifest);
            assertThat(target.service.status().freshness()).isEqualTo("FRESH");
        }
    }

    @Test
    void exportCannotPublishABundleWhileTheWorkspaceIsPending() throws Exception {
        try (var writer = new GenerationFixture(root)) {
            String prior = writer.coordinator.index(root).generationId();
            var workspace = writer.workspace();
            GenerationPublication.begin(workspace, "unpublished-target", prior);
            Path bundle = root.resolve("unverified.bundle");

            var result = writer.service.exportSnapshot(bundle);

            assertThat(result.freshness()).isEqualTo("FAILED");
            assertThat(result.diagnostics()).extracting(Diagnostic::code)
                    .containsExactly("index.publication_incomplete");
            assertThat(bundle).doesNotExist();
        }
    }

    @Test
    void serviceThatCouldNotBindDuringPublicationBindsTheCompletedGenerationOnRead() throws Exception {
        try (var writer = new GenerationFixture(root); var reader = new GenerationFixture(root)) {
            var first = writer.coordinator.index(root);
            GenerationPublication.begin(writer.workspace(), "unpublished-target", first.generationId());
            assertThat(reader.service.loadStoredIndex(root).freshness()).isEqualTo("STALE");
            writer.editAlpha("completeAfterRejectedBind");
            var next = writer.coordinator.index(root);
            assertThat(next.generationId()).isNotEqualTo(first.generationId());

            assertThat(reader.service.getArtifact(A)).isPresent()
                    .get().extracting(io.effective.retrieval.core.api.model.Artifact::summary)
                    .asString().contains("completeAfterRejectedBind");
        }
    }

    @Test
    void aMissingManifestWithAReceiptIsAnIncompletePublication() throws Exception {
        try (var writer = new GenerationFixture(root); var reader = new GenerationFixture(root)) {
            writer.coordinator.index(root);
            Files.delete(IndexingCoordinator.manifestPath(root));

            var inspected = new ManifestStatusReader().manifestDerived(root, null, null);
            assertThat(inspected.map(io.effective.retrieval.core.api.model.RetrievalStatus::freshness)).contains("STALE");
            assertThat(inspected.orElseThrow().diagnostics()).extracting(Diagnostic::code)
                    .containsExactly("index.publication_incomplete");
            assertThat(reader.service.loadStoredIndex(root).diagnostics()).extracting(Diagnostic::code)
                    .containsExactly("index.publication_incomplete");
        }
    }

    @Test
    void readableHeaderCannotAttestATruncatedGraphBody() throws Exception {
        try (var writer = new GenerationFixture(root)) {
            String generation = writer.coordinator.index(root).generationId();
            Path snapshot = IndexingCoordinator.graphSnapshotPath(root);
            String json;
            try (var gzip = new java.util.zip.GZIPInputStream(Files.newInputStream(snapshot))) {
                json = new String(gzip.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
            Files.writeString(snapshot, json.substring(0, json.indexOf("\"artifacts\"")));
            assertThat(GraphSnapshotStore.peekGenerations(snapshot)).isPresent();
            assertThat(new ManifestStatusReader().manifestDerived(root, null, null).orElseThrow().freshness())
                    .isEqualTo("STALE");

            var rebuilt = writer.coordinator.index(root);
            assertThat(rebuilt.generationId()).isNotEqualTo(generation);
            assertThat(writer.graphIds()).containsExactlyInAnyOrder(A, B);
        }
    }

    private static void waitFor(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError("test latch interrupted", ex);
        }
    }
}
