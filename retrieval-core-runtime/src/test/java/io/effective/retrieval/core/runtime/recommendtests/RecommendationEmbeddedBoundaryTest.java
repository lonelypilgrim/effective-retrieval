package io.effective.retrieval.core.runtime.recommendtests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.fixcontext.FixContextService;
import io.effective.retrieval.core.runtime.fixcontext.Intent;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecommendationEmbeddedBoundaryTest {
    @TempDir Path root;

    @Test
    void embeddedLeanPreservesKnownCallEvidenceWhenStandaloneRowCannotFit() {
        String subject = "java.method:org.x.Service#work()";
        String test = "test.junit.method:org.x.Tests#work()";
        var snapshot = RecommendTestsFixtures.builder().method(subject, "work")
                .testMethod(test, "work", "界".repeat(90000) + "/src/test/java/Tests.java")
                .link(test, subject, "calls", Confidence.INFERRED).build();
        GraphSnapshotStore store = new GraphSnapshotStore(); store.save(IndexingCoordinator.graphSnapshotPath(root), snapshot);
        var packet = new FixContextService().assemble(root, subject, null, Intent.NEUTRAL, store);
        assertThat(packet.testView().coverageGap()).isFalse();
        assertThat(packet.testView().status()).isEqualTo("ok");
        assertThat(packet.testView().countsByTier()).isEqualTo(Map.of("call-evidence", 1));
        assertThat(packet.testView().omittedByTier()).isEmpty();
        assertThat(packet.testView().directEvidenceTests()).extracting(RecommendedTest::testId).containsExactly(test);
        RecommendTestsResult standalone = new RecommendTestsReadModel().recommend(snapshot, List.of(subject), false, 50);
        assertThat(standalone.status()).isEqualTo("recommend_tests.delivery_refused");
    }

    @Test
    void embeddedCountKnowledgeIsRestoredBeforeItsOwnThreePerTierLean() {
        String subject = "java.method:org.x.Service#" + "界".repeat(3000);
        var builder = RecommendTestsFixtures.builder().method(subject, "work");
        for (int i = 0; i < 50; i++) {
            String test = "test.junit.method:org.x.Tests#test%03d()".formatted(i);
            builder.testMethod(test, "test" + i, "app/src/test/java/Tests.java")
                    .link(test, subject, "calls", Confidence.INFERRED);
        }
        GraphSnapshotStore store = new GraphSnapshotStore(); store.save(IndexingCoordinator.graphSnapshotPath(root), builder.build());
        var packet = new FixContextService().assemble(root, subject, null, Intent.NEUTRAL, store);
        assertThat(packet.testView().coverageGap()).isFalse();
        assertThat(packet.testView().countsByTier()).isEqualTo(Map.of("call-evidence", 50));
        assertThat(packet.testView().omittedByTier()).isEmpty();
        assertThat(packet.testView().status()).isEqualTo("ok");
    }
}
