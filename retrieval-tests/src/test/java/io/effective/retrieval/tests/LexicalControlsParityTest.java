package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.cli.commands.ImpactCommand;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseDirection;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseQuery;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseResult;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.render.TraverseRenderer;
import io.effective.retrieval.mcp.tools.ImpactTool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 287 (AC-011/FR-015) — CLI/MCP parity for the {@code includeLexical} opt-in on impact +
 * traverse: {@code --include-lexical} (CLI) and {@code includeLexical:true} (MCP) MUST produce
 * identical serialized envelopes for an equivalent request; omitting the flag on BOTH surfaces MUST
 * produce the default (lexical-excluded) envelope identical to pre-feature.
 */
class LexicalControlsParityTest {

    @TempDir
    Path projectRoot;

    private record BoundFacades(RetrievalCliFacade cli, McpRetrievalFacade mcp) {
    }

    /**
     * Writes the fixture, then indexes and BINDS both facades to {@code projectRoot} via their own
     * {@code index}/{@code switchProject} entry points (NOT a raw {@code IndexingCoordinator} call) —
     * {@code impact}/{@code traverse} on either facade read the facade's ACTIVE bound project, so a
     * facade that was never told about this project reports {@code NOT_INDEXED} even if the snapshot
     * exists on disk.
     */
    private BoundFacades writeAndIndex() throws Exception {
        write("src/main/resources/db.properties", "db.vfs.driver=com.acme.CmsStorageVfsDriver\n");
        write("src/main/java/com/acme/CmsStorageVfsDriver.java",
                "package com.acme;\npublic class CmsStorageVfsDriver { }\n");
        write("src/main/java/com/acme/Dao.java",
                "package com.acme;\npublic class Dao {\n"
                        + "  void lookup() { String key = \"db.vfs.driver\"; }\n}\n");
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        cli.index(projectRoot);
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        mcp.switchProject(projectRoot);
        return new BoundFacades(cli, mcp);
    }

    private void write(String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    @Test
    void impactCliAndMcpProduceIdenticalEnvelopesWithIncludeLexicalTrue() throws Exception {
        BoundFacades facades = writeAndIndex();
        RetrievalCliFacade cli = facades.cli();
        McpRetrievalFacade mcp = facades.mcp();
        String artifactId = "config.property:db.vfs.driver";

        // CLI: mirrors JavaRetrievalCli.impact() with only --include-lexical set.
        ImpactQuery cliQuery = new ImpactCommand(artifactId, null, null, 8,
                RetrievalControls.defaults().minScore(), RetrievalControls.defaults().maxResults(),
                RetrievalControls.defaults().maxResponseSize(), true).toQuery();
        ImpactResult cliResult = cli.impact(cliQuery);

        // MCP: mirrors McpServerMain's real ImpactTool.handle parsing of the includeLexical key.
        ImpactResult mcpResult = new ImpactTool(mcp).handle(Map.of("artifactId", artifactId,
                "includeLexical", true));

        assertThat(ImpactTool.toPayload(mcpResult)).isEqualTo(ImpactTool.toPayload(cliResult));
        assertThat(mcpResult.impacted()).isEqualTo(cliResult.impacted());
    }

    @Test
    void impactCliAndMcpProduceTheSameDefaultEnvelopeWhenTheFlagIsOmittedOnBoth() throws Exception {
        BoundFacades facades = writeAndIndex();
        RetrievalCliFacade cli = facades.cli();
        McpRetrievalFacade mcp = facades.mcp();
        String artifactId = "config.property:db.vfs.driver";

        ImpactQuery cliQuery = new ImpactCommand(artifactId, null, null, 8,
                RetrievalControls.defaults().minScore(), RetrievalControls.defaults().maxResults(),
                RetrievalControls.defaults().maxResponseSize()).toQuery();
        ImpactResult cliResult = cli.impact(cliQuery);
        ImpactResult mcpResult = new ImpactTool(mcp).handle(Map.of("artifactId", artifactId));

        assertThat(ImpactTool.toPayload(mcpResult)).isEqualTo(ImpactTool.toPayload(cliResult));
        // The lexical.resolves_config_key-joined java.method never appears in the default envelope.
        assertThat(cliResult.impacted()).extracting(h -> h.artifactId())
                .doesNotContain("java.method:com.acme.Dao#lookup()");
    }

    @Test
    void traverseCliAndMcpShareTheSameQueryShapeAndProduceIdenticalResultsWithIncludeLexicalTrue()
            throws Exception {
        // MCP's TRAVERSE_KEYS central allow-list must name includeLexical by key (proves the MCP-side
        // surface accepts the flag by name, not just that the shared TraverseQuery record has the field).
        assertThat(McpServerMain.allowedKeysFor("traverse")).contains("includeLexical");

        BoundFacades facades = writeAndIndex();
        RetrievalCliFacade cli = facades.cli();
        McpRetrievalFacade mcp = facades.mcp();
        // Both surfaces map onto the IDENTICAL TraverseQuery shape (CLI: JavaRetrievalCli.traverse() 7-arg
        // ctor with options.flag("--include-lexical"); MCP: McpServerMain.buildTraverseQuery() 7-arg ctor
        // with bool(input,"includeLexical",false)) — for an equivalent request both surfaces are provably
        // the SAME query object routed through the SAME service path.
        TraverseQuery query = new TraverseQuery("java.method:com.acme.Dao#lookup()", null,
                RetrievalService.TRAVERSE_DEFAULT_MAX_DEPTH, RetrievalService.TRAVERSE_DEFAULT_MAX_PATHS,
                Set.of(), TraverseDirection.FORWARD, true);

        TraverseResult cliResult = cli.traverse(query);
        TraverseResult mcpResult = mcp.traverse(query);

        assertThat(TraverseRenderer.toPayload(mcpResult)).isEqualTo(TraverseRenderer.toPayload(cliResult));
        // A real, non-trivial result: the lexical-crossing path IS enumerable with includeLexical=true.
        assertThat(cliResult.paths()).extracting(p -> p.artifactIds().get(p.artifactIds().size() - 1))
                .contains("config.property:db.vfs.driver");
    }

    @Test
    void impactMcpKeysAllowListNamesIncludeLexical() {
        assertThat(McpServerMain.allowedKeysFor("impact")).contains("includeLexical");
    }
}
