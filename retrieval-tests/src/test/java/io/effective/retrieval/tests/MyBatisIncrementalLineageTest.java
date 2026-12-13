package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.IncrementalCapabilities;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.plugin.mybatis.MyBatisRetrievalPlugin;
import io.effective.retrieval.plugin.sql.SqlSchemaRetrievalPlugin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class MyBatisIncrementalLineageTest {
    private static final String STATEMENT = "mybatis.statement:demo.Orders.find";
    private static final String MAPPER = "src/main/resources/Orders.xml";
    private static final String FRAGMENTS = "src/main/resources/Fragments.xml";
    private static final String JAVA_MAPPER = "src/main/java/demo/Orders.java";
    private static final String JAVA_CONSTANT = "src/main/java/demo/Queries.java";
    private static final String SCHEMA = "db/schema.sql";
    private static final String BEFORE = "db.table:catalog=@missing;schema=@missing;table=u:BEFORE_ORDERS";
    private static final String AFTER = "db.table:catalog=@missing;schema=@missing;table=u:AFTER_ORDERS";

    @TempDir
    Path root;

    @TempDir
    Path oracle;

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void includeEditReplacesSameIdAndPreservesOldDdl(boolean withPerFileProducer) throws Exception {
        List<RetrievalPlugin> plugins = withPerFileProducer
                ? List.of(new MyBatisRetrievalPlugin(), new SqlSchemaRetrievalPlugin(), new LocalXmlOwner())
                : List.of(new MyBatisRetrievalPlugin(), new SqlSchemaRetrievalPlugin());
        write(root, MAPPER, """
                <mapper namespace="demo.Orders">
                  <select id="find">SELECT * FROM <include refid="demo.Fragments.target"/></select>
                </mapper>
                """);
        write(root, FRAGMENTS, fragment("before_orders"));
        write(root, SCHEMA, "CREATE TABLE before_orders (id INT);");
        try (var indexed = new Indexed(root, plugins)) {
            var initial = indexed.index();
            assertTable(indexed, BEFORE, "before_orders");
            var stored = indexed.graph().artifact(STATEMENT).orElseThrow().fields().get("mybatis.analysis");

            write(root, FRAGMENTS, fragment("after_orders"));
            var refreshed = indexed.index();

            assertThat(refreshed.generationId()).isNotEqualTo(initial.generationId());
            assertThat(refreshed.diagnostics()).extracting(Diagnostic::code)
                    .contains(withPerFileProducer ? "index.incremental_reindex" : "index.incremental_fallback");
            assertTable(indexed, AFTER, "after_orders");
            assertThat(indexed.search.getById(STATEMENT).map(Artifact::generationId)).contains(refreshed.generationId());
            assertThat(indexed.graph().artifact(STATEMENT).orElseThrow().fields().get("mybatis.analysis"))
                    .isNotEqualTo(stored);
            assertThat(indexed.search.getById(BEFORE).orElseThrow().evidence()).singleElement()
                    .satisfies(e -> assertThat(e.producer()).isEqualTo("sql-schema"));
            assertFreshParity(indexed, plugins, MAPPER, FRAGMENTS, SCHEMA);

            write(root, SCHEMA, "CREATE TABLE archive_orders (id INT);");
            var ddlRefresh = indexed.index();

            assertThat(ddlRefresh.generationId()).isNotEqualTo(refreshed.generationId());
            assertThat(ddlRefresh.diagnostics()).extracting(Diagnostic::code)
                    .doesNotContain("index.shrink_refused");
            assertTable(indexed, AFTER, "after_orders");
            assertThat(indexed.search.getById(BEFORE)).isEmpty();
            assertThat(indexed.search.getById("db.table:catalog=@missing;schema=@missing;table=u:ARCHIVE_ORDERS"))
                    .isPresent();
            assertFreshParity(indexed, plugins, MAPPER, FRAGMENTS, SCHEMA);
        }
    }

    @Test
    void javaConstantEditUsesRealIncrementalRouteAndFreshEvidence() throws Exception {
        var plugins = List.<RetrievalPlugin>of(new MyBatisRetrievalPlugin(),
                new JavaSourceRetrievalPlugin(), new SqlSchemaRetrievalPlugin());
        write(root, JAVA_MAPPER, """
                package demo;
                import org.apache.ibatis.annotations.Select;
                interface Orders {
                    @Select(Queries.SQL) int find();
                }
                """);
        write(root, JAVA_CONSTANT, javaSql("before_orders"));
        write(root, SCHEMA, "CREATE TABLE before_orders (id INT);");
        try (var indexed = new Indexed(root, plugins)) {
            var initial = indexed.index();
            assertTable(indexed, BEFORE, "before_orders");

            write(root, JAVA_CONSTANT, javaSql("after_orders"));
            var refreshed = indexed.index();

            assertThat(refreshed.generationId()).isNotEqualTo(initial.generationId());
            assertThat(refreshed.diagnostics()).extracting(Diagnostic::code).contains("index.incremental_reindex");
            assertTable(indexed, AFTER, "after_orders");
            assertThat(indexed.search.getById(STATEMENT).map(Artifact::generationId)).contains(refreshed.generationId());
            assertThat(indexed.graph().linksFrom(STATEMENT)).singleElement().satisfies(link ->
                    assertThat(link.evidence()).extracting(Evidence::sourcePath).containsExactly(JAVA_CONSTANT));
            assertFreshParity(indexed, plugins, JAVA_MAPPER, JAVA_CONSTANT, SCHEMA);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void samePackageAnnotationProvesExactCrossFileWithdrawal(boolean modifyExisting) throws Exception {
        var plugins = List.<RetrievalPlugin>of(new MyBatisRetrievalPlugin(), new JavaSourceRetrievalPlugin());
        write(root, JAVA_MAPPER, """
                package demo;
                import org.apache.ibatis.annotations.*;
                interface Orders {
                    @Select("SELECT * FROM before_orders") int find();
                }
                """);
        String shadow = "src/main/java/demo/Select.java";
        if (modifyExisting) {
            write(root, shadow, "package demo; class Placeholder {}");
        }
        try (var indexed = new Indexed(root, plugins)) {
            var initial = indexed.index();
            assertTable(indexed, BEFORE, "before_orders");

            write(root, shadow, "package demo; @interface Select { String value(); }");
            var refreshed = indexed.index();

            assertThat(refreshed.generationId()).isNotEqualTo(initial.generationId());
            assertThat(refreshed.diagnostics()).extracting(Diagnostic::code).doesNotContain("index.shrink_refused");
            if (modifyExisting) {
                assertThat(refreshed.diagnostics()).anySatisfy(d -> {
                    assertThat(d.code()).isEqualTo("index.incremental_fallback");
                    assertThat(d.details()).containsEntry("reason", "artifact_rebind");
                });
            }
            assertThat(indexed.search.getById(STATEMENT)).isEmpty();
            assertThat(indexed.search.getById(BEFORE)).isEmpty();
            assertThat(indexed.graph().linksFrom(STATEMENT)).isEmpty();
            assertFreshParity(indexed, plugins, JAVA_MAPPER, shadow);
        }
    }

    @Test
    void conflictingOriginRemovalRestoresSurvivingMapping() throws Exception {
        var plugins = List.<RetrievalPlugin>of(new MyBatisRetrievalPlugin());
        write(root, MAPPER, "<mapper namespace='demo.Orders'><select id='find'>"
                + "SELECT * FROM before_orders</select></mapper>");
        write(root, JAVA_MAPPER, """
                package demo;
                import org.apache.ibatis.annotations.Select;
                interface Orders {
                    @Select("SELECT * FROM after_orders") int find();
                }
                """);
        try (var indexed = new Indexed(root, plugins)) {
            indexed.index();
            assertThat(indexed.graph().linksFrom(STATEMENT)).isEmpty();
            assertThat(indexed.graph().artifact(STATEMENT).orElseThrow().evidence())
                    .extracting(Evidence::sourcePath).containsExactly(MAPPER, JAVA_MAPPER);

            Files.delete(root.resolve(MAPPER));
            var refreshed = indexed.index();

            assertThat(refreshed.diagnostics()).extracting(Diagnostic::code)
                    .doesNotContain("index.shrink_refused", "mybatis.dynamic_sql_unresolved");
            assertTable(indexed, AFTER, "after_orders");
            assertThat(indexed.search.getById(STATEMENT).map(Artifact::generationId)).contains(refreshed.generationId());
            assertThat(indexed.graph().artifact(STATEMENT).orElseThrow().evidence())
                    .extracting(Evidence::sourcePath).containsExactly(JAVA_MAPPER);
            assertFreshParity(indexed, plugins, JAVA_MAPPER);
        }
    }

    @Test
    void changedProfileSelectorAndIdentifierValuesAgreeWithFreshIndex() throws Exception {
        var plugins = List.<RetrievalPlugin>of(new MyBatisRetrievalPlugin());
        write(root, MAPPER, """
                <mapper namespace="demo.Orders">
                  <select id="find" databaseId="blue">SELECT * FROM ${target}</select>
                  <select id="find" databaseId="green">SELECT * FROM ${target}</select>
                </mapper>
                """);
        String profile = "retrieval-profile.yml";
        write(root, profile, profile("blue", "before_orders"));
        try (var indexed = new Indexed(root, plugins)) {
            var initial = indexed.index();
            assertTable(indexed, BEFORE, "before_orders");

            write(root, profile, profile("green", "after_orders"));
            var refreshed = indexed.index();

            assertThat(refreshed.generationId()).isNotEqualTo(initial.generationId());
            assertTable(indexed, AFTER, "after_orders");
            assertThat(indexed.search.getById(BEFORE)).isEmpty();
            assertFreshParity(indexed, plugins, MAPPER, profile);
        }
    }

    @Test
    void newlyAmbiguousIncludeWithdrawsOnlyItsProvenPriorSource() throws Exception {
        var plugins = List.<RetrievalPlugin>of(new MyBatisRetrievalPlugin());
        write(root, MAPPER, """
                <mapper namespace="demo.Orders">
                  <select id="find">SELECT * FROM <include refid="demo.Fragments.target"/></select>
                </mapper>
                """);
        write(root, FRAGMENTS, fragment("before_orders"));
        try (var indexed = new Indexed(root, plugins)) {
            var initial = indexed.index();
            assertTable(indexed, BEFORE, "before_orders");

            String competing = "src/main/resources/Competing.xml";
            write(root, competing, fragment("after_orders"));
            var refreshed = indexed.index();

            assertThat(refreshed.generationId()).isNotEqualTo(initial.generationId());
            assertThat(refreshed.diagnostics()).extracting(Diagnostic::code)
                    .contains("mybatis.dynamic_sql_unresolved").doesNotContain("index.shrink_refused");
            assertThat(indexed.graph().linksFrom(STATEMENT)).isEmpty();
            assertThat(indexed.search.getById(BEFORE)).isEmpty();
            assertThat(indexed.search.getById(AFTER)).isEmpty();
            assertFreshParity(indexed, plugins, MAPPER, FRAGMENTS, competing);
        }
    }

    private static String profile(String databaseId, String table) {
        return """
                sourceRoots:
                  resource.main:
                    - src/main/resources
                pluginSettings:
                  mybatis:
                    databaseId: %s
                    identifierValues:
                      target: [%s]
                """.formatted(databaseId, table);
    }

    private void assertFreshParity(Indexed actual, List<RetrievalPlugin> plugins, String... paths) throws Exception {
        for (String path : paths) {
            write(oracle, path, Files.readString(root.resolve(path)));
        }
        try (var fresh = new Indexed(oracle, plugins)) {
            fresh.index();
            var incremental = actual.graph();
            var full = fresh.graph();
            assertThat(incremental.artifacts()).extracting(Artifact::id)
                    .containsExactlyInAnyOrderElementsOf(java.util.stream.StreamSupport
                            .stream(full.artifacts().spliterator(), false).map(Artifact::id).toList());
            assertThat(incremental.linksFrom(STATEMENT)).extracting(Link::id)
                    .containsExactlyInAnyOrderElementsOf(java.util.stream.StreamSupport
                            .stream(full.linksFrom(STATEMENT).spliterator(), false).map(Link::id).toList());
            assertThat(incremental.artifact(STATEMENT).map(Artifact::fields))
                    .isEqualTo(full.artifact(STATEMENT).map(Artifact::fields));
        }
    }

    private static void assertTable(Indexed indexed, String target, String name) {
        assertThat(indexed.graph().linksFrom(STATEMENT)).singleElement().satisfies(link -> {
            assertThat(link.targetId()).isEqualTo(target);
            assertThat(link.type()).isEqualTo("reads");
            assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        });
        assertThat(indexed.graph().artifact(STATEMENT).orElseThrow().fields()).containsEntry("tables", List.of(name));
    }

    private static String fragment(String name) {
        return "<mapper namespace='demo.Fragments'><sql id='target'>" + name + "</sql></mapper>";
    }

    private static String javaSql(String name) {
        return "package demo; interface Queries { String SQL = \"SELECT * FROM " + name + "\"; }";
    }

    private static void write(Path base, String path, String text) throws IOException {
        Path file = base.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private static final class Indexed implements AutoCloseable {
        private final LuceneArtifactSearch search = new LuceneArtifactSearch();
        private final GraphSnapshotStore graphs = new GraphSnapshotStore();
        private final IndexingCoordinator coordinator;
        private final Path project;

        Indexed(Path project, List<RetrievalPlugin> plugins) {
            this.project = project;
            this.coordinator = new IndexingCoordinator(search, graphs, new IndexingManifestStore(), plugins);
        }

        IndexingManifest index() {
            return coordinator.index(project);
        }

        GraphSnapshot graph() {
            return graphs.load(IndexingCoordinator.graphSnapshotPath(project));
        }

        @Override
        public void close() {
            search.close();
        }
    }

    private static final class LocalXmlOwner implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("fixture-xml", "1", List.of(), List.of(),
                    List.of("fixture.xml"), List.of(), List.of(), List.of(), List.of(), List.of(),
                    List.of(), List.of(), List.of(), List.of(IncrementalCapabilities.PER_FILE_SAFE), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> {
                if (!context.accepts(FRAGMENTS) || !Files.exists(root.resolve(FRAGMENTS))) {
                    return List.of();
                }
                var evidence = new Evidence("fixture-xml", FRAGMENTS, 1, 1, "", "Fixture-owned XML",
                        Confidence.EXACT);
                return List.of(new Artifact("fixture.xml:fragments", "fixture.xml", "root", "Fragments",
                        "Fragments", "Fixture", "Fixture", FRAGMENTS, Map.of(), "fixture-xml", "fixture",
                        List.of(evidence)));
            });
        }
    }
}
