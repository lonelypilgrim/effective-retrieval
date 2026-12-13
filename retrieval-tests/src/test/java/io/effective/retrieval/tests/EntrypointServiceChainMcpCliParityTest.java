package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.mcp.AsyncIndexReleaseFixture;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 262 (T071, RC-003) — MCP↔CLI parity for the service chain: the MCP and CLI facades return the
 * EQUIVALENT {@code trace_boundary_flow} result for the same service-routed entrypoint over the same on-disk
 * index, because both route the one shared {@link io.effective.retrieval.core.runtime.service.RetrievalService}
 * trace path. No new tool/command is added — the chain surfaces through the existing trace surface.
 */
class EntrypointServiceChainMcpCliParityTest {

    @TempDir
    Path projectRoot;

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private void writeFixture() throws Exception {
        write("src/main/java/com/x/BarService.java",
                "package com.x;\npublic class BarService { public String create() { return \"ok\"; } }\n");
        write("framework/services.xml",
                "<services>\n  <service name=\"createBar\" engine=\"java\" "
                        + "location=\"com.x.BarService\" invoke=\"create\"/>\n</services>\n");
        write("webapp/WEB-INF/controller.xml",
                "<site-conf xmlns=\"http://ofbiz.apache.org/Site-Conf\">\n"
                        + "  <request-map uri=\"/createBar\" method=\"get\">\n"
                        + "    <event type=\"service\" invoke=\"createBar\"/>\n"
                        + "  </request-map>\n"
                        + "</site-conf>\n");
        write("retrieval-profile.yml",
                "pluginSettings:\n"
                        + "  entrypoint-xml:\n"
                        + "    rules:\n"
                        + "      - kind: entrypoint.profile.service_route\n"
                        + "        files: [\"**/WEB-INF/controller.xml\"]\n"
                        + "        element: request-map\n"
                        + "        idAttributes: [uri, method]\n"
                        + "        urlAttribute: uri\n"
                        + "        join:\n"
                        + "          childElement: event\n"
                        + "          where: { type: [service, service-multi] }\n"
                        + "          nameAttribute: invoke\n"
                        + "          targetKind: entrypoint.profile.service\n"
                        + "      - kind: entrypoint.profile.service\n"
                        + "        files: [\"**/services.xml\"]\n"
                        + "        element: service\n"
                        + "        idAttributes: [name]\n"
                        + "        engineAttribute: engine\n"
                        + "        declaredTargetAttributes: [default-entity-name, location]\n"
                        + "        handler:\n"
                        + "          where: { engine: java }\n"
                        + "          classAttribute: location\n"
                        + "          methodAttribute: invoke\n");
    }

    @Test
    void mcpAndCliReturnTheSameServiceChainTrace() throws Exception {
        writeFixture();
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        cli.index(projectRoot);
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        io.effective.retrieval.core.api.model.RetrievalStatus submitted = mcp.indexProject(projectRoot);
        // Feature 358 (ROADMAP #222, FR-002): indexProject is ASYNC -- it submits to a daemon
        // pool and returns. Without this release the job keeps writing
        // <projectRoot>/.effective-retrieval while JUnit deletes the @TempDir, which surfaces as
        // "Failed to close extension context" against an unrelated test class.
        AsyncIndexReleaseFixture.awaitTerminal(mcp, projectRoot, submitted.jobId());

        EntrypointTraceResult cliTrace = cli.traceFromEntrypoint("/createBar", null,
                RetrievalControls.defaults(), null);
        EntrypointTraceResult mcpTrace = mcp.traceFromEntrypoint("/createBar", null,
                RetrievalControls.defaults(), null);

        String routeId = "entrypoint.profile.service_route:webapp/WEB-INF/controller.xml#/createBar+get";
        EntrypointCandidate cliRoute = cliTrace.candidates().stream()
                .filter(c -> c.artifactId().equals(routeId)).findFirst().orElseThrow();
        EntrypointCandidate mcpRoute = mcpTrace.candidates().stream()
                .filter(c -> c.artifactId().equals(routeId)).findFirst().orElseThrow();

        // Both facades agree on the resolved terminal handler + link type (the shared service layer).
        assertThat(mcpRoute.handler().artifactId()).isEqualTo(cliRoute.handler().artifactId())
                .isEqualTo("java.method:com.x.BarService#create()");
        assertThat(mcpRoute.handler().linkType()).isEqualTo(cliRoute.handler().linkType())
                .isEqualTo("entrypoint.profile.service.handled_by");
        // RC-003: the FULL candidate set and the diagnostic codes are equivalent across both facades.
        assertThat(mcpTrace.candidates().stream().map(EntrypointCandidate::artifactId).sorted().toList())
                .isEqualTo(cliTrace.candidates().stream().map(EntrypointCandidate::artifactId).sorted()
                        .toList());
        assertThat(mcpTrace.envelope().diagnostics().stream()
                .map(io.effective.retrieval.core.api.model.Diagnostic::code).sorted().toList())
                .isEqualTo(cliTrace.envelope().diagnostics().stream()
                        .map(io.effective.retrieval.core.api.model.Diagnostic::code).sorted().toList());
    }

    /** The non-java (entity-auto) typed-terminal route fixture: route -> entity-auto service (no java). */
    private void writeEntityAutoFixture() throws Exception {
        write("framework/services.xml",
                "<services>\n  <service name=\"createFoo\" engine=\"entity-auto\" "
                        + "default-entity-name=\"Foo\"/>\n</services>\n");
        write("webapp/WEB-INF/controller.xml",
                "<site-conf xmlns=\"http://ofbiz.apache.org/Site-Conf\">\n"
                        + "  <request-map uri=\"/createFoo\" method=\"get\">\n"
                        + "    <event type=\"service\" invoke=\"createFoo\"/>\n"
                        + "  </request-map>\n"
                        + "</site-conf>\n");
        write("retrieval-profile.yml",
                "pluginSettings:\n"
                        + "  entrypoint-xml:\n"
                        + "    rules:\n"
                        + "      - kind: entrypoint.profile.service_route\n"
                        + "        files: [\"**/WEB-INF/controller.xml\"]\n"
                        + "        element: request-map\n"
                        + "        idAttributes: [uri, method]\n"
                        + "        urlAttribute: uri\n"
                        + "        join:\n"
                        + "          childElement: event\n"
                        + "          where: { type: [service, service-multi] }\n"
                        + "          nameAttribute: invoke\n"
                        + "          targetKind: entrypoint.profile.service\n"
                        + "      - kind: entrypoint.profile.service\n"
                        + "        files: [\"**/services.xml\"]\n"
                        + "        element: service\n"
                        + "        idAttributes: [name]\n"
                        + "        engineAttribute: engine\n"
                        + "        declaredTargetAttributes: [default-entity-name, location]\n"
                        + "        handler:\n"
                        + "          where: { engine: java }\n"
                        + "          classAttribute: location\n"
                        + "          methodAttribute: invoke\n");
    }

    /**
     * RC-003 / Principle V — MCP↔CLI parity on the TYPED-TERMINAL DETAILS (not just codes). The java happy
     * path above asserts handler id, link type, candidate set, and diagnostic codes. This extends parity to
     * the entity-auto (non-java) path: tracing route → entity-auto service yields an
     * {@code entrypoint.unresolved_handler} whose {@code details} map carries engine + declaredTarget +
     * resolvedEntrypoint. Both facades MUST return the SAME full details map, not merely the same code.
     */
    @Test
    void mcpAndCliAgreeOnTypedTerminalDetailsForNonJavaServiceRoute() throws Exception {
        writeEntityAutoFixture();
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        cli.index(projectRoot);
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        io.effective.retrieval.core.api.model.RetrievalStatus submitted = mcp.indexProject(projectRoot);
        // Feature 358 (ROADMAP #222, FR-002): indexProject is ASYNC -- it submits to a daemon
        // pool and returns. Without this release the job keeps writing
        // <projectRoot>/.effective-retrieval while JUnit deletes the @TempDir, which surfaces as
        // "Failed to close extension context" against an unrelated test class.
        AsyncIndexReleaseFixture.awaitTerminal(mcp, projectRoot, submitted.jobId());

        EntrypointTraceResult cliTrace = cli.traceFromEntrypoint("/createFoo", null,
                RetrievalControls.defaults(), null);
        EntrypointTraceResult mcpTrace = mcp.traceFromEntrypoint("/createFoo", null,
                RetrievalControls.defaults(), null);

        Map<String, Object> cliDetails = unresolvedHandlerDetails(cliTrace);
        Map<String, Object> mcpDetails = unresolvedHandlerDetails(mcpTrace);

        // The typed terminal carries engine + declaredTarget + resolvedEntrypoint (the service entrypoint).
        String serviceId = "entrypoint.profile.service:framework/services.xml#createFoo";
        assertThat(cliDetails).containsEntry("engine", "entity-auto")
                .containsEntry("declaredTarget", "Foo")
                .containsEntry("resolvedEntrypoint", serviceId);
        // RC-003: the FULL details map is EQUAL across both facades (the typed terminal, not just the code).
        assertThat(mcpDetails).isEqualTo(cliDetails);
    }

    /** The {@code details} map of the single {@code entrypoint.unresolved_handler} diagnostic in a trace. */
    private static Map<String, Object> unresolvedHandlerDetails(EntrypointTraceResult trace) {
        Diagnostic unresolved = trace.envelope().diagnostics().stream()
                .filter(d -> d.code().equals("entrypoint.unresolved_handler"))
                .findFirst().orElseThrow(() -> new AssertionError(
                        "no entrypoint.unresolved_handler diagnostic in "
                                + trace.envelope().diagnostics().stream().map(Diagnostic::code).toList()));
        return unresolved.details();
    }
}
