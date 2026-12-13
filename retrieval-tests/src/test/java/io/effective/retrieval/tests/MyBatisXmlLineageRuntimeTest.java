package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.IncrementalCapabilities;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.mybatis.MyBatisRetrievalPlugin;
import io.effective.retrieval.plugin.mybatis.MyBatisStatementExtractor;
import io.effective.retrieval.plugin.mybatis.MyBatisTableLinkExtractor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class MyBatisXmlLineageRuntimeTest {
    private static final String MAPPER = "src/main/resources/OrdersMapper.xml";
    private static final String STATEMENT = "mybatis.statement:demo.Orders.read";
    private static final String ORDERS = "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS";
    private static final String PHANTOM = "db.table:catalog=@missing;schema=@missing;table=u:PHANTOM";

    @TempDir
    Path root;

    @Test
    void freshIndexPersistsOnlyTheRealTableOnGuardedFallback() throws Exception {
        writeIssue47();
        try (var session = new SearchSession()) {
            var search = session.search;
            var manifest = coordinator(search, new MyBatisRetrievalPlugin()).index(root);
            GraphSnapshot snapshot = snapshot();

            assertThat(snapshot.artifacts()).filteredOn(a -> a.kind().equals("db.table"))
                    .extracting(Artifact::id).containsExactly(ORDERS);
            assertThat(snapshot.linksFrom(STATEMENT)).singleElement().satisfies(link -> {
                assertThat(link.targetId()).isEqualTo(ORDERS);
                assertThat(link.type()).isEqualTo("reads");
                assertThat(link.confidence()).isEqualTo(Confidence.HEURISTIC);
                assertThat(link.evidence()).singleElement().satisfies(e -> assertThat(e.sourcePath()).isEqualTo(MAPPER));
            });
            assertThat(search.getById(STATEMENT).map(Artifact::generationId)).contains(manifest.generationId());
            var statement = snapshot.artifact(STATEMENT).orElseThrow();
            assertThat(statement.fields()).containsEntry("tables", List.of("orders"));
            assertThat((Map<?, ?>) statement.fields().get("mybatis.analysis"))
                    .satisfies(analysis -> assertThat(analysis.get("coverage")).isEqualTo("INCOMPLETE"));
            assertThat(search.getById(PHANTOM)).isEmpty();
            assertThat(manifest.diagnostics()).extracting(Diagnostic::code).contains("mybatis.sql_fallback");
        }
    }

    @Test
    void noEditUpgradeWithdrawsAttestedPhantomUsingOldStatementAndLink() throws Exception {
        writeIssue47();
        String prior;
        try (var session = new SearchSession()) {
            var oldSearch = session.search;
            prior = coordinator(oldSearch, new LegacyPlugin()).index(root).generationId();
            assertThat(oldSearch.getById(PHANTOM)).isPresent();
            assertThat(snapshot().linksFrom(STATEMENT)).extracting(Link::targetId)
                    .containsExactlyInAnyOrder(PHANTOM, ORDERS);
        }

        try (var session = new SearchSession()) {
            var updatedSearch = session.search;
            var updated = coordinator(updatedSearch, new MyBatisRetrievalPlugin()).index(root);

            assertThat(updated.generationId()).isNotEqualTo(prior);
            assertThat(updated.diagnostics()).extracting(Diagnostic::code)
                    .doesNotContain("index.shrink_refused", "index.incremental_noop");
            assertThat(updatedSearch.getById(PHANTOM)).isEmpty();
            assertThat(snapshot().artifact(PHANTOM)).isEmpty();
            assertThat(snapshot().linksFrom(STATEMENT)).extracting(Link::targetId).containsExactly(ORDERS);
        }
    }

    @Test
    void noEditUpgradeFindsAnnotationsAfterAnEmptyMyBatisGeneration() throws Exception {
        RuntimeEntrypointFixture.at(root).writeFile("src/main/java/demo/Orders.java", """
                package demo;
                import org.apache.ibatis.annotations.Select;
                interface Orders {
                    @Select("SELECT * FROM sales.orders") int read();
                }
                """);
        String prior;
        try (var old = new SearchSession()) {
            var legacy = coordinator(old.search, new LegacyPlugin()).index(root);
            prior = legacy.generationId();
            assertThat(snapshot().artifact(STATEMENT)).isEmpty();
        }

        try (var updated = new SearchSession()) {
            var next = coordinator(updated.search, new MyBatisRetrievalPlugin()).index(root);

            assertThat(next.generationId()).isNotEqualTo(prior);
            assertThat(next.diagnostics()).extracting(Diagnostic::code).doesNotContain("index.incremental_noop");
            assertThat(next.pluginStatuses()).singleElement().satisfies(status ->
                    assertThat(status.version()).isEqualTo(new MyBatisRetrievalPlugin().descriptor().version()));
            assertThat(snapshot().linksFrom(STATEMENT)).extracting(Link::targetId).containsExactly(ORDERS);
            assertThat(updated.search.getById(STATEMENT).orElseThrow().sourceLocation())
                    .isEqualTo("src/main/java/demo/Orders.java");
        }
    }

    @Test
    void newAnalyzerRefusesUnexplainedLegacyLossOnSuccessiveAttempts() throws Exception {
        String ambiguous = "db.table:catalog=@missing;schema=@missing;table=u:AUDIT";
        RuntimeEntrypointFixture.at(root).writeFile(MAPPER, """
                <mapper namespace="demo.Orders">
                  <select id="read">
                    SELECT * FROM sales.orders JOIN audit.${tenant}.events e ON e.id = orders.id
                  </select>
                </mapper>
                """);
        String prior;
        try (var old = new SearchSession()) {
            prior = coordinator(old.search, new LegacyPlugin()).index(root).generationId();
            assertThat(snapshot().linksFrom(STATEMENT)).extracting(Link::targetId)
                    .containsExactlyInAnyOrder(ambiguous, ORDERS);
        }
        byte[] graph = Files.readAllBytes(IndexingCoordinator.graphSnapshotPath(root));

        try (var updated = new SearchSession()) {
            var indexer = coordinator(updated.search, new MyBatisRetrievalPlugin());
            for (int attempt = 0; attempt < 2; attempt++) {
                var refused = indexer.index(root);

                assertThat(refused.generationId()).isEqualTo(prior);
                assertThat(refused.diagnostics()).extracting(Diagnostic::code)
                        .contains("index.shrink_refused").doesNotContain("index.incremental_noop");
                assertThat(Files.readAllBytes(IndexingCoordinator.graphSnapshotPath(root))).isEqualTo(graph);
            }
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.NullSource
    @org.junit.jupiter.params.provider.ValueSource(strings = "0.2.0")
    void missingOrPreviousAnalyzerVersionRefusesFreshnessReuseAndSchedulesAnalysis(String oldVersion) throws Exception {
        writeIssue47();
        var plugin = new MyBatisRetrievalPlugin();
        var factory = io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory.withPlugins(List.of(plugin));
        String prior;
        try (var indexed = new SearchSession()) {
            prior = coordinator(indexed.search, plugin).index(root).generationId();
        }
        var probe = factory.indexFreshnessProbe();
        assertThat(probe.eligibleReuseGeneration(root)).contains(prior);
        Path manifestPath = IndexingCoordinator.manifestPath(root);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var persisted = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(manifestPath.toFile());
        var status = (com.fasterxml.jackson.databind.node.ObjectNode) persisted.path("pluginStatuses").get(0);
        assertThat(status.remove("version").asText()).isEqualTo(plugin.descriptor().version());
        if (oldVersion != null) {
            status.put("version", oldVersion);
        }
        mapper.writeValue(manifestPath.toFile(), persisted);

        assertThat(probe.eligibleReuseGeneration(root)).isEmpty();
        try (var next = new SearchSession()) {
            var refreshed = coordinator(next.search, plugin).index(root);

            assertThat(refreshed.generationId()).isNotEqualTo(prior);
            assertThat(probe.eligibleReuseGeneration(root)).contains(refreshed.generationId());
            assertThat(snapshot().linksFrom(STATEMENT)).extracting(Link::targetId).containsExactly(ORDERS);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void annotationOnlyNestedMapperKeepsBinaryStatementIdAndCanonicalTypeBridge(boolean withJava)
            throws Exception {
        String source = "src/main/java/demo/Outer.java";
        String statement = "mybatis.statement:demo.Outer$Inner.read";
        String javaInterface = "java.interface:demo.Outer.Inner";
        RuntimeEntrypointFixture.at(root).writeFile(source, """
                package demo;
                import org.apache.ibatis.annotations.Select;
                class Outer {
                    interface Inner {
                        @Select("SELECT * FROM sales.orders")
                        int read();
                    }
                }
                """);
        List<RetrievalPlugin> plugins = withJava ? List.of(new MyBatisRetrievalPlugin(),
                new io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin())
                : List.of(new MyBatisRetrievalPlugin());

        try (var session = new SearchSession()) {
            new IndexingCoordinator(session.search, new GraphSnapshotStore(), new IndexingManifestStore(), plugins)
                    .index(root);

            var graph = snapshot();
            assertThat(graph.linksFrom(statement)).extracting(Link::targetId).containsExactly(ORDERS);
            var bridge = java.util.stream.StreamSupport.stream(graph.linksTo(statement).spliterator(), false)
                    .filter(link -> "class.implements_statement".equals(link.type())).toList();
            if (withJava) {
                assertThat(bridge).singleElement().satisfies(link -> {
                    assertThat(link.sourceId()).isEqualTo(javaInterface);
                    assertThat(link.evidence()).singleElement().satisfies(evidence -> {
                        assertThat(evidence.sourcePath()).isEqualTo(source);
                        assertThat(evidence.lineStart()).isEqualTo(5);
                        assertThat(evidence.lineEnd()).isEqualTo(6);
                    });
                });
            } else {
                assertThat(bridge).isEmpty();
                assertThat(graph.artifact(javaInterface)).isEmpty();
            }
        }
    }

    @Test
    void iso88591NonMapperAndUtf16MapperCanShareAResourceRoot() throws Exception {
        writeIssue47();
        Path resources = root.resolve(MAPPER).getParent();
        Files.writeString(resources.resolve("FileSplitXPathCharsetTest-input.xml"), """
                <?xml version="1.0" encoding="ISO-8859-1"?>
                <foo>élève</foo>
                """, java.nio.charset.StandardCharsets.ISO_8859_1);
        Files.writeString(resources.resolve("Encoded.xml"), """
                <?xml version="1.0" encoding="UTF-16"?>
                <mapper namespace="demo.Encoded">
                  <select id="find">SELECT * FROM encoded_orders</select>
                </mapper>
                """, java.nio.charset.StandardCharsets.UTF_16);

        try (var session = new SearchSession()) {
            var search = session.search;
            var manifest = coordinator(search, new MyBatisRetrievalPlugin()).index(root);

            assertThat(manifest.pluginStatuses()).singleElement().satisfies(status -> {
                assertThat(status.pluginId()).isEqualTo("mybatis");
                assertThat(status.runStatus().name()).isEqualTo("COMPLETED");
            });
            assertThat(manifest.diagnostics()).extracting(Diagnostic::code)
                    .doesNotContain("mybatis.xml_parse_failure", "index.artifact_extraction_incomplete",
                            "index.coverage_violation");
            var snapshot = snapshot();
            assertThat(snapshot.artifacts()).filteredOn(a -> a.kind().equals("mybatis.statement"))
                    .extracting(Artifact::id).containsExactlyInAnyOrder(STATEMENT, "mybatis.statement:demo.Encoded.find");
            assertThat(snapshot.linksFrom("mybatis.statement:demo.Encoded.find")).singleElement().satisfies(link ->
                    assertThat(link.targetId()).isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:ENCODED_ORDERS"));
        }
    }

    private void writeIssue47() throws Exception {
        RuntimeEntrypointFixture.at(root).writeFile(MAPPER, """
                <mapper namespace="demo.Orders">
                  <select id="read">
                    SELECT 'FROM PHANTOM' AS label FROM sales.orders WHERE message IS JSON OBJECT
                  </select>
                </mapper>
                """);
    }

    private GraphSnapshot snapshot() {
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
    }

    private static IndexingCoordinator coordinator(LuceneArtifactSearch search, RetrievalPlugin plugin) {
        return new IndexingCoordinator(search, new GraphSnapshotStore(), new IndexingManifestStore(), List.of(plugin));
    }

    private static final class SearchSession implements AutoCloseable {
        final LuceneArtifactSearch search = new LuceneArtifactSearch();

        @Override
        public void close() {
            search.close();
        }
    }

    private static final class LegacyPlugin implements RetrievalPlugin {
        private final MyBatisStatementExtractor statements = new MyBatisStatementExtractor();
        private final MyBatisTableLinkExtractor links = new MyBatisTableLinkExtractor();

        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("mybatis", "0.1.0", List.of(), List.of(),
                    List.of("mybatis.statement", "mybatis.mapper", "db.table"), List.of("reads", "writes"),
                    List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                    List.of(IncrementalCapabilities.PER_FILE_SAFE), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> {
                List<Artifact> declarations = statements.extract(root, context.projectProfile(), context::accepts);
                Map<String, Artifact> tables = new LinkedHashMap<>();
                for (Link link : links.extract(declarations.stream().filter(a -> a.kind().equals("mybatis.statement")).toList())) {
                    var e = link.evidence().getFirst();
                    String name = String.valueOf(link.fields().get("table"));
                    tables.putIfAbsent(link.targetId(), new Artifact(link.targetId(), "db.table", "root",
                            name, name, name, name, e.sourcePath(), link.fields(), "mybatis", "legacy",
                            link.evidence()));
                }
                var all = new ArrayList<>(declarations);
                all.addAll(tables.values());
                return all;
            });
        }

        @Override
        public List<LinkExtractor> linkExtractors() {
            return List.of(context -> links.extract(context.artifacts().stream()
                    .filter(a -> a.kind().equals("mybatis.statement")).toList()));
        }
    }
}
