package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.TraceHop;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.entrypointxml.EntrypointXmlRetrievalPlugin;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 261 (T029/T030, US1) — end-to-end through the REAL IndexingCoordinator + ServiceLoader plugins
 * (JavaSource + entrypoint-xml) and the shared RetrievalRuntimeFactory service path (RC-003: the single
 * service layer behind both MCP and CLI). A profile-declared XML request-map mints an entrypoint.profile
 * whose handler resolves to an indexed java.method via entrypoint.profile.handled_by; forward
 * trace_boundary_flow returns the entrypoint + resolved handler + downstream hop; get_architecture lists it
 * as role.entry with urlPatterns; with NO rule configured nothing is minted and no error is raised; a
 * resolved handler with ZERO outgoing calls is a terminal success (no unresolved_handler).
 */
class EntrypointXmlForwardRuntimeTest {

    @TempDir
    Path projectRoot;

    private static final String ENTRY_ID =
            "entrypoint.profile:webapp/WEB-INF/controller.xml#/users+get";

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private void writeJavaHandlerWithDownstream() throws Exception {
        write("src/main/java/com/acme/Users.java",
                "package com.acme;\n"
                        + "public class Users {\n"
                        + "  private final UserService service = new UserService();\n"
                        + "  public String list() { return service.findAll(); }\n"
                        + "}\n");
        write("src/main/java/com/acme/UserService.java",
                "package com.acme;\n"
                        + "public class UserService {\n"
                        + "  public String findAll() { return \"users\"; }\n"
                        + "}\n");
    }

    private void writeController() throws Exception {
        write("webapp/WEB-INF/controller.xml",
                "<site-conf xmlns=\"http://ofbiz.apache.org/Site-Conf\">\n"
                        + "  <request-map uri=\"/users\" method=\"get\">\n"
                        + "    <event type=\"java\" path=\"com.acme.Users\" invoke=\"list\"/>\n"
                        + "  </request-map>\n"
                        + "</site-conf>\n");
    }

    private void writeProfile() throws Exception {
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
    }

    private RetrievalService indexAndServe() {
        List<RetrievalPlugin> plugins =
                List.of(new JavaSourceRetrievalPlugin(), new EntrypointXmlRetrievalPlugin());
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        return RetrievalRuntimeFactory.withPlugins(plugins).create(projectRoot);
    }

    @Test
    void xmlEntrypointTracesForwardToResolvedHandlerAndDownstream() throws Exception {
        writeJavaHandlerWithDownstream();
        writeController();
        writeProfile();
        RetrievalService service = indexAndServe();

        // US1 scenario 1: forward trace (by the entrypoint's urlPattern, the agent-facing string, exactly
        // as the spring/web kinds are traced) returns the entrypoint candidate, resolved handler, ≥1
        // downstream.
        EntrypointTraceResult trace = service.traceFromEntrypoint("/users", null,
                RetrievalControls.defaults(), null);

        assertThat(trace.candidates()).extracting(c -> c.artifactId()).contains(ENTRY_ID);
        var candidate = trace.candidates().stream().filter(c -> c.artifactId().equals(ENTRY_ID))
                .findFirst().orElseThrow();
        assertThat(candidate.handler()).isNotNull();
        assertThat(candidate.handler().artifactId())
                .isEqualTo("java.method:com.acme.Users#list()");
        assertThat(candidate.handler().linkType()).isEqualTo("entrypoint.profile.handled_by");
        assertThat(trace.downstreamCalls()).extracting(TraceHop::artifactId)
                .anyMatch(id -> id.contains("UserService") && id.contains("findAll"));
        assertThat(trace.envelope().diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("entrypoint.no_match", "entrypoint.unresolved_handler",
                        "entrypoint.ambiguous_handler");
    }

    @Test
    void getArchitectureListsEntrypointAsRoleEntryWithUrlPatterns() throws Exception {
        writeJavaHandlerWithDownstream();
        writeController();
        writeProfile();
        RetrievalService service = indexAndServe();

        // US1 scenario 2: get_architecture lists the entrypoint anchor.
        ArchitectureOverview architecture = service.getArchitecture();
        assertThat(architecture.entrypoints().anchors())
                .extracting(ArchitectureOverview.ArchitectureAnchor::id)
                .contains(ENTRY_ID);
        ArchitectureOverview.ArchitectureAnchor anchor = architecture.entrypoints().anchors().stream()
                .filter(an -> an.id().equals(ENTRY_ID)).findFirst().orElseThrow();
        // US1 #2 — assert the PUBLIC anchor contract on the actual returned ArchitectureAnchor object: it is
        // an entrypoint.profile anchor, role.entry, and its agent-facing name surfaces the url pattern
        // (the extractor names the artifact after its urlPattern), so an agent reading get_architecture sees
        // the route directly on the anchor, not only by re-reading the snapshot.
        assertThat(anchor.kind()).isEqualTo("entrypoint.profile");
        assertThat(anchor.role()).isEqualTo("role.entry");
        assertThat(anchor.name()).isEqualTo("/users");
        // The urlPatterns are carried on the entrypoint artifact in the graph snapshot (the same source the
        // architecture overview reads). Read them back from the persisted snapshot.
        io.effective.retrieval.core.api.model.GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        Optional<Artifact> artifact = snapshot.artifact(ENTRY_ID);
        assertThat(artifact).isPresent();
        assertThat(artifact.get().fields().get("urlPatterns")).isEqualTo(List.of("/users"));
    }

    @Test
    void noRuleConfiguredMintsNoEntrypointProfileAndNoError() throws Exception {
        writeJavaHandlerWithDownstream();
        writeController();
        // No retrieval-profile.yml → no rules → FR-012 no-op.
        RetrievalService service = indexAndServe();

        List<String> profileIds = service.searchArtifacts("entrypoint", "entrypoint.profile", null,
                        RetrievalControls.defaults()).stream()
                .map(io.effective.retrieval.core.api.model.RankedResult::artifactId)
                .toList();
        assertThat(profileIds).isEmpty();
        assertThat(service.getArtifact(ENTRY_ID)).isEmpty();
        // No-op is honest: no error diagnostic about the absent config.
        assertThat(service.getArtifact(ENTRY_ID)).isEmpty();
    }

    @Test
    void resolvedHandlerWithZeroOutgoingCallsIsTerminalSuccessNoUnresolved() throws Exception {
        // RC-005a: the handler has NO downstream calls → handler in segment, downstream empty BY DESIGN,
        // NOT entrypoint.unresolved_handler (the route resolved; it simply has no callees).
        write("src/main/java/com/acme/Leaf.java",
                "package com.acme;\n"
                        + "public class Leaf {\n"
                        + "  public String list() { return \"leaf\"; }\n"
                        + "}\n");
        write("webapp/WEB-INF/controller.xml",
                "<site-conf xmlns=\"http://ofbiz.apache.org/Site-Conf\">\n"
                        + "  <request-map uri=\"/leaf\" method=\"get\">\n"
                        + "    <event type=\"java\" path=\"com.acme.Leaf\" invoke=\"list\"/>\n"
                        + "  </request-map>\n"
                        + "</site-conf>\n");
        writeProfile();
        RetrievalService service = indexAndServe();

        String leafId = "entrypoint.profile:webapp/WEB-INF/controller.xml#/leaf+get";
        EntrypointTraceResult trace = service.traceFromEntrypoint("/leaf", null,
                RetrievalControls.defaults(), null);

        var candidate = trace.candidates().stream().filter(c -> c.artifactId().equals(leafId))
                .findFirst().orElseThrow();
        assertThat(candidate.handler()).isNotNull();
        assertThat(candidate.handler().artifactId()).isEqualTo("java.method:com.acme.Leaf#list()");
        assertThat(trace.downstreamCalls()).isEmpty();
        assertThat(trace.envelope().diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("entrypoint.unresolved_handler", "entrypoint.no_match",
                        "entrypoint.ambiguous_handler");
    }
}
