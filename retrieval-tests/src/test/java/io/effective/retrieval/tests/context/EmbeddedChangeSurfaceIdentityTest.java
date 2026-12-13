package io.effective.retrieval.tests.context;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedIntent;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.AssembleFixContextTool;
import io.effective.retrieval.tests.eval.ScorecardFixtureLoader;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 498 T012 (spec "the embedded change surface", research R3): the rank-1 {@code changeSurface} of a
 * method+modify packet is serialized through {@code ResponseJson.compact} (CompactValueSerializer), so it is the
 * {@code assemble_fix_context} payload for the same method in the same generation, byte for byte, when the tool
 * runs under the embed's controls — {@code intent=modify-behavior}, no token budget. (Direct delivery is a gateway
 * concern; both sides here are the tool's payload before MADD.) The tool's DEFAULT intent, {@code NEUTRAL}, orders
 * {@code tierMembership} differently: that is the negative control, so the identity cannot hold by accident.
 *
 * <p>Lives in retrieval-tests, not retrieval-mcp as tasks.md first placed it: the real seeded-method corpus
 * ({@link ScorecardFixtureLoader}) is here, and the tool comes over through the mcp test classpath.
 */
class EmbeddedChangeSurfaceIdentityTest {

    private static JsonNode tree(String json) {
        try {
            return ResponseJson.mapper().readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String bytes(JsonNode node) {
        try {
            return ResponseJson.mapper().writeValueAsString(node);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void rankOnesChangeSurfaceIsTheModifyBehaviorFixContextPayloadAndNeutralIsNot(@TempDir Path tmp) {
        ScorecardFixtureLoader.Loaded loaded = ScorecardFixtureLoader.loadInto(tmp);
        String method = loaded.constants().fooLoadFoo();
        JsonNode packet = tree(ResponseJson.toJson(loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder("safely change loadFoo")
                        .intent(RelatedIntent.MODIFY)
                        .seedArtifactIds(List.of(method))
                        .maxResponseSize(131072).build())));
        JsonNode rankOne = packet.path("rankedResources").path(0);
        assertThat(rankOne.path("artifactId").asText()).as("rank 1 is the seeded method").isEqualTo(method);
        assertThat(rankOne.has("changeSurface")).as("a method under modify carries one").isTrue();
        String embedded = bytes(rankOne.get("changeSurface"));

        AssembleFixContextTool tool = new AssembleFixContextTool(new McpRetrievalFacade(loaded.service()));
        String modify = bytes(tree(ResponseJson.toJson(tool.handle(Map.of("artifactId", method,
                "intent", "modify-behavior")))));
        String neutral = bytes(tree(ResponseJson.toJson(tool.handle(Map.of("artifactId", method)))));

        assertThat(embedded).as("embedded == standalone under the embed's controls").isEqualTo(modify);
        assertThat(neutral).as("negative control: the default NEUTRAL intent is a different payload")
                .isNotEqualTo(modify);
        assertThat(bytes(tree(neutral).findPath("tierMembership")))
                .as("and it differs where research R3 says it does: tierMembership order")
                .isNotEqualTo(bytes(tree(modify).findPath("tierMembership")));
        // presence, so the comparison above is not two MissingNodes
        assertThat(tree(modify).findPath("tierMembership").isMissingNode()).isFalse();
    }
}
