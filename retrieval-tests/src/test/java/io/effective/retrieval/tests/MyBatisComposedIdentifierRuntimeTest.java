package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.plugin.mybatis.MyBatisRetrievalPlugin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class MyBatisComposedIdentifierRuntimeTest {
    private static final String MAPPER = "src/main/java/demo/Orders.java";
    private static final String CONSTANT = "src/main/java/demo/Tables.java";
    private static final String SUFFIX_CONSTANT = "src/main/java/demo/Names.java";
    private static final String ALIAS_TARGET = "src/main/java/demo/Schemas.java";
    private static final String BASE = "src/main/java/demo/Base.java";
    private static final String MID = "src/main/java/demo/Mid.java";
    private static final String DATABASE_SELECTOR = "src/main/java/demo/Db.java";
    private static final String STATEMENT = "mybatis.statement:demo.Orders.find";
    private static final String BEFORE = "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS";
    private static final String AFTER = "db.table:catalog=@missing;schema=u:ARCHIVE;table=u:ORDERS";
    private static final String MAPPER_SOURCE = """
            package demo;
            import org.apache.ibatis.annotations.Select;
            interface Orders {
                @Select(%s)
                int find();
            }
            """;
    private static final String SUFFIX_SOURCE = """
            package demo;
            interface Names { String TABLE = ".orders"; }
            """;
    private static final String ALIAS_SOURCE = """
            package demo;
            interface Schemas {
                String SALES = "sales";
                String ARCHIVE = "archive";
            }
            """;

    static Stream<Arguments> composedSql() {
        return Stream.of(
                Arguments.of("static", "\"SELECT * FROM \" + Tables.SCHEMA + \".orders\"", false, List.of(CONSTANT)),
                Arguments.of("script", "\"<script>SELECT * FROM \" + Tables.SCHEMA + \".orders</script>\"",
                        false, List.of(CONSTANT)),
                Arguments.of("script with two constant origins",
                        "\"<script>SELECT * FROM \" + Tables.SCHEMA + Names.TABLE + \"</script>\"",
                        false, List.of(SUFFIX_CONSTANT, CONSTANT)),
                Arguments.of("static with edited intermediate constant",
                        "\"SELECT * FROM \" + Tables.SCHEMA + \".orders\"", true, List.of(ALIAS_TARGET, CONSTANT)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("composedSql")
    void editingOnlyTheSchemaConstantWithdrawsTheOldTableFromGraphAndLucene(
            String form, String expression, boolean throughAlias, List<String> expectedInputs,
            @TempDir Path project, @TempDir Path oracle) throws IOException {
        assertWithdrawal(project, oracle, form, Map.of(MAPPER, MAPPER_SOURCE.formatted(expression),
                        CONSTANT, tables("sales", throughAlias), SUFFIX_CONSTANT, SUFFIX_SOURCE, ALIAS_TARGET, ALIAS_SOURCE),
                CONSTANT, tables("archive", throughAlias), expectedInputs, expectedInputs);
    }

    @ParameterizedTest(name = "script={0}")
    @ValueSource(booleans = {false, true})
    void addingTheFieldToAnIntermediateInterfaceWithdrawsTheInheritedTable(boolean script,
            @TempDir Path project, @TempDir Path oracle) throws IOException {
        String expression = script ? "\"<script>SELECT * FROM \" + SCHEMA + \".orders</script>\""
                : "\"SELECT * FROM \" + SCHEMA + \".orders\"";
        String mapper = MAPPER_SOURCE.formatted(expression).replace("interface Orders {", "interface Orders extends Mid {");
        assertWithdrawal(project, oracle, "inherited lookup",
                Map.of(MAPPER, mapper, BASE, "package demo; interface Base { String SCHEMA = \"sales\"; }",
                        MID, "package demo; interface Mid extends Base {}"),
                MID, "package demo; interface Mid extends Base { String SCHEMA = \"archive\"; }",
                List.of(BASE, MID), List.of(MID));
    }

    @Test
    void changingAnExternalDatabaseSelectorWithdrawsItsTableWhenDefaultWins(
            @TempDir Path project, @TempDir Path oracle) throws IOException {
        String mapper = """
                package demo;
                import org.apache.ibatis.annotations.Select;
                interface Orders {
                    @Select(value = "SELECT * FROM sales.orders", databaseId = Db.ID)
                    @Select("SELECT * FROM archive.orders")
                    int find();
                }
                """;
        String profile = """
                pluginSettings:
                  mybatis:
                    databaseId: reporting
                """;
        assertWithdrawal(project, oracle, "external database selector",
                Map.of(MAPPER, mapper, "retrieval-profile.yml", profile,
                        DATABASE_SELECTOR, "package demo; interface Db { String ID = \"reporting\"; }"),
                DATABASE_SELECTOR, "package demo; interface Db { String ID = \"warehouse\"; }",
                List.of(DATABASE_SELECTOR), List.of(DATABASE_SELECTOR));
    }

    @Test
    void changingAnInactiveSelectorWithdrawsTheDefaultTableWhenNamedMappingWins(
            @TempDir Path project, @TempDir Path oracle) throws IOException {
        String mapper = """
                package demo;
                import org.apache.ibatis.annotations.Select;
                interface Orders {
                    @Select(value = "SELECT * FROM archive.orders", databaseId = Db.ID)
                    @Select("SELECT * FROM sales.orders")
                    int find();
                }
                """;
        String profile = """
                pluginSettings:
                  mybatis:
                    databaseId: reporting
                """;
        assertWithdrawal(project, oracle, "inactive external database selector",
                Map.of(MAPPER, mapper, "retrieval-profile.yml", profile,
                        DATABASE_SELECTOR, "package demo; interface Db { String ID = \"warehouse\"; }"),
                DATABASE_SELECTOR, "package demo; interface Db { String ID = \"reporting\"; }",
                List.of(DATABASE_SELECTOR), List.of(DATABASE_SELECTOR));
    }

    @Test
    void editingOnlyTheAliasTargetAlsoWithdrawsTheOldTable(@TempDir Path project, @TempDir Path oracle)
            throws IOException {
        assertWithdrawal(project, oracle, "terminal constant",
                Map.of(MAPPER, MAPPER_SOURCE.formatted("\"SELECT * FROM \" + Tables.SCHEMA + \".orders\""),
                        CONSTANT, tables("sales", true), ALIAS_TARGET, ALIAS_SOURCE),
                ALIAS_TARGET, ALIAS_SOURCE.replace("SALES = \"sales\"", "SALES = \"archive\""),
                List.of(ALIAS_TARGET, CONSTANT), List.of(ALIAS_TARGET, CONSTANT));
    }

    private static void assertWithdrawal(Path project, Path oracle, String form, Map<String, String> initialSources,
            String editedPath, String replacement, List<String> initialInputs, List<String> refreshedInputs)
            throws IOException {
        for (var source : initialSources.entrySet()) {
            write(project, source.getKey(), source.getValue());
        }

        var actualSearch = new LuceneArtifactSearch();
        var freshSearch = new LuceneArtifactSearch();
        try {
            IndexingCoordinator actual = coordinator(actualSearch);
            var initial = actual.index(project);
            GraphSnapshot baseline = graph(project);
            assertOnlyRead(baseline, BEFORE);
            assertThat(actualSearch.getById(BEFORE)).isPresent();
            assertThat(actualSearch.getById(AFTER)).isEmpty();

            write(project, editedPath, replacement);
            var refreshed = actual.index(project);
            GraphSnapshot incremental = graph(project);

            assertThat(refreshed.generationId()).isNotEqualTo(initial.generationId());
            assertOnlyRead(incremental, AFTER);
            assertThat(incremental.artifact(BEFORE)).isEmpty();
            assertThat(actualSearch.getById(BEFORE)).as("%s must also evict the prior table from Lucene", form).isEmpty();
            assertThat(actualSearch.getById(AFTER)).isPresent();
            assertInputPaths(baseline, initialInputs);
            assertInputPaths(incremental, refreshedInputs);
            assertThat(refreshed.diagnostics()).extracting(Diagnostic::code).doesNotContain("index.shrink_refused");
            assertThat(refreshed.diagnostics()).anySatisfy(diagnostic -> {
                assertThat(diagnostic.code()).isEqualTo("index.incremental_fallback");
                assertThat(diagnostic.details()).containsEntry("reason", "artifact_rebind");
            });

            for (var source : initialSources.entrySet()) {
                write(oracle, source.getKey(), source.getKey().equals(editedPath) ? replacement : source.getValue());
            }
            coordinator(freshSearch).index(oracle);
            GraphSnapshot fresh = graph(oracle);
            assertOnlyRead(fresh, AFTER);
            assertThat(freshSearch.getById(BEFORE)).isEmpty();
            assertThat(incremental.artifacts()).extracting(Artifact::id).containsExactlyInAnyOrderElementsOf(
                    StreamSupport.stream(fresh.artifacts().spliterator(), false).map(Artifact::id).toList());
            assertThat(incremental.linksFrom(STATEMENT)).extracting(Link::id, Link::evidence)
                    .containsExactlyElementsOf(StreamSupport.stream(fresh.linksFrom(STATEMENT).spliterator(), false)
                            .map(link -> org.assertj.core.api.Assertions.tuple(link.id(), link.evidence())).toList());
            assertThat(actualSearch.getById(STATEMENT).map(Artifact::fields))
                    .isEqualTo(freshSearch.getById(STATEMENT).map(Artifact::fields));
            assertThat(actualSearch.getById(AFTER).map(Artifact::fields))
                    .isEqualTo(freshSearch.getById(AFTER).map(Artifact::fields));

            write(project, editedPath, initialSources.get(editedPath));
            var restored = actual.index(project);
            GraphSnapshot restoredGraph = graph(project);
            assertThat(restored.generationId()).isNotEqualTo(refreshed.generationId());
            assertOnlyRead(restoredGraph, BEFORE);
            assertThat(restoredGraph.artifact(AFTER)).isEmpty();
            assertThat(actualSearch.getById(AFTER)).as("%s must also evict the second table on reversal", form).isEmpty();
            assertThat(actualSearch.getById(BEFORE)).isPresent();
            assertInputPaths(restoredGraph, initialInputs);
        } finally {
            actualSearch.close();
            freshSearch.close();
        }
    }

    private static void assertInputPaths(GraphSnapshot snapshot, List<String> paths) {
        assertThat(snapshot.linksFrom(STATEMENT)).singleElement().satisfies(link ->
                assertThat(link.fields().get("mybatis.analysis")).isInstanceOfSatisfying(Map.class,
                        dependency -> assertThat(dependency.get("sourceInputs")).isEqualTo(paths.isEmpty() ? null : paths)));
    }

    private static void assertOnlyRead(GraphSnapshot graph, String target) {
        assertThat(graph.artifact(target)).isPresent();
        assertThat(graph.linksFrom(STATEMENT)).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("reads");
            assertThat(link.targetId()).isEqualTo(target);
            assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        });
    }

    private static IndexingCoordinator coordinator(LuceneArtifactSearch search) {
        return new IndexingCoordinator(search, new GraphSnapshotStore(), new IndexingManifestStore(),
                List.of(new MyBatisRetrievalPlugin(), new JavaSourceRetrievalPlugin()));
    }

    private static GraphSnapshot graph(Path root) {
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
    }

    private static String tables(String schema, boolean throughAlias) {
        return """
                package demo;
                interface Tables {
                    String SCHEMA = %s;
                }
                """.formatted(throughAlias ? "Schemas." + schema.toUpperCase(Locale.ROOT) : "\"" + schema + "\"");
    }

    private static void write(Path root, String relative, String source) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }
}
