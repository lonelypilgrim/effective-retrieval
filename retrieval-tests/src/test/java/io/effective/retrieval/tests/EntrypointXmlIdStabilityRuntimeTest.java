package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.entrypointxml.EntrypointXmlRetrievalPlugin;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 261 (T071, RC-005c) — entrypoint ids are a pure function of (file path, attribute values) and are
 * byte-identical across re-index. Exercises the documented {@code (uri, method)} put/delete collision case
 * (two distinct composite ids) and asserts both ids are unchanged after a second full index.
 */
class EntrypointXmlIdStabilityRuntimeTest {

    @TempDir
    Path projectRoot;

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private void index() {
        List<RetrievalPlugin> plugins =
                List.of(new JavaSourceRetrievalPlugin(), new EntrypointXmlRetrievalPlugin());
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
    }

    private List<String> entrypointIds() {
        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        return java.util.stream.StreamSupport.stream(snapshot.artifacts().spliterator(), false)
                .filter(a -> "entrypoint.profile".equals(a.kind()))
                .map(Artifact::id)
                .sorted()
                .toList();
    }

    @Test
    void compositeIdsAreByteIdenticalAcrossReindex() throws Exception {
        write("src/main/java/com/acme/E.java",
                "package com.acme;\n"
                        + "public class E { public String put() { return \"\"; }"
                        + " public String del() { return \"\"; } }\n");
        write("webapp/WEB-INF/controller.xml",
                "<site-conf xmlns=\"http://ofbiz.apache.org/Site-Conf\">\n"
                        + "  <request-map uri=\"entity/change\" method=\"put\">"
                        + "<event type=\"java\" path=\"com.acme.E\" invoke=\"put\"/></request-map>\n"
                        + "  <request-map uri=\"entity/change\" method=\"delete\">"
                        + "<event type=\"java\" path=\"com.acme.E\" invoke=\"del\"/></request-map>\n"
                        + "</site-conf>\n");
        write("retrieval-profile.yml",
                "pluginSettings:\n"
                        + "  entrypoint-xml:\n"
                        + "    rules:\n"
                        + "      - name: ofbiz.controller\n"
                        + "        files: [\"**/WEB-INF/controller.xml\"]\n"
                        + "        element: request-map\n"
                        + "        idAttributes: [uri, method]\n"
                        + "        urlAttribute: uri\n"
                        + "        handler:\n"
                        + "          childElement: event\n"
                        + "          where: { type: java }\n"
                        + "          classAttribute: path\n"
                        + "          methodAttribute: invoke\n");

        index();
        List<String> first = entrypointIds();
        assertThat(first).containsExactly(
                "entrypoint.profile:webapp/WEB-INF/controller.xml#entity/change+delete",
                "entrypoint.profile:webapp/WEB-INF/controller.xml#entity/change+put");

        index(); // re-index from scratch.
        List<String> second = entrypointIds();

        assertThat(second).isEqualTo(first);
    }
}
