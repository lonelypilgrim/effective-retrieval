package io.effective.retrieval.core.runtime.service;

import static io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.output.ImpactOriginsProjection;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.ImpactPublicationFixture;
import io.effective.retrieval.core.runtime.index.IndexAttemptFailure;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MultiOriginPublicationTest {
    @TempDir Path root;

    private static ImpactQuery page(String cursor) {
        return new ImpactQuery(null, List.of(A, B), null, false, RetrievalControls.defaults().withMaxResults(2), cursor);
    }

    private static void refused(ImpactResult result) {
        assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("retrieval.stale_generation");
        assertThat(result.freshnessState()).isEqualTo(GenerationFreshnessState.STALE);
        assertThat(result.pageInfo()).isNull();
        assertThat(result.continuation()).isNull();
        assertThat(result.impacted()).isEmpty();
        assertThat(result.origins().entries()).isEmpty();
        assertThat(ImpactOriginsProjection.fields(result.origins())).doesNotContainKey("cursorFingerprint");
    }

    @Test void oldTokenRestartsAfterGenerationChangeWithTheSameOrigins() {
        var before = indexed(root);
        var initial = before.impact(page(null));
        var after = indexed(root, List.of(), List.of(), new LuceneArtifactSearch(), new GraphSnapshotStore(), "g2");
        var result = after.impact(page(initial.continuation().cursor()));
        assertThat(result.diagnostics()).extracting(Diagnostic::code).contains("impact.cursor_origin_mismatch");
        assertThat(result.impacted()).isEqualTo(initial.impacted());
        assertThat(result.continuation().cursor()).isNotEqualTo(initial.continuation().cursor());
    }

    @Test void aDifferentLoadedOwnerIsRefusedEvenWithTheSameGraphId() {
        var service = indexed(root);
        var store = new GraphSnapshotStore();
        store.save(IndexingCoordinator.graphSnapshotPath(root),
                store.build("unrelated-owner", "generation-1", List.of(), List.of()));
        refused(service.impact(page("bad")));
    }

    @Test void changingTheLiveOwnerDuringContributionDiscardsTransientWarnings() {
        var lucene = new LuceneArtifactSearch() {
            boolean changed;
            @Override public synchronized Optional<Artifact> getById(String id) {
                changed = true;
                return super.getById(id);
            }
            @Override public synchronized Optional<String> currentGenerationId() {
                return changed ? Optional.of("g2") : super.currentGenerationId();
            }
        };
        var service = indexed(root, List.of(), List.of(), lucene, new GraphSnapshotStore(), "generation-1");
        var result = service.impact(page("bad"));
        assertThat(lucene.changed).isTrue();
        refused(result);
    }

    @Test void bothTerminalAndNonterminalPagesCarryOneOpaqueValueChargedExactlyOnce() {
        var service = ImpactPublicationFixture.indexed(root, new GraphSnapshotStore(), "fixed");
        var first = service.impact(page(null));
        var second = service.impact(page(first.continuation().cursor()));
        var last = service.impact(page(second.continuation().cursor()));
        assertThat(last.continuation()).isNull();
        var identity = first.origins().identity();
        assertThat(identity.fingerprint()).matches("[0-9a-f]{64}");
        assertThat(identity.artifactGeneration()).isEqualTo("fixed");
        assertThat(identity.graphGeneration()).isEqualTo("fixed");
        assertThat(identity.servingEpoch()).isEqualTo(GenerationPublication.inspect(root).servingEpoch());
        for (var part : List.of(first, second, last)) {
            assertThat(part.origins().identity()).isEqualTo(identity);
            var fields = ImpactOriginsProjection.fields(part.origins());
            assertThat(fields).containsEntry("cursorFingerprint", identity.fingerprint())
                    .doesNotContainKeys("identity", "artifactGeneration", "graphGeneration", "servingEpoch");
            assertThat(part.pageInfo().byteEstimate()).isEqualTo(
                    io.effective.retrieval.core.runtime.shaping.ResponseEstimator.impactBytes(part.impacted())
                    + io.effective.retrieval.core.runtime.shaping.ResponseEstimator.impactOriginsBytes(part.origins()));
        }
    }

    @Test void sameGenerationRepublicationInvalidatesTheEarlierToken() {
        var service = ImpactPublicationFixture.indexed(root, new GraphSnapshotStore(), "fixed");
        String earlier = GenerationPublication.inspect(root).servingEpoch();
        var first = service.impact(page(null));
        var second = service.impact(page(first.continuation().cursor()));
        assertThat(second.impacted()).extracting(ImpactHop::artifactId).containsExactly(C2, Z);
        ImpactPublicationFixture.publish(root, "fixed");
        assertThat(GenerationPublication.inspect(root).servingEpoch()).isNotEqualTo(earlier);
        var restarted = service.impact(page(first.continuation().cursor()));
        assertThat(restarted.diagnostics()).extracting(Diagnostic::code).contains("impact.cursor_origin_mismatch");
        assertThat(restarted.impacted()).isEqualTo(first.impacted());
        assertThat(restarted.continuation().cursor()).isNotEqualTo(first.continuation().cursor());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void verifiedReadCannotRelabelOldRowsDuringPublication(boolean beforeLoad) throws Exception {
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var store = new GraphSnapshotStore() {
            @Override public GraphSnapshot load(Path file) {
                if (beforeLoad) pause();
                var snapshot = super.load(file);
                if (!beforeLoad) pause();
                return snapshot;
            }
            private void pause() {
                reached.countDown();
                try {
                    if (!release.await(15, TimeUnit.SECONDS)) throw new AssertionError("writer never released reader");
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(ex);
                }
            }
        };
        var reader = ImpactPublicationFixture.indexed(root, store, "fixed");
        var result = CompletableFuture.supplyAsync(() -> reader.impact(page("bad")));
        try {
            assertThat(reached.await(15, TimeUnit.SECONDS)).isTrue();
            ImpactPublicationFixture.publish(root, "fixed");
        } finally {
            release.countDown();
        }
        assertThatThrownBy(() -> result.get(15, TimeUnit.SECONDS))
                .cause().isInstanceOfSatisfying(IndexAttemptFailure.class,
                        ex -> assertThat(ex.diagnostic().code()).isEqualTo("index.publication_incomplete"));
        assertThat(reader.impact(page(null)).impacted()).extracting(ImpactHop::artifactId).containsExactly(T, C1);
    }
}
