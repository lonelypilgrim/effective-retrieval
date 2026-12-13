package io.effective.retrieval.mcp.render;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 530 (FR-010, plan D1): the crossed links a path carries for {@code explain_related} are never served by
 * {@code traverse}. The JSON of a discovery path and of a path-mode path is byte-identical to what the same path
 * served before it carried links (literals pinned from base output).
 */
class TraverseCrossedLinksPayloadTest {

    private static final String A = "java.method:r.Caller#call()";
    private static final String B = "java.method:r.Callee#run()";

    private static Link calls() {
        return new Link(A + ":calls:" + B, A, B, "calls", Confidence.EXACT, "calls run", Map.of(), "fixture",
                "generation-1", new ArrayList<>(List.of(new Evidence("fixture", "src/Caller.java", 3, 3, "run()",
                        "calls run", Confidence.EXACT))));
    }

    private static String json(RetrievalService.TraversePath path) {
        return ResponseJson.toJson(TraverseRenderer.toPayload(new RetrievalService.TraverseResult("FRESH",
                List.of(path), false, List.of(), null, Map.of(), Map.of(), Set.of()), null));
    }

    @Test
    void aDiscoveryPathCarryingItsLinkServesTheBaseBytes() {
        RetrievalService.TraversePath carried = new RetrievalService.TraversePath(List.of(B, A), List.of("calls"), 1,
                1.0, List.of(), List.of(), null, null, List.of(calls()));

        assertThat(json(carried)).isEqualTo(DISCOVERY_AT_BASE);
    }

    @Test
    void aPathModePathCarryingItsLinkServesTheBaseBytes() {
        RetrievalService.TraversePath carried = new RetrievalService.TraversePath(List.of(B, A), List.of("calls"), 1,
                1.0, List.of("src/Callee.java:7", "src/Caller.java:3"), List.of("calls run"), null, null,
                List.of(calls()));

        assertThat(json(carried)).isEqualTo(PATH_MODE_AT_BASE);
    }

    /** Captured from base (master 2e2b68bcc) for the same path without crossed links. */
    private static final String DISCOVERY_AT_BASE = "{\"generationId\":\"traverse:FRESH\",\"data\":[{\"artifactIds\":[\""
            + B + "\",\"" + A + "\"],\"linkTypes\":[\"calls\"],\"hopCount\":1,\"totalConfidence\":1.0}],"
            + "\"summary\":\"1 path(s) found; complete.\",\"truncated\":false,\"freshness\":\"FRESH\","
            + "\"responseSizeBytes\":277}";
    private static final String PATH_MODE_AT_BASE = "{\"generationId\":\"traverse:FRESH\",\"data\":[{\"artifactIds\":[\""
            + B + "\",\"" + A + "\"],\"linkTypes\":[\"calls\"],\"hopCount\":1,\"totalConfidence\":1.0,\"hops\":[{"
            + "\"artifactId\":\"" + B + "\",\"sourceLocation\":\"src/Callee.java:7\"},{\"artifactId\":\"" + A + "\","
            + "\"sourceLocation\":\"src/Caller.java:3\",\"linkType\":\"calls\",\"linkReason\":\"calls run\"}]}],"
            + "\"summary\":\"1 path(s) found; complete.\",\"truncated\":false,\"freshness\":\"FRESH\","
            + "\"responseSizeBytes\":493}";
}
