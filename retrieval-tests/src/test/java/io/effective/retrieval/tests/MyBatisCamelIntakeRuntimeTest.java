package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.IndexingAbort;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.PluginRunStatus;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.mybatis.MyBatisRetrievalPlugin;
import io.effective.retrieval.plugin.sql.SqlSchemaRetrievalPlugin;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class MyBatisCamelIntakeRuntimeTest {
    private static final String HEALTHY = "src/main/resources/AHealthy.xml";
    private static final String POISON = "src/main/resources/ZPoison.xml";
    private static final String HEALTHY_ID = "mybatis.statement:demo.Healthy.read";
    private static final String POISON_ID = "mybatis.statement:demo.Poison.read";
    private static final String HEALTHY_TABLE = "db.table:catalog=@missing;schema=@missing;table=u:HEALTHY_TABLE";
    private static final String POISON_TABLE = "db.table:catalog=@missing;schema=@missing;table=u:POISON_TABLE";
    private static final String DDL_SURVIVOR = "db.table:catalog=@missing;schema=@missing;table=u:DDL_SURVIVOR";
    private static final String ABORT = "mybatis.sql_analysis_aborted";

    @TempDir Path root;

    @ParameterizedTest
    @ValueSource(strings = {"cancelled", "watchdog"})
    void typedAbortFromIntakeFailsFreshAttemptAndExcludingSourcePermitsRecovery(String reason) throws Exception {
        writeMappers();
        var plugin = new IntakeFaultPlugin(file -> {
            throw new IndexingAbort(abortDiagnostic(reason));
        });
        try (var indexed = new Indexed(root, plugin)) {
            var failed = indexed.service.indexProject(root);

            assertThat(failed.freshness()).isEqualTo("FAILED");
            assertThat(plugin.faultCount).isEqualTo(1);
            assertThat(failed.diagnostics()).filteredOn(d -> d.code().equals(ABORT)).singleElement()
                    .satisfies(d -> assertAbort(d, reason));
            assertThat(failed.diagnostics()).extracting(Diagnostic::code)
                    .doesNotContain("mybatis.xml_parse_failure", "index.artifact_extraction_incomplete");
            assertThat(IndexingCoordinator.manifestPath(root)).doesNotExist();
            assertThat(IndexingCoordinator.graphSnapshotPath(root)).doesNotExist();
            assertThat(FileFactCache.cachePath(IndexingCoordinator.workspacePath(root))).doesNotExist();
            assertThat(indexed.search.currentGenerationId()).isEmpty();
            assertThat(indexed.search.getById(HEALTHY_ID)).isEmpty();
            assertThat(indexed.search.getById(HEALTHY_TABLE)).isEmpty();
            assertThat(indexed.search.getById(POISON_ID)).isEmpty();

            write("retrieval-profile.yml", """
                    exclude:
                      - "src/main/resources/ZPoison.xml"
                    """);
            var recovered = indexed.coordinator.index(root);

            assertThat(plugin.faultCount).isEqualTo(1);
            assertThat(root.resolve(POISON)).exists();
            assertThat(recovered.pluginStatuses()).singleElement().satisfies(status -> {
                assertThat(status.pluginId()).isEqualTo("mybatis");
                assertThat(status.runStatus()).isEqualTo(PluginRunStatus.COMPLETED);
            });
            assertThat(recovered.diagnostics()).extracting(Diagnostic::code)
                    .contains("profile.files_excluded")
                    .doesNotContain(ABORT, "index.coverage_violation");
            assertThat(indexed.search.currentGenerationId()).contains(recovered.generationId());
            assertThat(indexed.search.getById(HEALTHY_ID)).isPresent();
            assertThat(indexed.search.getById(POISON_ID)).isEmpty();
            assertThat(indexed.search.getById(POISON_TABLE)).isEmpty();
            assertThat(indexed.graphs.load(IndexingCoordinator.graphSnapshotPath(root)).linksFrom(HEALTHY_ID))
                    .extracting(Link::targetId).containsExactly(HEALTHY_TABLE);
        }
    }

    @Test
    void ordinaryFileReadFailureIsNeitherXmlFormatRejectionNorFatalAbort() throws Exception {
        writeMappers();
        write("db/schema.sql", "CREATE TABLE ddl_survivor (id INT);");
        var plugin = new IntakeFaultPlugin(path -> {
            throw new java.io.IOException("Injected read failure for admitted XML");
        });
        try (var indexed = new Indexed(root, plugin, new SqlSchemaRetrievalPlugin())) {
            IndexingManifest manifest = indexed.coordinator.index(root);

            assertThat(plugin.faultCount).isEqualTo(1);
            assertThat(root.resolve(POISON)).exists();
            assertThat(root.resolve(HEALTHY)).exists();
            assertThat(manifest.pluginStatuses()).filteredOn(status -> status.pluginId().equals("mybatis"))
                    .singleElement().satisfies(status -> assertThat(status.runStatus()).isEqualTo(PluginRunStatus.FAILED));
            assertThat(manifest.pluginStatuses()).filteredOn(status -> status.pluginId().equals("sql-schema"))
                    .singleElement().satisfies(status -> assertThat(status.runStatus()).isEqualTo(PluginRunStatus.COMPLETED));
            assertThat(manifest.diagnostics()).extracting(Diagnostic::code)
                    .contains("index.artifact_extraction_incomplete")
                    .doesNotContain(ABORT, "mybatis.xml_parse_failure");
            assertThat(indexed.search.currentGenerationId()).contains(manifest.generationId());
            assertThat(indexed.search.getById(HEALTHY_ID)).isEmpty();
            assertThat(indexed.search.getById(POISON_ID)).isEmpty();
            assertThat(indexed.search.getById(DDL_SURVIVOR)).isPresent();
            assertThat(indexed.graphs.load(IndexingCoordinator.graphSnapshotPath(root)).artifacts())
                    .filteredOn(artifact -> artifact.kind().equals("db.table"))
                    .extracting(Artifact::id).containsExactly(DDL_SURVIVOR);
        }
    }

    private void writeMappers() throws IOException {
        write(HEALTHY, """
                <mapper namespace="demo.Healthy">
                  <select id="read">SELECT * FROM healthy_table</select>
                </mapper>
                """);
        write(POISON, """
                <mapper namespace="demo.Poison">
                  <select id="read">SELECT * FROM poison_table</select>
                </mapper>
                """);
    }

    private void write(String relative, String text) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private static Diagnostic abortDiagnostic(String reason) {
        return new Diagnostic(ABORT, DiagnosticSeverity.ERROR, "Controlled MyBatis intake abort.",
                List.of(), POISON, List.of(), "Exclude the offending file and retry indexing.",
                "fixture", "mybatis", Map.of("reason", reason, "sourcePath", POISON));
    }

    private static void assertAbort(Diagnostic diagnostic, String reason) {
        assertThat(diagnostic.sourceLocation()).isEqualTo(POISON);
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.ERROR);
        assertThat(diagnostic.producer()).isEqualTo("mybatis");
        assertThat(diagnostic.details()).containsEntry("reason", reason).containsEntry("sourcePath", POISON);
    }

    @FunctionalInterface
    private interface Fault {
        void apply(Path file) throws IOException;
    }

    /** Runs the production extractor with a per-test fault at the admission-to-read boundary. */
    private static final class IntakeFaultPlugin extends MyBatisRetrievalPlugin {
        private final Fault fault;
        private int faultCount;

        IntakeFaultPlugin(Fault fault) {
            this.fault = fault;
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            ArtifactExtractor real = super.artifactExtractors().getFirst();
            return List.of((project, context) -> {
                var decorated = new ExtractionContext(context.projectProfile(), context.artifactLookup()) {
                    @Override
                    public boolean accepts(Path projectRoot, Path candidate) {
                        boolean allowed = context.accepts(projectRoot, candidate);
                        if (allowed && candidate.equals(project.resolve(POISON))) {
                            faultCount++;
                            try {
                                fault.apply(candidate);
                            } catch (IOException ex) {
                                throw new UncheckedIOException(ex);
                            }
                        }
                        return allowed;
                    }

                    @Override
                    public void emit(Diagnostic diagnostic) {
                        context.emit(diagnostic);
                    }
                };
                decorated.setParseRunState(context.parseRunState());
                return real.extract(project, decorated);
            });
        }
    }

    private static final class Indexed implements AutoCloseable {
        private final LuceneArtifactSearch search = new LuceneArtifactSearch();
        private final GraphSnapshotStore graphs = new GraphSnapshotStore();
        private final IndexingCoordinator coordinator;
        private final RetrievalService service;

        Indexed(Path project, RetrievalPlugin... plugins) {
            var manifests = new IndexingManifestStore();
            coordinator = new IndexingCoordinator(search, graphs, manifests, List.of(plugins));
            service = new RetrievalService(coordinator, search, new GraphTraversalService(), graphs, manifests, project);
        }

        @Override
        public void close() {
            search.close();
        }
    }
}
