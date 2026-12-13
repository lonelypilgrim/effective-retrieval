package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedReadModel;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedRequest;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.mcp.tools.FindUnreferencedTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 255 (US3, SC-005) — cross-surface honesty parity: the
 * {@code find_unreferenced.high_zero_incoming_fraction} caveat appears IDENTICALLY on the MCP payload and
 * the CLI JSON render — same {@code code}, same {@code severity == WARN}, same computed percentage — over
 * the same high-zero fixture. Pins that neither surface adds surface-specific logic (both inherit the
 * shared {@code FindUnreferencedTool.toPayload} diagnostics mapping).
 */
class FindUnreferencedHighZeroIncomingParityTest {

    private static final String CODE = "find_unreferenced.high_zero_incoming_fraction";
    private static final String GEN = "art-gen-1";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<Evidence> EVIDENCE =
            List.of(new Evidence("test", "Fixture.java", 1, 1, "snippet", "fixture", Confidence.EXACT));

    private static final class CannedFacade extends RetrievalCliFacade {
        private final FindUnreferencedResult canned;

        CannedFacade(FindUnreferencedResult canned) {
            super(new RetrievalService());
            this.canned = canned;
        }

        @Override
        public FindUnreferencedResult findUnreferenced(FindUnreferencedRequest request) {
            return canned;
        }
    }

    private static GraphSnapshot highZeroFixture() {
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        String caller = "java.method:com.example.Caller#run()";
        artifacts.add(artifact(caller, "java.method", "Caller"));
        for (int i = 0; i < 100; i++) {
            String id = String.format("java.class:com.example.C%04d", i);
            artifacts.add(artifact(id, "java.class", "C" + i));
            if (i >= 77) {
                links.add(link(caller, id, "calls"));
            }
        }
        return new GraphSnapshotStore().build(GEN, "graph-gen-1", artifacts, links);
    }

    private static Artifact artifact(String id, String kind, String name) {
        return new Artifact(id, kind, "root", name, name + ".qualified", name, name,
                "src/" + name + ".java", Map.of(), "test", GEN, EVIDENCE);
    }

    private static Link link(String src, String dst, String type) {
        return new Link(type + ":" + src + "->" + dst, src, dst, type, Confidence.INFERRED,
                "fixture-link", Map.of(), "test", GEN, EVIDENCE);
    }

    private static FindUnreferencedResult highZeroResult() {
        return new FindUnreferencedReadModel().find(highZeroFixture(),
                new FindUnreferencedRequest("no_incoming", null, "java.class", null, null, null, null,
                        null),
                null, List.<String>of(), "FRESH", EntrypointKindRegistry.empty());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mcpCaveat() {
        Map<String, Object> payload = FindUnreferencedTool.toPayload(highZeroResult());
        List<Map<String, Object>> diagnostics = (List<Map<String, Object>>) payload.get("diagnostics");
        return diagnostics.stream().filter(d -> CODE.equals(d.get("code"))).findFirst().orElseThrow();
    }

    private static JsonNode cliCaveat() throws Exception {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exit = JavaRetrievalCli.execute(
                new String[] {"find-unreferenced", "--mode", "no_incoming", "--kind", "java.class"},
                new CannedFacade(highZeroResult()),
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        assertThat(exit).as("stderr=%s", stderr.toString(StandardCharsets.UTF_8)).isZero();
        JsonNode root = JSON.readTree(stdout.toString(StandardCharsets.UTF_8));
        for (JsonNode d : root.get("diagnostics")) {
            if (CODE.equals(d.get("code").asText())) {
                return d;
            }
        }
        throw new AssertionError("CLI JSON did not render the high-zero caveat diagnostic");
    }

    @Test
    void mcpAndCliRenderTheCaveatIdentically() throws Exception {
        Map<String, Object> mcp = mcpCaveat();
        JsonNode cli = cliCaveat();

        // Identical code.
        assertThat(mcp.get("code")).isEqualTo(CODE);
        assertThat(cli.get("code").asText()).isEqualTo(CODE);
        // Identical severity WARN on BOTH surfaces.
        assertThat(mcp.get("severity")).isEqualTo("WARN");
        assertThat(cli.get("severity").asText()).isEqualTo("WARN");
        // Identical computed percentage + message.
        String expected = "77 of 100 eligible java.class artifacts (77.0%) have zero incoming edges; "
                + "callers may live in unindexed sources or unmodeled config/DSL; verify before "
                + "treating as dead.";
        assertThat(mcp.get("message")).isEqualTo(expected);
        assertThat(cli.get("message").asText()).isEqualTo(expected);
        assertThat(cli.get("message").asText()).isEqualTo(mcp.get("message"));
    }
}
