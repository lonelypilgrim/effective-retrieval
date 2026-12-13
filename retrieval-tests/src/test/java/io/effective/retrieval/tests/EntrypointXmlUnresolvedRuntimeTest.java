package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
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
 * Feature 261 (T041, US2) — honest signal when a declared handler is NOT in the graph. A request-map names a
 * Java handler whose class/method is not indexed → the entrypoint.profile artifact still exists (the route is
 * real), NO entrypoint.profile.handled_by link is minted (non-dangling), and forward trace_boundary_flow
 * carries entrypoint.unresolved_handler (WARN) with an empty forward segment BY DIAGNOSTIC, not silently.
 */
class EntrypointXmlUnresolvedRuntimeTest {

    @TempDir
    Path projectRoot;

    private static final String ENTRY_ID =
            "entrypoint.profile:webapp/WEB-INF/controller.xml#/ghost+get";

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private RetrievalService indexAndServe() {
        List<RetrievalPlugin> plugins =
                List.of(new JavaSourceRetrievalPlugin(), new EntrypointXmlRetrievalPlugin());
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        return RetrievalRuntimeFactory.withPlugins(plugins).create(projectRoot);
    }

    @Test
    void unindexedHandlerYieldsEntrypointButUnresolvedHandler() throws Exception {
        // The controller names com.acme.Ghost#list, but no such Java type is in the project → not indexed.
        write("src/main/java/com/acme/Present.java",
                "package com.acme;\npublic class Present { public String ok() { return \"\"; } }\n");
        write("webapp/WEB-INF/controller.xml",
                "<site-conf xmlns=\"http://ofbiz.apache.org/Site-Conf\">\n"
                        + "  <request-map uri=\"/ghost\" method=\"get\">\n"
                        + "    <event type=\"java\" path=\"com.acme.Ghost\" invoke=\"list\"/>\n"
                        + "  </request-map>\n"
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
        RetrievalService service = indexAndServe();

        // The entrypoint artifact exists in the snapshot (the route is real).
        var snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        assertThat(snapshot.artifact(ENTRY_ID)).isPresent();
        // NO handled_by link from the unresolved entrypoint.
        assertThat(snapshot.linksFrom(ENTRY_ID)).noneMatch(l ->
                l.type().equals("entrypoint.profile.handled_by"));

        EntrypointTraceResult trace = service.traceFromEntrypoint("/ghost", null,
                RetrievalControls.defaults(), null);

        var candidate = trace.candidates().stream().filter(c -> c.artifactId().equals(ENTRY_ID))
                .findFirst().orElseThrow();
        assertThat(candidate.handler()).isNull();
        assertThat(candidate.unresolvedReason()).isNotBlank();
        assertThat(trace.downstreamCalls()).isEmpty(); // empty BY DIAGNOSTIC, not silent.
        assertThat(trace.envelope().diagnostics()).extracting(Diagnostic::code)
                .contains("entrypoint.unresolved_handler")
                .doesNotContain("entrypoint.ambiguous_handler");
    }
}
