package io.effective.retrieval.core.runtime.cluster;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.cluster.core.ClusterPersistence;
import io.effective.retrieval.cluster.core.ClusterStateStore;
import io.effective.retrieval.cluster.core.ClusteringConfig;
import io.effective.retrieval.cluster.core.ClusteringLinkScope;
import io.effective.retrieval.cluster.core.DefaultClusterIndexingStep;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

/** Real old-policy cache/state pairs must upgrade even when their graph digest still matches. */
class ClusterPolicyUpgradeTest {
    private static final String CURRENT_GRAMMAR = "cluster-policy\\.v2:sha256:[0-9a-f]{64}";

    @Test
    void unchangedOldPairRebuildsOnceInsteadOfTakingCachedNoop(@TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            var old = seedOldPolicy(fixture);
            byte[] source = Files.readAllBytes(root.resolve(ClusterRuntimeFixture.SOURCE));
            byte[] profile = Files.readAllBytes(root.resolve("retrieval-profile.yml"));

            var upgraded = fixture.index();

            assertThat(upgraded.generationId()).as("old matching evidence must not authorize whole-index NOOP")
                    .isNotEqualTo(old.manifest().generationId());
            assertFullUpgrade(upgraded);
            assertUpgraded(fixture, old, upgraded);
            assertThat(Files.readAllBytes(root.resolve(ClusterRuntimeFixture.SOURCE))).isEqualTo(source);
            assertThat(Files.readAllBytes(root.resolve("retrieval-profile.yml"))).isEqualTo(profile);
            assertTrueNoop(fixture, upgraded);
        }
    }

    @Test
    void neutralEditOfOldPairPublishesInsteadOfSkippingClustering(@TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            var old = seedOldPolicy(fixture);
            fixture.neutralEdit();
            assertThat(Files.readString(root.resolve(ClusterRuntimeFixture.SOURCE))).startsWith("P1\n");
            assertProjection(fixture, old.digest());

            var upgraded = fixture.index();

            ClusterRuntimeFixture.assertIncremental(upgraded);
            // Keep behavioral checks before current grammar: shared-prefix rollback must fail
            // on actual reuse/publication, not on a pre-run assertion about the producer shape.
            ClusterRuntimeFixture.assertNotSkipped(upgraded);
            assertThat(fixture.state().reference()).isNotEqualTo(old.state().reference());
            assertUpgraded(fixture, old, upgraded);
            assertTrueNoop(fixture, upgraded);
        }
    }

    @Test
    void obstructedUpgradeRetainsOldCommitAndRetriesBeforeNoop(@TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            var old = seedOldPolicy(fixture);
            var oldBytes = fixture.ownedBytes();
            var hookCalls = new AtomicInteger();
            var step = projectionStep();
            step.setPostPersistHook(clusters -> hookCalls.incrementAndGet());
            fixture.coordinator.setClusterStep(step);
            Path obstruction = fixture.obstruct("cluster-state/slot.tmp");
            var obstructedBytes = fixture.ownedBytes();

            var failed = fixture.index();

            assertThat(failed.generationId()).isNotEqualTo(old.manifest().generationId());
            assertFullUpgrade(failed);
            ClusterRuntimeFixture.assertNotSkipped(failed);
            ClusterRuntimeFixture.warning(failed, "clustering.persist_error");
            fixture.assertPublished(failed);
            assertThat(hookCalls.get()).as("failed cluster publication must not invoke the success hook").isZero();
            assertThat(fixture.ownedBytes()).isEqualTo(obstructedBytes);
            assertThat(fixture.state()).isEqualTo(old.state());
            assertThat(cache(fixture).clusteringProjectionSignature()).matches(CURRENT_GRAMMAR)
                    .isEqualTo("cluster-policy.v2:sha256:" + old.digest());
            assertThat(fixture.state().projectionSignature()).isEqualTo("sha256:" + old.digest());
            assertThat(failed.diagnostics()).extracting(Diagnostic::code)
                    .doesNotContain("clustering.load_error", "clustering.invalidate_error", "clustering.lineage_reset");
            fixture.removeObstruction(obstruction);
            assertThat(fixture.ownedBytes()).isEqualTo(oldBytes);

            var repaired = fixture.index();

            assertThat(repaired.generationId()).isNotEqualTo(failed.generationId());
            assertFullUpgrade(repaired);
            assertUpgraded(fixture, old, repaired);
            assertThat(hookCalls.get()).isEqualTo(1);
            assertTrueNoop(fixture, repaired);
            assertThat(hookCalls.get()).isEqualTo(1);
        }
    }

    @Test
    void realCurrentProducerAllowsReuseAndPreservesCommittedBytes(@TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            var prior = fixture.index();
            var produced = fixture.state();
            String signature = produced.projectionSignature();
            assertThat(signature).matches(CURRENT_GRAMMAR);
            assertThat(cache(fixture).clusteringProjectionSignature()).isEqualTo(signature);
            assertProjection(fixture, digest(signature));
            assertHealthy(prior);
            var bytes = fixture.ownedBytes();
            assertThat(ClusterIndexingLifecycle.canReuse(fixture.workspace(), signature, Optional.of(prior))).isTrue();
            assertThat(ClusterIndexingLifecycle.canSkipNoOp(fixture.workspace(), true, signature, Optional.of(prior)))
                    .isTrue();
            assertThat(fixture.ownedBytes()).isEqualTo(bytes);
            fixture.neutralEdit();

            var reused = fixture.index();

            ClusterRuntimeFixture.assertIncremental(reused);
            assertThat(reused.generationId()).isNotEqualTo(prior.generationId());
            assertThat(reused.diagnostics()).anyMatch(d -> Boolean.TRUE.equals(d.details().get("clusteringSkipped")));
            fixture.assertPublished(reused);
            assertThat(fixture.state()).isEqualTo(produced);
            assertThat(fixture.ownedBytes()).isEqualTo(bytes);
            assertTrueNoop(fixture, reused);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("eligibilityCases")
    void onlyExactCurrentPolicyTokensAuthorizeBothReadOnlyPaths(String name, String expected,
            boolean eligible, @TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            var prior = fixture.index();
            var produced = fixture.state();
            // Empty evidence has no stored value: the storage codec permits null, not blank strings.
            String stored = expected == null || expected.isEmpty() ? null : expected;
            new ClusterPersistence().publish(fixture.workspace(), produced.snapshot(), produced.lineage(), stored);
            assertAvailable(fixture.state());
            assertThat(fixture.state().projectionSignature()).isEqualTo(stored);
            assertHealthy(prior);
            var before = fixture.ownedBytes();

            assertAll(name,
                    () -> assertThat(ClusterIndexingLifecycle.canReuse(fixture.workspace(), expected, Optional.of(prior)))
                            .as("projection reuse").isEqualTo(eligible),
                    () -> assertThat(ClusterIndexingLifecycle.canSkipNoOp(fixture.workspace(), true, expected,
                            Optional.of(prior))).as("whole-index NOOP").isEqualTo(eligible),
                    () -> assertThat(fixture.ownedBytes()).as("eligibility is read-only").isEqualTo(before));
        }
    }

    private static Stream<Arguments> eligibilityCases() {
        String hex = "0123456789abcdef".repeat(4);
        String prefix = "cluster-policy.v2:sha256:";
        return Stream.of(
                Arguments.of("current policy", prefix + hex, true),
                Arguments.of("old bare token", "sha256:" + hex, false),
                Arguments.of("older policy", "cluster-policy.v1:sha256:" + hex, false),
                Arguments.of("unknown future policy", "cluster-policy.v3:sha256:" + hex, false),
                Arguments.of("uppercase policy", "CLUSTER-POLICY.v2:sha256:" + hex, false),
                Arguments.of("uppercase digest", prefix + "ABCDEF0123456789".repeat(4), false),
                Arguments.of("nonhex digest", prefix + "g" + hex.substring(1), false),
                Arguments.of("short digest", prefix + hex.substring(1), false),
                Arguments.of("long digest", prefix + hex + "0", false),
                Arguments.of("trailing newline", prefix + hex + "\n", false),
                Arguments.of("missing algorithm marker", "cluster-policy.v2:" + hex, false),
                Arguments.of("empty evidence", "", false),
                Arguments.of("null evidence", null, false));
    }

    private static OldPolicy seedOldPolicy(ClusterRuntimeFixture fixture) throws Exception {
        var manifest = fixture.index();
        var produced = fixture.state();
        assertAvailable(produced);
        String producerToken = produced.projectionSignature();
        // The original implementation and the shared-prefix rollback mutation must reach behavior.
        assertThat(producerToken).matches("(?:cluster-policy\\.v2:)?sha256:[0-9a-f]{64}");
        String digest = digest(producerToken);
        assertProjection(fixture, digest);
        var originalCache = cache(fixture);
        assertThat(originalCache.clusteringProjectionSignature()).isEqualTo(producerToken);
        var mapper = new ObjectMapper();
        Path receiptPath = fixture.workspace().resolve("index-publication.json");
        ObjectNode originalReceipt = (ObjectNode) mapper.readTree(receiptPath.toFile());
        assertThat(originalReceipt.path("phase").asText()).isEqualTo("COMPLETE");
        assertThat(originalReceipt.path("cacheBytes").asLong())
                .isEqualTo(Files.size(FileFactCache.cachePath(fixture.workspace())));
        var originalPublication = GenerationPublication.inspect(fixture.root);
        String oldToken = "sha256:" + digest;
        new ClusterPersistence().publish(fixture.workspace(), produced.snapshot(), produced.lineage(), oldToken);
        FileFactCache.save(fixture.workspace(), withSignature(originalCache, oldToken));
        // Seeding an older token changes the gzip extent. Keep the historical generation's
        // receipt coherent so only cluster policy, rather than a broken cache receipt, blocks reuse.
        long oldCacheBytes = Files.size(FileFactCache.cachePath(fixture.workspace()));
        ObjectNode oldReceipt = originalReceipt.deepCopy();
        oldReceipt.put("cacheBytes", oldCacheBytes);
        mapper.writerWithDefaultPrettyPrinter().writeValue(receiptPath.toFile(), oldReceipt);
        ObjectNode resealedReceipt = (ObjectNode) mapper.readTree(receiptPath.toFile());
        assertThat(resealedReceipt.path("cacheBytes").asLong()).isEqualTo(oldCacheBytes);
        ObjectNode preservedReceiptFields = resealedReceipt.deepCopy();
        preservedReceiptFields.set("cacheBytes", originalReceipt.get("cacheBytes"));
        assertThat(preservedReceiptFields).as("only the gzip cache extent changes in the receipt")
                .isEqualTo(originalReceipt);
        var oldPublication = GenerationPublication.inspect(fixture.root);
        assertThat(oldPublication.reusable()).isTrue();
        assertThat(oldPublication.attributionEligible()).isTrue();
        assertThat(oldPublication.incomplete()).isFalse();
        assertThat(oldPublication.checking()).isFalse();
        assertThat(oldPublication.generation()).isEqualTo(manifest.generationId());
        assertThat(oldPublication).isEqualTo(originalPublication);

        var old = fixture.state();
        assertAvailable(old);
        assertThat(old.snapshot()).isEqualTo(produced.snapshot());
        assertThat(old.lineage()).isEqualTo(produced.lineage());
        assertThat(old.projectionSignature()).isEqualTo(oldToken);
        var reloaded = cache(fixture);
        assertThat(reloaded.clusteringProjectionSignature()).isEqualTo(old.projectionSignature());
        assertThat(withSignature(reloaded, producerToken)).as("every other cache field survives the seed")
                .isEqualTo(originalCache);
        var persistedManifest = fixture.manifests.load(IndexingCoordinator.manifestPath(fixture.root)).orElseThrow();
        assertThat(persistedManifest).isEqualTo(manifest);
        assertHealthy(persistedManifest);
        assertProjection(fixture, digest);
        return new OldPolicy(manifest, old, digest);
    }

    private static FileFactCache.CacheContents withSignature(FileFactCache.CacheContents cache, String signature) {
        return new FileFactCache.CacheContents(cache.header(), cache.entries(), cache.resolutionKeyIndex(),
                cache.boundedLinkTypes(), cache.unsafePluginSnapshots(), cache.committedContentFingerprints(),
                cache.committedSnapshotSignature(), signature);
    }

    private static FileFactCache.CacheContents cache(ClusterRuntimeFixture fixture) {
        return FileFactCache.load(fixture.workspace()).orElseThrow(() -> new AssertionError("loadable fact cache"));
    }

    private static void assertFullUpgrade(IndexingManifest result) {
        assertThat(result.diagnostics().stream().filter(d -> d.code().equals("index.incremental_fallback")))
                .singleElement().satisfies(d -> assertThat(d.details()).containsEntry("reason", "cluster_state_unverified"));
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("index.incremental_noop", "index.incremental_reindex");
    }

    private static void assertUpgraded(ClusterRuntimeFixture fixture, OldPolicy old, IndexingManifest result) {
        ClusterRuntimeFixture.assertNotSkipped(result);
        fixture.assertPublished(result);
        var current = fixture.state();
        assertAvailable(current);
        assertThat(result.generationId()).isNotEqualTo(old.manifest().generationId());
        assertThat(current.reference()).isNotEqualTo(old.state().reference());
        assertThat(current.snapshot().generationId()).isEqualTo(result.generationId());
        assertThat(ClusterRuntimeFixture.members(current)).containsExactlyElementsOf(ClusterRuntimeFixture.P1_MEMBERS);
        assertThat(current.projectionSignature()).matches(CURRENT_GRAMMAR)
                .isEqualTo("cluster-policy.v2:sha256:" + old.digest());
        assertThat(cache(fixture).clusteringProjectionSignature()).isEqualTo(current.projectionSignature());
        assertHealthy(result);
        assertThat(result.diagnostics()).extracting(Diagnostic::code).doesNotContain("clustering.lineage_reset");
        assertProjection(fixture, old.digest());
    }

    private static void assertTrueNoop(ClusterRuntimeFixture fixture, IndexingManifest expected) throws Exception {
        var bytes = fixture.ownedBytes();
        var state = fixture.state();
        var unchanged = fixture.index();
        assertThat(unchanged.generationId()).isEqualTo(expected.generationId());
        // NOOP carries the prior diagnostics, including an earlier upgrade's full-rebuild reason.
        assertThat(unchanged.diagnostics().getLast().code()).isEqualTo("index.incremental_noop");
        assertThat(fixture.state()).isEqualTo(state);
        assertThat(fixture.ownedBytes()).isEqualTo(bytes);
    }

    private static void assertHealthy(IndexingManifest manifest) {
        assertThat(manifest.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("clustering.load_error", "clustering.persist_error", "clustering.invalidate_error");
    }

    private static void assertAvailable(ClusterStateStore.LoadOutcome state) {
        assertThat(state.availability()).isEqualTo(ClusterStateStore.Availability.AVAILABLE);
        assertThat(state.recovered()).isFalse();
        assertThat(state.reference()).isNotNull();
        assertThat(state.failure()).isNull();
        assertThat(state.pendingInvalidation()).isFalse();
        assertThat(state.intentionalReset()).isFalse();
    }

    private static void assertProjection(ClusterRuntimeFixture fixture, String expectedDigest) {
        var graph = fixture.graphs.load(IndexingCoordinator.graphSnapshotPath(fixture.root));
        assertThat(graph.artifacts()).extracting(Artifact::id)
                .containsExactlyInAnyOrderElementsOf(ClusterRuntimeFixture.P1_MEMBERS);
        assertThat(graph.artifacts()).extracting(Artifact::kind).containsOnly("java.class");
        List<String> edges = new ArrayList<>();
        for (var link : graph.linksUnboundedScan()) {
            assertThat(link.type()).isEqualTo("calls");
            assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
            edges.add(link.sourceId() + " -> " + link.targetId());
        }
        assertThat(edges).containsExactlyInAnyOrder("java.class:Billing -> java.class:Orders",
                "java.class:Orders -> java.class:Stock");
        // These exact edges have owned degrees 1,2,1. At percentile .98 the threshold is 2,
        // so no degree exceeds it: a hub-weight fix cannot accidentally supply the upgrade.
        assertThat(ClusteringConfig.defaults().hubDegreeThresholdPercentile()).isEqualTo(0.98);
        String fresh = projectionStep().projectionSignature(graph, null).orElseThrow();
        assertThat(digest(fresh)).isEqualTo(expectedDigest);
    }

    private static DefaultClusterIndexingStep projectionStep() {
        return new DefaultClusterIndexingStep(new ClusteringLinkScope(Map.of("calls", LinkTypeTier.STRUCTURAL_STRONG),
                Map.of("java.class", ClusterRuntimeFixture.PLUGIN)), ClusteringConfig.defaults().withAlgorithm("wcc"));
    }

    private static String digest(String signature) {
        return signature.substring(signature.lastIndexOf(':') + 1);
    }

    private record OldPolicy(IndexingManifest manifest, ClusterStateStore.LoadOutcome state, String digest) { }
}
