package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guards the retrievability of {@code config.property} artifacts (feature 067) through the REAL
 * end-to-end pipeline: properties plugin → {@link IndexingCoordinator} → Lucene. Comparison-report
 * May-31 scenario 13 reported "826 config.property indexed but kindFilter returns 0"; a systematic
 * reproduction (this test + a Lucene-unit repro) showed the behavior is correct — config.property is
 * searchable by full key, segment, and prefix, and {@code kindFilter="config.property"} both INCLUDES
 * matching properties and EXCLUDES other kinds. This test locks that contract so any future
 * regression (e.g. the kind dropped from the Lucene index, or a kind allowlist) is caught.
 */
class ConfigPropertySearchContractTest {

    @TempDir
    Path projectRoot;

    private LuceneArtifactSearch lucene;

    private static final RetrievalControls CONTROLS = RetrievalControls.defaults();

    @BeforeEach
    void index() throws IOException {
        // A config.property file plus a java.class whose simple name collides with a property
        // segment, so kindFilter isolation is meaningfully exercised.
        write("src/main/resources/app.properties",
                "# config\nfoo.timeout=30\nserver.port=8080\nmail.smtp.host=localhost\n");
        write("src/main/java/com/acme/Server.java",
                "package com.acme;\npublic class Server {\n    public void start() {}\n}\n");

        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        lucene = new LuceneArtifactSearch();
        new IndexingCoordinator(lucene, new GraphSnapshotStore(), new IndexingManifestStore(), plugins)
                .index(projectRoot);
    }

    @Test
    void fullKeyQueryWithKindFilterReturnsTheProperty() {
        List<RankedResult> r = lucene.search("foo.timeout", "config.property", null, CONTROLS);
        assertThat(r).extracting(RankedResult::id).containsExactly("config.property:foo.timeout");
    }

    @Test
    void segmentQueryWithKindFilterReturnsTheProperty() {
        assertThat(lucene.search("timeout", "config.property", null, CONTROLS))
                .extracting(RankedResult::id).contains("config.property:foo.timeout");
        assertThat(lucene.search("port", "config.property", null, CONTROLS))
                .extracting(RankedResult::id).contains("config.property:server.port");
    }

    @Test
    void prefixSegmentQueryWithKindFilterReturnsTheProperty() {
        assertThat(lucene.search("mail", "config.property", null, CONTROLS))
                .extracting(RankedResult::id).contains("config.property:mail.smtp.host");
    }

    @Test
    void kindFilterIsolatesConfigPropertyFromOtherKinds() {
        // Query "server" matches both config.property:server.port and java.class:com.acme.Server.
        List<RankedResult> all = lucene.search("server", null, null, CONTROLS);
        assertThat(all).extracting(RankedResult::id)
                .contains("config.property:server.port", "java.class:com.acme.Server");

        // kindFilter=config.property keeps only the property.
        List<RankedResult> props = lucene.search("server", "config.property", null, CONTROLS);
        assertThat(props).extracting(RankedResult::id).contains("config.property:server.port");
        assertThat(props).extracting(RankedResult::id).doesNotContain("java.class:com.acme.Server");

        // kindFilter=java.class keeps only the class — proving the filter is honored both ways.
        List<RankedResult> classes = lucene.search("server", "java.class", null, CONTROLS);
        assertThat(classes).extracting(RankedResult::id).contains("java.class:com.acme.Server");
        assertThat(classes).extracting(RankedResult::id).doesNotContain("config.property:server.port");
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
