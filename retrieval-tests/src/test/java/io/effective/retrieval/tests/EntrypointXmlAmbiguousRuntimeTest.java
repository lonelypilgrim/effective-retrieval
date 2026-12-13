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
 * Feature 261 (T051, US3) — honest signal when the declared handler name is ambiguous (overloaded). Two
 * indexed overloads of the named method → TWO entrypoint.profile.handled_by links → the core fan-out seam
 * emits entrypoint.ambiguous_handler (WARN) naming BOTH java.method ids, expands exactly ONE deterministic
 * primary (lowest target id) into downstream, states the pick is arbitrary, and lists both candidates (no
 * silent collapse).
 */
class EntrypointXmlAmbiguousRuntimeTest {

    @TempDir
    Path projectRoot;

    private static final String ENTRY_ID =
            "entrypoint.profile:webapp/WEB-INF/controller.xml#/find+get";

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
    void overloadedHandlerFansOutWithAmbiguousHandlerAndDeterministicPrimary() throws Exception {
        // Two overloads of find(...) on the same class → both indexed as java.method. Each overload calls a
        // DISTINCT downstream method so primary-only expansion is observable: the PRIMARY (lowest target id =
        // find()) calls primaryDownstream(); the NON-PRIMARY (find(int)) calls nonPrimaryDownstream().
        write("src/main/java/com/acme/Sink.java",
                "package com.acme;\n"
                        + "public class Sink {\n"
                        + "  public String primaryDownstream() { return \"P\"; }\n"
                        + "  public String nonPrimaryDownstream() { return \"N\"; }\n"
                        + "}\n");
        write("src/main/java/com/acme/Finder.java",
                "package com.acme;\n"
                        + "public class Finder {\n"
                        + "  private final Sink sink = new Sink();\n"
                        + "  public String find() { return sink.primaryDownstream(); }\n"
                        + "  public String find(int id) { return sink.nonPrimaryDownstream(); }\n"
                        + "}\n");
        write("webapp/WEB-INF/controller.xml",
                "<site-conf xmlns=\"http://ofbiz.apache.org/Site-Conf\">\n"
                        + "  <request-map uri=\"/find\" method=\"get\">\n"
                        + "    <event type=\"java\" path=\"com.acme.Finder\" invoke=\"find\"/>\n"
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

        // Both overloads are bridged by handled_by (one link per overload).
        var snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        List<String> handledTargets = java.util.stream.StreamSupport
                .stream(snapshot.linksFrom(ENTRY_ID).spliterator(), false)
                .filter(l -> l.type().equals("entrypoint.profile.handled_by"))
                .map(l -> l.targetId()).sorted().toList();
        assertThat(handledTargets).containsExactly(
                "java.method:com.acme.Finder#find()",
                "java.method:com.acme.Finder#find(int)");

        EntrypointTraceResult trace = service.traceFromEntrypoint("/find", null,
                RetrievalControls.defaults(), null);

        // Two candidate rows for the one entrypoint, both with a non-null handler (no silent collapse).
        List<String> candidateHandlers = trace.candidates().stream()
                .filter(c -> c.artifactId().equals(ENTRY_ID) && c.handler() != null)
                .map(c -> c.handler().artifactId()).toList();
        assertThat(candidateHandlers).containsExactly(
                "java.method:com.acme.Finder#find()",
                "java.method:com.acme.Finder#find(int)");

        // The ambiguous_handler WARN names the entrypoint + BOTH candidates and the arbitrary primary.
        Diagnostic ambiguous = trace.envelope().diagnostics().stream()
                .filter(d -> d.code().equals("entrypoint.ambiguous_handler")).findFirst().orElseThrow();
        assertThat(ambiguous.message()).contains(ENTRY_ID)
                .contains("java.method:com.acme.Finder#find()")
                .contains("java.method:com.acme.Finder#find(int)")
                .containsIgnoringCase("arbitrary");
        assertThat(ambiguous.affectedArtifactIds()).contains(
                "java.method:com.acme.Finder#find()",
                "java.method:com.acme.Finder#find(int)");

        // Exactly ONE deterministic primary (lowest target id = find() < find(int)) is expanded: the
        // downstream segment contains the PRIMARY's callee (primaryDownstream) and NOT the non-primary's
        // callee (nonPrimaryDownstream) — proving primary-only expansion, not expand-all (FR-008).
        List<String> downstreamIds = trace.downstreamCalls().stream()
                .map(io.effective.retrieval.core.runtime.trace.TraceHop::artifactId).toList();
        assertThat(downstreamIds).anyMatch(id -> id.contains("primaryDownstream"));
        assertThat(downstreamIds).noneMatch(id -> id.contains("nonPrimaryDownstream"));

        assertThat(trace.envelope().diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("entrypoint.unresolved_handler", "entrypoint.no_match");
    }
}
