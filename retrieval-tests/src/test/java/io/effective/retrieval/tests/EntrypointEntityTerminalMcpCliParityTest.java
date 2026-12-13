package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.TraceHop;
import io.effective.retrieval.mcp.AsyncIndexReleaseFixture;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 263 (T050, RC-003) — the {@code tables} segment of an entity-auto persistence-terminal trace is
 * EQUIVALENT across the MCP and CLI facades (built from the same {@link RetrievalRuntimeFactory#localDefault}
 * shared factory). Mirrors 262's {@code EntrypointServiceChainMcpCliParityTest} for full segment equivalence
 * (target ids + link types), not just a shared-factory assertion.
 */
class EntrypointEntityTerminalMcpCliParityTest {

    @TempDir
    Path projectRoot;

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private void writeFixture() throws Exception {
        write("entitydef/entitymodel.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<entitymodel>\n"
                        + "  <entity entity-name=\"Foo\">\n"
                        + "    <field name=\"fooId\" type=\"id\"/>\n"
                        + "  </entity>\n"
                        + "</entitymodel>\n");
        write("framework/services.xml",
                "<services>\n"
                        + "  <service name=\"createFoo\" engine=\"entity-auto\" "
                        + "default-entity-name=\"Foo\" invoke=\"create\"/>\n"
                        + "</services>\n");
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
                        + "          methodAttribute: invoke\n"
                        + "        persistenceTerminal:\n"
                        + "          engine: entity-auto\n"
                        + "          linkType: writes\n");
    }

    @Test
    void tablesSegmentIsEquivalentAcrossMcpAndCliFacades() throws Exception {
        writeFixture();

        RetrievalCliFacade cli =
                RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        cli.index(projectRoot);
        McpRetrievalFacade mcp =
                McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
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

        // The tables segment (target ids) is non-empty AND identical across facades.
        assertThat(cliTrace.tables().stream().map(TraceHop::artifactId).sorted().toList())
                .containsExactly("db.table:catalog=@missing;schema=@missing;table=u:FOO");
        assertThat(mcpTrace.tables().stream().map(TraceHop::artifactId).sorted().toList())
                .isEqualTo(cliTrace.tables().stream().map(TraceHop::artifactId).sorted().toList());
        // Full equivalence: the (artifactId, linkType) pairs match across facades.
        assertThat(mcpTrace.tables().stream().map(h -> h.artifactId() + "|" + h.linkType()).sorted().toList())
                .isEqualTo(cliTrace.tables().stream().map(h -> h.artifactId() + "|" + h.linkType()).sorted()
                        .toList());
    }
}
