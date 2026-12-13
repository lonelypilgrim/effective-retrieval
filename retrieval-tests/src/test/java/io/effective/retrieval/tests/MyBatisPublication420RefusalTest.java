package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.IncrementalCapabilities;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.tests.MyBatisPublication420Fixture.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisPublication420RefusalTest {
    private static final String SENTINEL_SOURCE = "src/main/resources/Inventory.xml";
    private static final List<String> SENTINEL_IDS =
            List.of("fixture.inventory:orders", "fixture.inventory:shipments", "fixture.inventory:returns");
    private static final String XML_CONTROL = "mybatis.statement:demo.Orders.control";

    @TempDir Path root;
    @TempDir Path oracle;

    @Test
    void shrinkRefusalCannotSpendOneIncludeWithdrawalOnUnrelatedMissingFacts() throws Exception {
        xmlInputs(root, "old_orders");
        write(root, SENTINEL_SOURCE, "<inventory/>");
        var sentinel = new InventoryPlugin();
        var plugin = new FaultPlugin();
        try (var index = new MyBatisPublication420Fixture(root, plugin, sentinel)) {
            var prior = index.publish();
            var before = index.stores();
            index.assertXmlFacts(OLD, NEXT, "old_orders");
            index.assertExactHits(Set.copyOf(SENTINEL_IDS), Set.of());
            assertThat(index.cache().entries().get(XML_PARTS).artifactIds())
                    .containsExactlyInAnyOrder("mybatis.mapper:demo.Parts", OLD);
            assertThat(index.cache().entries().get(SENTINEL_SOURCE).artifactIds())
                    .containsExactlyInAnyOrderElementsOf(SENTINEL_IDS);
            var sentinelBytes = Files.readAllBytes(root.resolve(SENTINEL_SOURCE));
            int inventoryRuns = sentinel.runs;
            xmlTarget(root, "new_orders");
            sentinel.emit = false;

            var failed = index.service.indexProject(root);

            assertFailedOnPrior(failed, prior.generationId());
            assertThat(failed.diagnostics()).filteredOn(d -> d.code().equals("index.shrink_refused"))
                    .singleElement().satisfies(d -> {
                        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.ERROR);
                        assertThat(d.details()).isEqualTo(Map.of("priorGenerationId", prior.generationId(),
                                "priorArtifactCount", prior.artifactCount(), "newArtifactCount",
                                prior.artifactCount() - SENTINEL_IDS.size(), "unaccounted", 1));
                    });
            assertThat(failed.diagnostics()).extracting(Diagnostic::code)
                    .doesNotContain(ABORT, "index.artifact_extraction_refused", "index.link_extraction_refused");
            assertThat(sentinel.runs).isEqualTo(inventoryRuns + 1);
            index.assertRetained(before);
            index.assertXmlFacts(OLD, NEXT, "old_orders");
            index.assertExactHits(Set.copyOf(SENTINEL_IDS), Set.of(NEXT));

            var refusedAgain = index.service.indexProject(root);

            assertFailedOnPrior(refusedAgain, prior.generationId());
            assertThat(refusedAgain.diagnostics()).filteredOn(d -> d.code().equals("index.shrink_refused"))
                    .extracting(Diagnostic::details).containsExactly(failed.diagnostics().stream()
                            .filter(d -> d.code().equals("index.shrink_refused")).findFirst().orElseThrow().details());
            assertThat(sentinel.runs).isEqualTo(inventoryRuns + 2);
            index.assertRetained(before);

            sentinel.emit = true;
            var recovered = index.publish();

            assertThat(recovered.generationId()).isNotEqualTo(prior.generationId());
            assertThat(recovered.artifactCount()).isEqualTo(prior.artifactCount());
            assertThat(Files.readAllBytes(root.resolve(SENTINEL_SOURCE))).isEqualTo(sentinelBytes);
            index.assertXmlFacts(NEXT, OLD, "new_orders");
            index.assertExactHits(Set.copyOf(SENTINEL_IDS), Set.of(OLD));
            index.assertFreshParity(oracle, List.of(XML_READ, XML_WRITE), Set.of(OLD, NEXT, AUDIT, QUEUE),
                    XML_MAPPER, XML_PARTS);
        }
    }

    @Test
    void artifactRefusalDoesNotPublishEitherOfTwoSimultaneousBindingChanges() throws Exception {
        javaInputs(root, "old_orders");
        xmlInputs(root, "old_orders");
        var plugin = new FaultPlugin();
        try (var index = new MyBatisPublication420Fixture(root, plugin)) {
            String prior = index.publish().generationId();
            var stores = index.stores();
            var statements = List.of(XML_READ, XML_WRITE, JAVA_WRITE);
            var tables = Set.of(OLD, NEXT, AUDIT, QUEUE);
            var previous = index.observe(statements, tables);
            javaTarget(root, "new_orders");
            xmlTarget(root, "new_orders");
            plugin.afterArtifacts = artifacts -> {
                assertThat(artifacts).extracting(Artifact::id).contains(NEXT).doesNotContain(OLD);
                assertThat(artifacts).filteredOn(a -> statements.contains(a.id()))
                        .extracting(Artifact::id, a -> a.fields().get("tables"))
                        .containsExactlyInAnyOrder(tuple(XML_READ, List.of("audit_log", "new_orders")),
                                tuple(XML_WRITE, List.of("new_orders", "work_queue")),
                                tuple(JAVA_WRITE, List.of("new_orders", "work_queue")));
                throw new IllegalStateException("controlled project-wide artifact failure");
            };

            int linkRuns = plugin.linkRuns;
            var failed = index.service.indexProject(root);

            assertFailedOnPrior(failed, prior);
            assertThat(failed.diagnostics()).filteredOn(d -> d.code().equals("index.artifact_extraction_refused"))
                    .singleElement().satisfies(d -> assertThat(d.details()).isEqualTo(
                            Map.of("pluginId", "mybatis", "priorGenerationId", prior)));
            assertThat(failed.diagnostics()).extracting(Diagnostic::code)
                    .doesNotContain(ABORT, "index.artifact_extraction_incomplete", "index.link_extraction_refused");
            assertThat(plugin.linkRuns).isEqualTo(linkRuns);
            index.assertRetained(stores);
            assertThat(index.observe(statements, tables)).isEqualTo(previous);
            index.assertExactHits(Set.of(XML_READ, XML_WRITE, JAVA_WRITE, OLD), Set.of(NEXT));

            plugin.afterArtifacts = artifacts -> {};
            var recovered = index.publish();

            assertThat(recovered.generationId()).isNotEqualTo(prior);
            index.assertXmlFacts(NEXT, OLD, "new_orders");
            index.assertJavaFacts(NEXT, OLD, "new_orders");
            assertThat(index.graph().linksTo(NEXT)).extracting(Link::sourceId, Link::type)
                    .containsExactlyInAnyOrder(tuple(XML_READ, "reads"), tuple(XML_WRITE, "writes"),
                            tuple(JAVA_WRITE, "writes"));
            index.assertFreshParity(oracle, statements, tables, XML_MAPPER, XML_PARTS, JAVA_MAPPER, JAVA_SQL);
        }
    }

    @Test
    void retainedTableKeepsOldFallbackEvidenceUntilCrossFileParserUpgradePublishes() throws Exception {
        write(root, XML_MAPPER, """
                <mapper namespace="demo.Orders">
                  <select id="control">
                    <include refid="demo.Parts.target"/>
                  </select>
                </mapper>
                """);
        xmlTarget(root, "SELECT * FROM audit_log WHERE payload IS JSON OBJECT");
        var plugin = new FaultPlugin();
        try (var index = new MyBatisPublication420Fixture(root, plugin)) {
            var prior = index.publish();
            var stores = index.stores();
            var old = onlyAudit(index, Confidence.HEURISTIC, "INCOMPLETE");
            var priorFingerprint = index.cache().committedContentFingerprints().get(AUDIT);
            assertThat(prior.diagnostics()).extracting(Diagnostic::code)
                    .contains("mybatis.sql_fallback", "mybatis.dynamic_sql_unresolved");
            xmlTarget(root, "SELECT * FROM audit_log");
            plugin.afterLinks = links -> {
                assertThat(links).extracting(Link::id, Link::targetId, Link::confidence)
                        .containsExactly(tuple(old.id(), AUDIT, Confidence.INFERRED));
                throw abort(XML_CONTROL, XML_PARTS, "cancelled");
            };

            var failed = index.service.indexProject(root);

            assertAbort(failed, prior.generationId(), XML_CONTROL, XML_PARTS, "cancelled");
            index.assertRetained(stores);
            assertThat(onlyAudit(index, Confidence.HEURISTIC, "INCOMPLETE")).isEqualTo(old);
            assertThat(index.lucene.getById(AUDIT).orElseThrow().evidence())
                    .extracting(Evidence::confidence).containsExactly(Confidence.HEURISTIC);

            plugin.afterLinks = links -> {};
            var recovered = index.publish();

            assertThat(recovered.generationId()).isNotEqualTo(prior.generationId());
            assertThat(recovered.diagnostics()).extracting(Diagnostic::code)
                    .doesNotContain("mybatis.sql_fallback", "mybatis.dynamic_sql_unresolved");
            var updated = onlyAudit(index, Confidence.INFERRED, "COMPLETE");
            assertThat(updated.id()).isEqualTo(old.id());
            assertThat(updated.fields()).isNotEqualTo(old.fields());
            assertThat(index.lucene.getById(AUDIT).orElseThrow().evidence())
                    .extracting(Evidence::confidence).containsExactly(Confidence.INFERRED);
            assertThat(index.cache().committedContentFingerprints().get(AUDIT)).isNotEqualTo(priorFingerprint);
            index.assertFreshParity(oracle, List.of(XML_CONTROL), Set.of(AUDIT), XML_MAPPER, XML_PARTS);
        }
    }

    private static Link onlyAudit(MyBatisPublication420Fixture index, Confidence confidence, String coverage) {
        var snapshot = index.graph();
        assertThat(snapshot.linksFrom(XML_CONTROL)).singleElement().satisfies(link -> {
            assertThat(link.targetId()).isEqualTo(AUDIT);
            assertThat(link.type()).isEqualTo("reads");
            assertThat(link.confidence()).isEqualTo(confidence);
            assertThat(link.evidence()).extracting(Evidence::sourcePath, Evidence::lineStart, Evidence::confidence)
                    .containsExactly(tuple(XML_PARTS, 2, confidence));
        });
        var statement = snapshot.artifact(XML_CONTROL).orElseThrow();
        assertThat(((Map<?, ?>) statement.fields().get(ANALYSIS)).get("coverage")).isEqualTo(coverage);
        return snapshot.linksFrom(XML_CONTROL).iterator().next();
    }

    private static final class InventoryPlugin implements RetrievalPlugin {
        private int runs;
        private boolean emit = true;

        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("fixture-inventory", "1", List.of(), List.of(),
                    List.of("fixture.inventory"), List.of(), List.of(), List.of(), List.of(), List.of(),
                    List.of(), List.of(), List.of(), List.of(IncrementalCapabilities.PROJECT_INPUTS), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> {
                runs++;
                if (!emit || !context.accepts(SENTINEL_SOURCE)) {
                    return List.of();
                }
                return SENTINEL_IDS.stream().map(id -> {
                    String name = id.substring(id.indexOf(':') + 1);
                    var evidence = new Evidence("fixture-inventory", SENTINEL_SOURCE, 1, 1, "",
                            "Unchanged inventory marker", Confidence.EXACT);
                    return new Artifact(id, "fixture.inventory", "root", name, name, "Inventory " + name,
                            name, SENTINEL_SOURCE, Map.of(), "fixture-inventory", "fixture", List.of(evidence));
                }).toList();
            });
        }
    }
}
