package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.ImpactTool;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 411 (FR-014, SC via US1 scenario 5): {@code er impact --format json} and MCP {@code impact}
 * return the same rolled-up rows, attributions and diagnostics over one real index.
 */
class ImpactMemberRollupCliParityTest {
    private static final String T = "java.class:p.T";
    private static final String A = "java.method:p.T#a()";
    private static final String CTOR = "java.constructor:p.T#<init>()";
    private static final String C1 = "java.method:p.C1#use()";
    private static final String C2 = "java.method:p.C2#make()";
    private static final String S = "java.class:p.S";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path projectRoot;

    @Test
    void cliJsonIsByteIdenticalToTheMcpPayload() throws Exception {
        RetrievalService service = indexed();
        RetrievalCliFacade cli = new RetrievalCliFacade(service);
        ImpactResult mcpResult = new ImpactTool(new McpRetrievalFacade(service))
                .handle(Map.of("artifactId", T, "maxDepth", 1));
        String mcpBytes = ResponseJson.toJson(ImpactTool.toPayload(mcpResult, cli.edgeTypeRegistry()));

        CliTestFixture.Invocation inv = CliTestFixture.run(cli, "impact", T, "--max-depth", "1", "--format", "json");

        assertThat(inv.exitCode()).isZero();
        assertThat(inv.stdout().stripTrailing()).isEqualTo(mcpBytes);
        JsonNode payload = MAPPER.readTree(mcpBytes);
        List<String> rows = new ArrayList<>();
        payload.path("impacted").forEach(row -> rows.add(row.path("id").asText() + " via "
                + (row.has("viaMember") ? row.path("viaMember").asText() : "-")));
        assertThat(rows).containsExactly(S + " via -", C1 + " via " + A, C2 + " via " + CTOR);
        List<String> codes = new ArrayList<>();
        payload.path("diagnostics").forEach(d -> codes.add(d.path("code").asText()));
        assertThat(codes).containsExactly("impact.member_rollup");
    }

    @Test
    void cliTextNamesTheMemberUnderItsRow() {
        CliTestFixture.Invocation inv = CliTestFixture.run(new RetrievalCliFacade(indexed()),
                "impact", T, "--max-depth", "1", "--format", "markdown");

        // The CLI's text formats are the shared ImpactRenderer, so the member line matches MCP markdown.
        assertThat(inv.exitCode()).isZero();
        assertThat(inv.stdout()).contains(C1 + " (d=1)\n- kind: java.method\n- name: use\n- via: [calls]\n"
                + "- via member: " + A + "\n");
        assertThat(inv.stdout()).containsOnlyOnce("- via member: " + A + "\n");
        assertThat(inv.stdout()).contains("- via member: " + CTOR + "\n");
        assertThat(inv.stdout()).contains("- impact.member_rollup: " + T
                + " impact includes its 2 declared members (2 of them credited with a row).\n");
    }

    private RetrievalService indexed() {
        List<Artifact> artifacts = List.of(artifact(T, "java.class", "T"), artifact(A, "java.method", "a"),
                artifact(CTOR, "java.constructor", "T"), artifact(S, "java.class", "S"),
                artifact(C1, "java.method", "use"), artifact(C2, "java.method", "make"));
        List<Link> links = List.of(link(T, A, "declares"), link(T, CTOR, "declares"), link(C1, A, "calls"),
                link(C2, CTOR, "calls"), link(S, T, "extends"));
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("generation-1",
                artifacts.size(), Map.of(), List.of(), List.of(), "2026-11-09T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private static Artifact artifact(String id, String kind, String name) {
        String file = "src/" + id.substring(id.indexOf(':') + 1).split("#")[0].replace('.', '/') + ".java";
        Evidence evidence = new Evidence("rollup-fixture", file, 1, 9, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "p", name, id.substring(id.indexOf(':') + 1), "summary " + name,
                "search " + name, file + ":L1-L9", Map.of(), "rollup-fixture", "generation-1", List.of(evidence));
    }

    private static Link link(String sourceId, String targetId, String type) {
        Evidence evidence = new Evidence("rollup-fixture", "src/link.java", 1, 1, type, "fixture", Confidence.EXACT);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "fixture", Map.of(), "rollup-fixture", "generation-1", List.of(evidence));
    }
}
