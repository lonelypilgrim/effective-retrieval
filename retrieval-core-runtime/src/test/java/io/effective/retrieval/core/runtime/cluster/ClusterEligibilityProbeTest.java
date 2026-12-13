package io.effective.retrieval.core.runtime.cluster;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.cluster.core.ClusterPersistence;
import io.effective.retrieval.cluster.core.ClusterSnapshotLoadException;
import io.effective.retrieval.cluster.core.ClusterStateStore;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

/** Boundary oracles for the shared reuse predicate; eligibility must never repair or retire storage. */
class ClusterEligibilityProbeTest {
    @Test
    void equalButUnrecognizedSignatureCannotAuthorizeEitherReusePath(@TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            var prior = fixture.index();
            var produced = fixture.state();
            assertThat(produced.projectionSignature()).matches("cluster-policy[.]v2:sha256:[0-9a-f]{64}");
            new ClusterPersistence().publish(fixture.workspace(), produced.snapshot(), produced.lineage(), "opaque");
            assertThat(fixture.state().available()).isTrue();
            assertThat(fixture.state().projectionSignature()).isEqualTo("opaque");
            var bytes = fixture.ownedBytes();

            assertThat(ClusterIndexingLifecycle.canReuse(fixture.workspace(), "opaque", Optional.of(prior)))
                    .as("equality alone does not establish the known SHA-256 signature contract").isFalse();
            assertThat(ClusterIndexingLifecycle.canSkipNoOp(fixture.workspace(), true, "opaque", Optional.of(prior)))
                    .isFalse();

            assertThat(fixture.ownedBytes()).isEqualTo(bytes);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void missingPriorCannotMeanNoPendingWarning(boolean enabled, @TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, enabled)) {
            var manifest = fixture.index();
            String expected = fixture.state().projectionSignature();
            var before = fixture.ownedBytes();
            assertThat(ClusterIndexingLifecycle.canSkipNoOp(fixture.workspace(), enabled, expected,
                    Optional.of(manifest))).as("healthy enabled/disabled positive control").isTrue();

            assertThat(ClusterIndexingLifecycle.canSkipNoOp(fixture.workspace(), enabled, expected, Optional.empty()))
                    .isFalse();
            assertThat(ClusterIndexingLifecycle.canReuse(fixture.workspace(), expected, Optional.empty())).isFalse();

            assertThat(fixture.ownedBytes()).isEqualTo(before);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"orphan", "retired", "invalidating", "legacy"})
    void eligibilityIsReadOnlyAcrossNonactiveStorage(String storage, @TempDir Path root) throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, !storage.equals("orphan"))) {
            var prior = fixture.index();
            String expected = fixture.state().projectionSignature();
            if (storage.equals("orphan")) {
                Files.createDirectories(fixture.stateDirectory());
                Files.writeString(fixture.stateDirectory().resolve("slot.tmp"), "uncommitted orphan");
                expected = "cluster-policy.v2:sha256:" + "a".repeat(64);
            } else if (storage.equals("retired")) {
                assertThat(new ClusterPersistence().invalidate(fixture.workspace()).retired()).isTrue();
                Files.writeString(fixture.stateDirectory().resolve("slot.tmp"), "retired unreachable leftover");
            } else if (storage.equals("invalidating")) {
                fixture.obstruct("cluster-snapshot.json");
                var invalidation = new ClusterPersistence().invalidate(fixture.workspace());
                assertThat(invalidation.retired()).isFalse();
                assertThat(invalidation.intentDurable()).isTrue();
            } else {
                try (var paths = Files.walk(fixture.stateDirectory())) {
                    for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                        Files.delete(path);
                    }
                }
            }
            var bytes = fixture.ownedBytes();
            var times = ownedTimes(fixture.workspace());

            assertThat(ClusterIndexingLifecycle.canReuse(fixture.workspace(), expected, Optional.of(prior))).isFalse();
            assertThat(ClusterIndexingLifecycle.canSkipNoOp(fixture.workspace(), true, expected, Optional.of(prior)))
                    .isFalse();
            assertThat(ClusterIndexingLifecycle.canSkipNoOp(fixture.workspace(), false, expected, Optional.of(prior)))
                    .as("only an authoritative retired marker is proven absence among these fixtures")
                    .isEqualTo(storage.equals("retired"));

            assertThat(fixture.ownedBytes()).isEqualTo(bytes);
            assertThat(ownedTimes(fixture.workspace())).isEqualTo(times);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"clustering.load_error", "clustering.persist_error", "clustering.invalidate_error"})
    void unresolvedPriorWarningBlocksBothEnabledPathsAndDisabledNoop(String code, @TempDir Path root)
            throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            var prior = fixture.index();
            String expected = fixture.state().projectionSignature();
            var pending = withWarning(prior, code);
            var before = fixture.ownedBytes();
            assertThat(ClusterIndexingLifecycle.canReuse(fixture.workspace(), expected, Optional.of(prior))).isTrue();

            assertThat(ClusterIndexingLifecycle.canReuse(fixture.workspace(), expected, Optional.of(pending))).isFalse();
            assertThat(ClusterIndexingLifecycle.canSkipNoOp(fixture.workspace(), true, expected, Optional.of(pending)))
                    .isFalse();
            assertThat(fixture.ownedBytes()).isEqualTo(before);

            assertThat(new ClusterPersistence().invalidate(fixture.workspace()).retired()).isTrue();
            var retiredBytes = fixture.ownedBytes();
            assertThat(ClusterIndexingLifecycle.canSkipNoOp(fixture.workspace(), false, expected, Optional.of(prior)))
                    .isTrue();
            assertThat(ClusterIndexingLifecycle.canSkipNoOp(fixture.workspace(), false, expected, Optional.of(pending)))
                    .isFalse();
            assertThat(fixture.ownedBytes()).isEqualTo(retiredBytes);
        }
    }

    @ParameterizedTest(name = "primaryClusterId {0}, valid prior={1}")
    @CsvSource({"missing,false", "null,false", "missing,true", "null,true"})
    void missingPrimaryMembershipCannotAuthorizeReuse(String defect, boolean hasPrior, @TempDir Path root)
            throws Exception {
        try (var fixture = new ClusterRuntimeFixture(root, true)) {
            var firstManifest = fixture.index();
            var first = fixture.state();
            var manifest = hasPrior ? fixture.forcedIndex() : firstManifest;
            var current = fixture.state();
            String expected = current.projectionSignature();
            assertThat(expected).matches("cluster-policy[.]v2:sha256:[0-9a-f]{64}").isEqualTo(first.projectionSignature());
            assertThat(ClusterIndexingLifecycle.canReuse(fixture.workspace(), expected, Optional.of(manifest)))
                    .as("the unchanged real producer state is eligible before structural damage").isTrue();
            if (hasPrior) {
                assertThat(current.reference()).isNotEqualTo(first.reference());
            }
            ObjectMapper mapper = new ObjectMapper();
            Path slot = fixture.currentSlot();
            ObjectNode container = (ObjectNode) mapper.readTree(slot.toFile());
            ObjectNode membership = (ObjectNode) container.path("snapshot").path("memberships")
                    .get(ClusterRuntimeFixture.FIRST);
            assertThat(membership.path("primaryClusterId").asText()).isNotBlank();
            if (defect.equals("missing")) {
                membership.remove("primaryClusterId");
            } else {
                membership.putNull("primaryClusterId");
            }
            mapper.writerWithDefaultPrettyPrinter().writeValue(slot.toFile(), container);
            var bytes = fixture.ownedBytes();
            var times = ownedTimes(fixture.workspace());

            var loaded = new ClusterPersistence().loadDetailed(fixture.workspace());

            assertAll("structural damage must not authorize a healthy reuse or write during the probe",
                    () -> assertThat(loaded.availability()).isEqualTo(hasPrior
                            ? ClusterStateStore.Availability.RECOVERED : ClusterStateStore.Availability.UNAVAILABLE),
                    () -> assertThat(ClusterIndexingLifecycle.canReuse(fixture.workspace(), expected,
                            Optional.of(manifest))).isFalse(),
                    () -> assertThat(ClusterIndexingLifecycle.canSkipNoOp(fixture.workspace(), true, expected,
                            Optional.of(manifest))).isFalse(),
                    () -> {
                        if (hasPrior) {
                            assertThat(loaded.reference()).isEqualTo(first.reference());
                            assertThat(loaded.snapshot()).isEqualTo(first.snapshot());
                            assertThat(loaded.lineage()).isEqualTo(first.lineage());
                            assertThat(loaded.projectionSignature()).isEqualTo(expected);
                        } else {
                            assertThat(loaded.snapshot()).isNull();
                            assertThat(loaded.reference()).isNull();
                            assertThat(loaded.failure()).isNotNull();
                            assertThat(loaded.failure().category()).isEqualTo(ClusterSnapshotLoadException.Category.CORRUPT);
                        }
                    },
                    () -> assertThat(fixture.ownedBytes()).isEqualTo(bytes),
                    () -> assertThat(ownedTimes(fixture.workspace())).isEqualTo(times));
        }
    }

    private static IndexingManifest withWarning(IndexingManifest prior, String code) {
        List<Diagnostic> diagnostics = new ArrayList<>(prior.diagnostics());
        diagnostics.add(new Diagnostic(code, DiagnosticSeverity.WARN, "Unresolved cluster storage operation",
                List.of(), null, List.of(), "Resolve the storage obstruction and reindex.",
                prior.generationId(), "clustering"));
        return new IndexingManifest(prior.generationId(), prior.artifactCount(), prior.kindCounts(),
                prior.pluginStatuses(), diagnostics, prior.diagnosticSummaries(), prior.completedAt(),
                prior.rootOriginCounts(), prior.profileRoots(), prior.linkCount(), prior.linkTypeCounts(),
                prior.activePlugins(), prior.elapsedMillis(), prior.graphLinkCount(), prior.frameworkSelections(),
                prior.engineIndexSchemaVersion(), prior.luceneMajorMinor(), prior.producerBuild(),
                prior.censusSchemaVersion(), prior.coverageCensus());
    }

    private static Map<String, FileTime> ownedTimes(Path workspace) throws IOException {
        Map<String, FileTime> times = new TreeMap<>();
        for (String name : List.of("cluster-state", "cluster-snapshot.json", "cluster-lineage.json")) {
            Path owned = workspace.resolve(name);
            if (Files.exists(owned, LinkOption.NOFOLLOW_LINKS)) {
                try (var paths = Files.walk(owned)) {
                    for (Path path : paths.toList()) {
                        times.put(workspace.relativize(path).toString(), Files.getLastModifiedTime(path));
                    }
                }
            }
        }
        return times;
    }
}
