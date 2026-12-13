package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.AsyncIndexJobState;
import io.effective.retrieval.core.runtime.index.AsyncIndexJobStore;
import io.effective.retrieval.core.runtime.index.AsyncIndexState;
import io.effective.retrieval.core.runtime.index.AsyncIndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexWriterLock;
import io.effective.retrieval.core.runtime.index.ManifestFreshnessProbe;
import io.effective.retrieval.core.runtime.index.ManifestStatusReader;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.tests.MyBatisPublication420Fixture.*;
import static org.assertj.core.api.Assertions.assertThat;

class MyBatisPublication420RebindTest {
    private static final String BASE = "src/main/java/demo/Base.java";
    private static final String MID = "src/main/java/demo/Mid.java";
    private static final String JAVA_READ = "mybatis.statement:demo.JavaOrders.find";
    private static final String SALES = "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS";
    private static final String ARCHIVE = "db.table:catalog=@missing;schema=u:ARCHIVE;table=u:ORDERS";

    @TempDir Path root;
    @TempDir Path oracle;

    @Test
    void abortDuringFullRebindRetryCannotApplyCrossFileWithdrawalEarly() throws Exception {
        write(root, JAVA_MAPPER, """
                package demo;
                import org.apache.ibatis.annotations.Select;
                interface JavaOrders extends Mid {
                    @Select("SELECT * FROM " + SCHEMA + ".orders")
                    int find();
                }
                """);
        write(root, BASE, "package demo; interface Base { String SCHEMA = \"sales\"; }");
        write(root, MID, "package demo; interface Mid extends Base {}");
        var plugin = new FaultPlugin();
        try (var index = new MyBatisPublication420Fixture(root, plugin)) {
            String prior = index.publish().generationId();
            var before = index.stores();
            var statements = List.of(JAVA_READ);
            var tables = Set.of(SALES, ARCHIVE);
            var original = index.observe(statements, tables);
            assertInheritedTarget(index, SALES, ARCHIVE, List.of(BASE, MID));
            assertThat(index.cache().entries().get(MID).artifactIds()).doesNotContain(SALES);
            write(root, MID, "package demo; interface Mid extends Base { String SCHEMA = \"archive\"; }");

            int extractionBaseline = plugin.artifactRuns;
            int linkBaseline = plugin.linkRuns;
            List<Set<String>> withdrawals = new ArrayList<>();
            plugin.afterRebinding = withdrawals::add;
            plugin.afterArtifacts = artifacts -> {
                assertThat(artifacts).extracting(Artifact::id).contains(ARCHIVE).doesNotContain(SALES);
                if (plugin.artifactRuns == extractionBaseline + 2) {
                    throw abort(JAVA_READ, MID, "cancelled");
                }
            };

            var failed = index.service.indexProject(root);

            assertThat(index.lucene.getById(ARCHIVE)).as("candidate after interrupted rebind").isEmpty();
            assertAbort(failed, prior, JAVA_READ, MID, "cancelled");
            assertThat(withdrawals).containsExactly(Set.of(SALES));
            assertThat(plugin.artifactRuns).isEqualTo(extractionBaseline + 2);
            assertThat(plugin.linkRuns).isEqualTo(linkBaseline);
            index.assertRetained(before);
            assertInheritedTarget(index, SALES, ARCHIVE, List.of(BASE, MID));
            assertThat(index.observe(statements, tables)).isEqualTo(original);

            plugin.afterArtifacts = artifacts -> {};
            var recovered = index.publish();

            assertThat(recovered.generationId()).isNotEqualTo(prior);
            assertInheritedTarget(index, ARCHIVE, SALES, List.of(MID));
            assertThat(index.cache().committedContentFingerprints()).containsKey(ARCHIVE).doesNotContainKey(SALES);
            index.assertFreshParity(oracle, statements, tables, JAVA_MAPPER, BASE, MID);
        }
    }

    @Test
    void asyncFailedRefreshDoesNotRenewOldSuccessOrBlockOrdinaryRetry() throws Exception {
        javaInputs(root, "old_orders");
        var plugin = new FaultPlugin();
        var store = new AsyncIndexJobStore();
        var probe = ManifestFreshnessProbe.manifestBacked(new ManifestStatusReader(), (root, generation) -> true);
        try (var index = new MyBatisPublication420Fixture(root, plugin);
                var jobs = new AsyncIndexingCoordinator(store, new IndexWriterLock(), (project, force, owner) -> {
                    var result = index.coordinator.index(project, force, owner);
                    return new AsyncIndexingCoordinator.IndexResult(result.generationId(), result.generationId(),
                            result.diagnostics(), null);
                }, Clock.systemUTC(), 1, probe)) {
            var submitted = jobs.submit(root, false, 0);
            var initial = terminal(jobs);
            String prior = initial.artifactGenerationId();
            assertThat(initial.jobId()).isEqualTo(submitted.jobId());
            assertThat(initial.state()).isEqualTo(AsyncIndexState.SUCCEEDED);
            assertThat(initial.graphGenerationId()).isEqualTo(prior);
            index.assertJavaFacts(OLD, NEXT, "old_orders");
            var before = index.stores();
            javaTarget(root, "new_orders");
            plugin.afterLinks = links -> {
                assertThat(links).filteredOn(link -> link.sourceId().equals(JAVA_WRITE))
                        .extracting(Link::targetId).containsExactlyInAnyOrder(NEXT, QUEUE);
                throw abort(JAVA_WRITE, JAVA_SQL, "watchdog");
            };

            var refresh = jobs.submit(root, true, 0);
            var failed = terminal(jobs);

            assertThat(refresh.jobId()).isNotEqualTo(initial.jobId());
            assertThat(failed.jobId()).isEqualTo(refresh.jobId());
            assertThat(failed.state()).isEqualTo(AsyncIndexState.FAILED);
            assertThat(failed.diagnostics()).filteredOn(d -> d.code().equals(ABORT)).singleElement()
                    .satisfies(d -> {
                        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.ERROR);
                        assertThat(d.affectedArtifactIds()).containsExactly(JAVA_WRITE);
                        assertThat(d.details()).isEqualTo(Map.of("reason", "watchdog", "sourcePath", JAVA_SQL));
                    });
            assertThat(failed.diagnostics()).extracting(Diagnostic::code)
                    .doesNotContain("index.job_failed", "index.link_extraction_refused");
            assertThat(store.load(root)).get().satisfies(persisted -> {
                assertThat(persisted.jobId()).isEqualTo(refresh.jobId());
                assertThat(persisted.state()).isEqualTo(AsyncIndexState.FAILED);
                assertThat(persisted.diagnostics()).isEqualTo(failed.diagnostics());
            });
            index.assertRetained(before);
            index.assertJavaFacts(OLD, NEXT, "old_orders");
            assertThat(probe.eligibleReuseGeneration(root)).isEmpty();

            plugin.afterLinks = links -> {};
            var retry = jobs.submit(root, false, 3600);
            var recovered = terminal(jobs);

            assertThat(retry.state()).isEqualTo(AsyncIndexState.RUNNING);
            assertThat(retry.jobId()).isNotIn(initial.jobId(), failed.jobId());
            assertThat(recovered.jobId()).isEqualTo(retry.jobId());
            assertThat(recovered.state()).isEqualTo(AsyncIndexState.SUCCEEDED);
            assertThat(recovered.artifactGenerationId()).isNotEqualTo(prior);
            assertThat(recovered.graphGenerationId()).isEqualTo(recovered.artifactGenerationId());
            assertThat(recovered.diagnostics()).extracting(Diagnostic::code).doesNotContain(ABORT);
            index.assertComplete(recovered.artifactGenerationId());
            index.assertJavaFacts(NEXT, OLD, "new_orders");
            index.assertFreshParity(oracle, List.of(JAVA_WRITE), Set.of(OLD, NEXT, QUEUE), JAVA_MAPPER, JAVA_SQL);

            var reused = jobs.submit(root, false, 3600);
            assertThat(reused.state()).isEqualTo(AsyncIndexState.REUSED);
            assertThat(reused.jobId()).isEqualTo(recovered.jobId());
            assertThat(reused.artifactGenerationId()).isEqualTo(recovered.artifactGenerationId());
        }
    }

    private static void assertInheritedTarget(MyBatisPublication420Fixture index, String target, String absent,
            List<String> sourceInputs) {
        var graph = index.graph();
        assertThat(graph.linksFrom(JAVA_READ)).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("reads");
            assertThat(link.targetId()).isEqualTo(target);
            assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(link.fields().get(ANALYSIS)).isInstanceOfSatisfying(Map.class,
                    metadata -> assertThat(metadata.get("sourceInputs")).isEqualTo(sourceInputs));
        });
        assertThat(graph.artifact(absent)).isEmpty();
        index.assertExactHits(Set.of(JAVA_READ, target), Set.of(absent));
    }

    private AsyncIndexJobState terminal(AsyncIndexingCoordinator jobs) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        var status = jobs.status(root);
        while (Set.of(AsyncIndexState.ACCEPTED, AsyncIndexState.RUNNING).contains(status.state())
                && System.nanoTime() < deadline) {
            Thread.sleep(10);
            status = jobs.status(root);
        }
        assertThat(status.state()).isIn(AsyncIndexState.SUCCEEDED, AsyncIndexState.FAILED);
        return status;
    }
}
