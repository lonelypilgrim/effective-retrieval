package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.plugin.mybatis.MyBatisRetrievalPlugin;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.tests.MyBatisPublication420Fixture.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisPublication420AbortTest {
    @TempDir Path root;
    @TempDir Path oracle;

    @Test
    void abortAfterAnnotationAnalysisRetainsOldWriteWhileCandidateIsKnown() throws Exception {
        javaInputs(root, "old_orders");
        var plugin = new FaultPlugin();
        try (var index = new MyBatisPublication420Fixture(root, plugin)) {
            String prior = index.publish().generationId();
            index.assertJavaFacts(OLD, NEXT, "old_orders");
            var before = index.stores();
            var original = index.observe(List.of(JAVA_WRITE), Set.of(OLD, NEXT, QUEUE));
            var priorHash = index.cache().entries().get(JAVA_SQL).contentHash();
            var declaration = Files.readAllBytes(root.resolve(JAVA_MAPPER));
            javaTarget(root, "new_orders");

            int beforeArtifactRuns = plugin.artifactRuns;
            int beforeLinkRuns = plugin.linkRuns;
            plugin.afterArtifacts = artifacts -> {
                assertThat(artifacts).extracting(Artifact::id).contains(NEXT).doesNotContain(OLD);
                assertThat(artifacts).filteredOn(a -> a.id().equals(JAVA_WRITE)).singleElement()
                        .satisfies(statement -> assertThat(statement.fields())
                                .containsEntry("tables", List.of("new_orders", "work_queue")));
                throw abort(JAVA_WRITE, JAVA_SQL, "cancelled");
            };
            var failed = index.service.indexProject(root);

            assertAbort(failed, prior, JAVA_WRITE, JAVA_SQL, "cancelled");
            assertThat(plugin.artifactRuns).isEqualTo(beforeArtifactRuns + 1);
            assertThat(plugin.linkRuns).isEqualTo(beforeLinkRuns);
            index.assertRetained(before);
            assertThat(index.observe(List.of(JAVA_WRITE), Set.of(OLD, NEXT, QUEUE))).isEqualTo(original);
            index.assertJavaFacts(OLD, NEXT, "old_orders");
            index.assertColdHits(prior, Set.of(JAVA_WRITE, OLD, QUEUE), Set.of(NEXT));

            plugin.afterArtifacts = artifacts -> {};
            String recovered = index.publish().generationId();

            assertThat(recovered).isNotEqualTo(prior);
            assertThat(index.cache().entries().get(JAVA_SQL).contentHash()).isNotEqualTo(priorHash);
            assertThat(Files.readAllBytes(root.resolve(JAVA_MAPPER))).isEqualTo(declaration);
            assertThat(index.cache().committedContentFingerprints()).containsKeys(JAVA_WRITE, NEXT)
                    .doesNotContainKey(OLD);
            index.assertJavaFacts(NEXT, OLD, "new_orders");
            index.assertColdHits(recovered, Set.of(JAVA_WRITE, NEXT, QUEUE), Set.of(OLD));
            index.assertFreshParity(oracle, List.of(JAVA_WRITE), Set.of(OLD, NEXT, QUEUE), JAVA_MAPPER, JAVA_SQL);
            index.assertNoEdit(List.of(JAVA_WRITE), Set.of(OLD, NEXT, QUEUE));
        }
    }

    @Test
    void blockedLinkAbortKeepsPriorReadableAndColdRetryCanPublishTwoConsumers() throws Exception {
        xmlInputs(root, "old_orders");
        var plugin = new FaultPlugin();
        String prior;
        try (var writer = new MyBatisPublication420Fixture(root, plugin)) {
            prior = writer.publish().generationId();
            writer.assertXmlFacts(OLD, NEXT, "old_orders");
            var original = writer.observe(List.of(XML_READ, XML_WRITE), Set.of(OLD, NEXT, QUEUE, AUDIT));
            var priorStores = writer.stores();
            xmlTarget(root, "new_orders");
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            plugin.afterLinks = links -> {
                assertThat(links).filteredOn(link -> link.targetId().equals(NEXT))
                        .extracting(Link::sourceId, Link::type).containsExactlyInAnyOrder(
                                tuple(XML_READ, "reads"), tuple(XML_WRITE, "writes"));
                assertThat(links).extracting(Link::targetId).doesNotContain(OLD);
                entered.countDown();
                waitFor(release);
                throw abort(XML_WRITE, XML_PARTS, "watchdog");
            };

            try (var executor = Executors.newVirtualThreadPerTaskExecutor();
                    var reader = new MyBatisPublication420Fixture(root, new MyBatisRetrievalPlugin())) {
                var attempt = executor.submit(() -> writer.service.indexProject(root));
                try {
                    assertThat(entered.await(10, TimeUnit.SECONDS)).as("real MyBatis links produced").isTrue();
                    var state = GenerationPublication.inspect(root);
                    assertThat(state.generation()).isEqualTo(prior);
                    assertThat(state.checking()).isTrue();
                    assertThat(state.incomplete()).isFalse();
                    assertThat(state.servingEpoch()).isEqualTo(priorStores.servingEpoch());

                    var loaded = reader.service.loadStoredIndex(root);
                    assertThat(loaded.artifactGenerationId()).isEqualTo(prior);
                    assertThat(loaded.graphGenerationId()).isEqualTo(prior);
                    reader.assertXmlFacts(OLD, NEXT, "old_orders");
                    assertThat(reader.observe(List.of(XML_READ, XML_WRITE), Set.of(OLD, NEXT, QUEUE, AUDIT)))
                            .isEqualTo(original);
                } finally {
                    release.countDown();
                }
                assertAbort(attempt.get(10, TimeUnit.SECONDS), prior, XML_WRITE, XML_PARTS, "watchdog");
                writer.assertRetained(priorStores);
                reader.assertXmlFacts(OLD, NEXT, "old_orders");
            }
        }

        try (var restarted = new MyBatisPublication420Fixture(root, new MyBatisRetrievalPlugin())) {
            var loaded = restarted.service.loadStoredIndex(root);
            assertThat(loaded.artifactGenerationId()).isEqualTo(prior);
            restarted.assertXmlFacts(OLD, NEXT, "old_orders");

            var recovered = restarted.publish();
            assertThat(recovered.generationId()).isNotEqualTo(prior);
            assertThat(recovered.diagnostics()).anySatisfy(d -> {
                assertThat(d.code()).isEqualTo("index.incremental_fallback");
                assertThat(d.details()).containsEntry("reason", "unverified_generation_cache");
            });
            restarted.assertXmlFacts(NEXT, OLD, "new_orders");
            restarted.assertFreshParity(oracle, List.of(XML_READ, XML_WRITE),
                    Set.of(OLD, NEXT, QUEUE, AUDIT), XML_MAPPER, XML_PARTS);
            restarted.assertNoEdit(List.of(XML_READ, XML_WRITE),
                    Set.of(OLD, NEXT, QUEUE, AUDIT));
        }
    }

    @Test
    void ordinaryProjectWideLinkRefusalCannotReusePriorEdgesOverNewIncludeArtifacts() throws Exception {
        xmlInputs(root, "old_orders");
        var plugin = new FaultPlugin();
        try (var index = new MyBatisPublication420Fixture(root, plugin)) {
            String prior = index.publish().generationId();
            var stores = index.stores();
            var statements = List.of(XML_READ, XML_WRITE);
            var tables = Set.of(OLD, NEXT, AUDIT, QUEUE);
            var before = index.observe(statements, tables);
            xmlTarget(root, "new_orders");
            plugin.afterLinks = links -> {
                assertThat(links).filteredOn(link -> link.targetId().equals(NEXT))
                        .extracting(Link::sourceId, Link::type, Link::confidence)
                        .containsExactlyInAnyOrder(tuple(XML_READ, "reads", Confidence.INFERRED),
                                tuple(XML_WRITE, "writes", Confidence.INFERRED));
                throw new IllegalStateException("controlled project-wide projection failure");
            };

            var failed = index.service.indexProject(root);

            assertFailedOnPrior(failed, prior);
            assertThat(failed.diagnostics()).filteredOn(d -> d.code().equals("index.link_extraction_refused"))
                    .singleElement().satisfies(d -> assertThat(d.details()).isEqualTo(Map.of("pluginId", "mybatis")));
            assertThat(failed.diagnostics()).extracting(Diagnostic::code)
                    .doesNotContain(ABORT, "index.artifact_extraction_refused", "index.publication_incomplete");
            index.assertRetained(stores);
            assertThat(index.observe(statements, tables)).isEqualTo(before);
            index.assertXmlFacts(OLD, NEXT, "old_orders");

            plugin.afterLinks = links -> {};
            var recovered = index.publish();

            assertThat(recovered.generationId()).isNotEqualTo(prior);
            index.assertXmlFacts(NEXT, OLD, "new_orders");
            assertThat(index.graph().linksTo(NEXT)).extracting(Link::sourceId, Link::type)
                    .containsExactlyInAnyOrder(tuple(XML_READ, "reads"), tuple(XML_WRITE, "writes"));
            assertThat(index.graph().linksTo(OLD)).isEmpty();
            index.assertFreshParity(oracle, statements, tables, XML_MAPPER, XML_PARTS);
            index.assertNoEdit(statements, tables);
        }
    }

    private static void waitFor(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).as("reader finished checking the serving generation")
                    .isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }
}
