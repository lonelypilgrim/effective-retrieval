package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedReadModel;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedRequest;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 255 (US3 #1, FR-011, SC-005) — the {@code find_unreferenced.high_zero_incoming_fraction} caveat
 * renders on the MCP payload surface via the existing {@code diagnosticsPayload} (NO change to
 * {@code FindUnreferencedTool}). Asserts the entry's exact {@code code}, {@code severity == WARN}
 * (explicit — closes the FR-011 false-green), {@code message}, and {@code recommendedAction}.
 */
class FindUnreferencedHighZeroIncomingPayloadTest {

    private static final String CODE = "find_unreferenced.high_zero_incoming_fraction";
    private static final String GEN = "art-gen-1";
    private static final List<Evidence> EVIDENCE =
            List.of(new Evidence("test", "Fixture.java", 1, 1, "snippet", "fixture", Confidence.EXACT));

    /** 100 java.class artifacts, 77 zero-incoming, the rest linked by one caller. */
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

    @Test
    @SuppressWarnings("unchecked")
    void mcpPayloadCarriesTheCaveatWithExactCodeSeverityMessageAndAction() {
        Map<String, Object> payload = FindUnreferencedTool.toPayload(highZeroResult());

        List<Map<String, Object>> diagnostics = (List<Map<String, Object>>) payload.get("diagnostics");
        assertThat(diagnostics)
                .filteredOn(d -> CODE.equals(d.get("code")))
                .singleElement()
                .satisfies(d -> {
                    assertThat(d.get("severity")).isEqualTo("WARN");
                    assertThat(d.get("message")).isEqualTo("77 of 100 eligible java.class artifacts "
                            + "(77.0%) have zero incoming edges; callers may live in unindexed sources "
                            + "or unmodeled config/DSL; verify before treating as dead.");
                    assertThat(d.get("recommendedAction")).isEqualTo("Verify a sample of these "
                            + "artifacts are truly unreferenced (callers may be in "
                            + "unindexed/config-wired sources) before treating them as dead code.");
                });
    }
}
