package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchContentTokens;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 470 (T040): through the real pipeline (every installed plugin, IndexingCoordinator, Lucene),
 * a Java body string literal that fails feature 287's distinctive gate finds the member holding it; a
 * literal bound to a credential key does not; and the match is BM25, not the CONTENT phase (FR-009).
 */
class JavaBodyLiteralSearchRuntimeTest {

    private static final RetrievalControls CONTROLS = RetrievalControls.defaults();
    private static final String DOWNLOAD = "java.method:com.acme.web.DownloadController#writeHeader(Response)";
    private static final String DAO = "java.method:com.acme.dao.ObsDao#byPatient(String)";
    private static final String CONN = "java.method:com.acme.dao.Conn#open()";

    @TempDir
    Path projectRoot;

    private LuceneArtifactSearch lucene;

    @BeforeEach
    void index() throws IOException {
        write("src/main/java/com/acme/web/Response.java", """
                package com.acme.web;
                public interface Response { void setHeader(String name, String value); }
                """);
        write("src/main/java/com/acme/web/DownloadController.java", """
                package com.acme.web;
                public class DownloadController {
                    public void writeHeader(Response response) {
                        response.setHeader("Content-Disposition", "attachment");
                    }
                }
                """);
        write("src/main/java/com/acme/dao/ObsDao.java", """
                package com.acme.dao;
                public class ObsDao {
                    public String byPatient(String id) {
                        return "select c from Obs c where c.encounterUuid = :id";
                    }
                }
                """);
        write("src/main/java/com/acme/dao/Conn.java", """
                package com.acme.dao;
                public class Conn {
                    public void open() {
                        String dbPassword = "hunter2zq";
                        System.setProperty("db.url", "jdbcurlzq");
                    }
                }
                """);
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        lucene = new LuceneArtifactSearch();
        new IndexingCoordinator(lucene, new GraphSnapshotStore(), new IndexingManifestStore(), plugins)
                .index(projectRoot);
    }

    @Test
    void aHeaderNameUsedInAMethodBodyFindsThatMethodFirstByBm25() {
        List<RankedResult> results = lucene.search("Content-Disposition", null, null, CONTROLS);
        assertThat(results).isNotEmpty();
        assertThat(results.getFirst().id()).isEqualTo(DOWNLOAD);
        assertThat(results.getFirst().matchPhase()).isEqualTo(MatchPhase.BM25);
    }

    @Test
    void anHqlFragmentFindsTheDaoMethod() {
        // "encounterUuid" appears in no identifier of the fixture, so only the body literal can match it.
        assertThat(lucene.search("encounterUuid", null, null, CONTROLS))
                .extracting(RankedResult::id).contains(DAO);
        assertThat(lucene.search("encounterUuid", "java.method", null, CONTROLS).getFirst().id()).isEqualTo(DAO);
    }

    @Test
    void aLiteralBoundToACredentialKeyIsNotSearchableButItsSiblingIs() {
        assertThat(lucene.search("hunter2zq", null, null, CONTROLS)).extracting(RankedResult::id).doesNotContain(CONN);
        assertThat(lucene.search("jdbcurlzq", null, null, CONTROLS)).extracting(RankedResult::id).contains(CONN);
    }

    @Test
    void bodyLiteralsAreNotRoutedIntoTheContentPhaseFields() {
        var artifacts = io.effective.retrieval.tests.incremental.IncrementalOracleHarness.capture(projectRoot).artifactsById();
        for (String id : List.of(DOWNLOAD, DAO, CONN)) {
            assertThat(artifacts).containsKey(id);
            assertThat(artifacts.get(id).fields()).as(id)
                    .containsKey("bodyStringLiterals")
                    .doesNotContainKeys(SearchContentTokens.FIELD, SearchContentTokens.DEFINING_FIELD);
        }
    }

    @Test
    void theJavaSourcePluginVersionMovedSoOldIndexesReExtract() {
        // IndexingCoordinator.pluginVersionsChanged forces a full re-extraction when a plugin's version
        // differs from the manifest's (the generic path NestedPluginRootsUpgradeTest exercises); this pins
        // the bump that makes an index written before feature 470 pick up bodyStringLiterals.
        // 470 took 0.1.3 -> 0.1.4; a later feature may move it further (471: 0.1.5).
        assertThat(new JavaSourceRetrievalPlugin().descriptor().version()).isNotEqualTo("0.1.3");
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
