package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.IndexAttemptFailure;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.mybatis.MyBatisRetrievalPlugin;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.tests.MyBatisPublication420Fixture.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisPublication420CommitFaultTest {
    private static final String INCOMPLETE = "index.publication_incomplete";

    @TempDir Path root;
    @TempDir Path oracle;

    @Test
    void lateGraphFailureRejectsBothOldAndCandidateIdsUntilFreshPublication() throws Exception {
        xmlInputs(root, "old_orders");
        var lucene = new LuceneArtifactSearch();
        var graphs = new FailingGraphStore();
        String prior;
        String abandoned;
        try (var writer = new MyBatisPublication420Fixture(root, lucene, graphs, new MyBatisRetrievalPlugin())) {
            prior = writer.publish().generationId();
            var priorStores = writer.stores();
            writer.assertXmlFacts(OLD, NEXT, "old_orders");
            xmlTarget(root, "new_orders");
            graphs.fail = true;

            var failed = writer.service.indexProject(root);

            abandoned = assertPublicationFailure(failed, "graph");
            assertThat(abandoned).isNotEqualTo(prior);
            assertThat(graphs.denied).hasSize(1);
            var candidateGraph = graphs.denied.getFirst();
            assertThat(candidateGraph.artifactGenerationId()).isEqualTo(abandoned);
            assertThat(candidateGraph.graphGenerationId()).isEqualTo(abandoned);
            assertThat(candidateGraph.linksFrom(XML_READ)).extracting(Link::targetId, Link::type)
                    .containsExactlyInAnyOrder(tuple(NEXT, "reads"), tuple(AUDIT, "reads"));
            assertThat(candidateGraph.linksFrom(XML_WRITE)).extracting(Link::targetId, Link::type)
                    .containsExactlyInAnyOrder(tuple(NEXT, "writes"), tuple(QUEUE, "reads"));

            // Commit order matters: the raw Lucene candidate exists, but no facade may serve a mixed pair.
            assertThat(LuceneArtifactSearch.liveCommitGeneration(writer.workspace())).contains(abandoned);
            assertThat(lucene.getById(NEXT)).map(Artifact::id).contains(NEXT);
            assertThat(lucene.getById(OLD)).isEmpty();
            assertThat(writer.manifest().generationId()).isEqualTo(prior);
            assertThat(writer.graph().graphGenerationId()).isEqualTo(prior);
            assertThat(writer.graph().artifact(OLD)).isPresent();
            assertThat(writer.graph().artifact(NEXT)).isEmpty();
            assertThat(Files.readAllBytes(IndexingCoordinator.manifestPath(root))).isEqualTo(priorStores.manifest());
            assertThat(Files.readAllBytes(IndexingCoordinator.graphSnapshotPath(root))).isEqualTo(priorStores.graph());
            assertThat(Files.readAllBytes(FileFactCache.cachePath(writer.workspace()))).isEqualTo(priorStores.cache());
            assertUnreadable(writer, prior);
        }

        try (var restarted = new MyBatisPublication420Fixture(root, new MyBatisRetrievalPlugin())) {
            var loaded = restarted.service.loadStoredIndex(root);
            assertThat(loaded.freshness()).isEqualTo("STALE");
            assertThat(loaded.artifactGenerationId()).isNull();
            assertThat(loaded.graphGenerationId()).isNull();
            assertThat(loaded.diagnostics()).extracting(Diagnostic::code).containsExactly(INCOMPLETE);
            assertUnreadable(restarted, prior);

            var recovered = restarted.publish();

            assertThat(recovered.generationId()).isNotIn(prior, abandoned);
            assertThat(recovered.diagnostics()).anySatisfy(d -> {
                assertThat(d.code()).isEqualTo("index.incremental_fallback");
                assertThat(d.details()).containsEntry("reason", "unverified_generation_cache");
            });
            restarted.assertXmlFacts(NEXT, OLD, "new_orders");
            var statements = List.of(XML_READ, XML_WRITE);
            var tables = Set.of(OLD, NEXT, AUDIT, QUEUE);
            restarted.assertFreshParity(oracle, statements, tables, XML_MAPPER, XML_PARTS);
            restarted.assertNoEdit(statements, tables);
        }
    }

    @Test
    void luceneWriteRefusalLeavesRawPriorButPendingReceiptStillBlocksReads() throws Exception {
        javaInputs(root, "old_orders");
        var lucene = new FailingLucene();
        try (var writer = new MyBatisPublication420Fixture(root, lucene, new GraphSnapshotStore(),
                new MyBatisRetrievalPlugin())) {
            String prior = writer.publish().generationId();
            var original = writer.observe(List.of(JAVA_WRITE), Set.of(OLD, NEXT, QUEUE));
            var priorStores = writer.stores();
            javaTarget(root, "new_orders");
            lucene.fail = true;

            var failed = writer.service.indexProject(root);

            String attempted = assertPublicationFailure(failed, "lucene");
            assertThat(attempted).isNotEqualTo(prior);
            assertThat(lucene.denied).isEqualTo(1);
            assertThat(lucene.currentGenerationId()).contains(prior);
            assertThat(LuceneArtifactSearch.liveCommitGeneration(writer.workspace())).contains(prior);
            assertThat(lucene.getById(OLD)).map(Artifact::id).contains(OLD);
            assertThat(lucene.getById(NEXT)).isEmpty();
            assertThat(Files.readAllBytes(IndexingCoordinator.graphSnapshotPath(root))).isEqualTo(priorStores.graph());
            assertThat(Files.readAllBytes(FileFactCache.cachePath(writer.workspace()))).isEqualTo(priorStores.cache());
            assertThat(writer.observe(List.of(JAVA_WRITE), Set.of(OLD, NEXT, QUEUE))).isEqualTo(original);
            assertUnreadable(writer, prior);

            lucene.fail = false;
            var recovered = writer.publish();

            assertThat(recovered.generationId()).isNotIn(prior, attempted);
            writer.assertJavaFacts(NEXT, OLD, "new_orders");
            writer.assertColdHits(recovered.generationId(), Set.of(JAVA_WRITE, NEXT, QUEUE), Set.of(OLD));
            writer.assertFreshParity(oracle, List.of(JAVA_WRITE), Set.of(OLD, NEXT, QUEUE), JAVA_MAPPER, JAVA_SQL);
        }
    }

    private static String assertPublicationFailure(RetrievalStatus failed, String stage) {
        assertThat(failed.freshness()).isEqualTo("FAILED");
        assertThat(failed.artifactGenerationId()).isNull();
        assertThat(failed.graphGenerationId()).isNull();
        assertThat(failed.diagnostics()).extracting(Diagnostic::code).containsExactly(INCOMPLETE);
        var diagnostic = failed.diagnostics().getFirst();
        assertThat(diagnostic.details()).isEqualTo(Map.of("stage", stage,
                "attemptedGenerationId", diagnostic.generationId()));
        return diagnostic.generationId();
    }

    private static void assertUnreadable(MyBatisPublication420Fixture index, String prior) {
        var state = GenerationPublication.inspect(index.root);
        assertThat(state.generation()).isNull();
        assertThat(state.priorGeneration()).isEqualTo(prior);
        assertThat(state.incomplete()).isTrue();
        assertThat(state.reusable()).isFalse();
        assertThat(state.attributionEligible()).isFalse();
        assertThat(index.service.status().freshness()).isEqualTo("STALE");
        for (String id : List.of(OLD, NEXT)) {
            assertThatThrownBy(() -> index.service.getArtifact(id)).isInstanceOfSatisfying(
                    IndexAttemptFailure.class, ex -> {
                        assertThat(ex.diagnostic().code()).isEqualTo(INCOMPLETE);
                        assertThat(ex.diagnostic().details()).isEqualTo(Map.of("stage", "read",
                                "attemptedGenerationId", prior));
                    });
        }
    }

    private static final class FailingGraphStore extends GraphSnapshotStore {
        final List<GraphSnapshot> denied = new java.util.ArrayList<>();
        boolean fail;

        @Override
        public void save(Path path, GraphSnapshot candidate) {
            if (fail) {
                denied.add(candidate);
                throw new IllegalStateException("controlled failure after Lucene commit");
            }
            super.save(path, candidate);
        }
    }

    private static final class FailingLucene extends LuceneArtifactSearch {
        boolean fail;
        int denied;

        @Override
        public synchronized void indexFullRebuildToWorkspace(Path workspace, List<Artifact> artifacts,
                String generation) {
            rejectIfArmed(artifacts);
            super.indexFullRebuildToWorkspace(workspace, artifacts, generation);
        }

        @Override
        public synchronized Set<String> applyIncremental(Path workspace, List<String> evicted,
                List<Artifact> changed, String generation) {
            rejectIfArmed(changed);
            return super.applyIncremental(workspace, evicted, changed, generation);
        }

        private void rejectIfArmed(List<Artifact> candidate) {
            if (fail) {
                assertThat(candidate).extracting(Artifact::id).contains(NEXT).doesNotContain(OLD);
                assertThat(candidate).filteredOn(a -> a.id().equals(NEXT)).singleElement().satisfies(table ->
                        assertThat(table.evidence()).extracting(e -> e.confidence()).containsExactly(Confidence.INFERRED));
                denied++;
                throw new IllegalStateException("controlled failure before Lucene commit");
            }
        }
    }
}
