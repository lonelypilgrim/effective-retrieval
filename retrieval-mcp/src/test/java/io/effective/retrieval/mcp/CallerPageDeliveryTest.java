package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CallerPageDeliveryTest {
    private static JsonNode call(McpToolGateway gateway, int limit, String page, String policy) throws Exception {
        return ServedReplyFixture.call(gateway, "resolve_symbol", Map.of(
                "name", "save", "callerTargets", true, "limit", limit,
                "callerPage", page, "deliveryPolicy", policy)).wire();
    }

    @Test
    void transportAndDeclarationPositionsAreIndependent(@TempDir Path root) throws Exception {
        Path directory = Files.createDirectories(root.resolve("src/main/java/p"));
        for (int i = 0; i < 21; i++) {
            String name = "Owner" + i;
            Files.writeString(directory.resolve(name + ".java"),
                    "package p; public class " + name + " { public void save() {} }");
        }
        var factory = RetrievalRuntimeFactory.localDefault();
        var service = factory.create(root);
        try {
            assertThat(service.indexProject(root).freshness()).isEqualTo("FRESH");
            var gateway = McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service), factory);
            JsonNode direct = call(gateway, 10, "first", "direct");
            assertThat(direct.path("candidates").size()).isEqualTo(10);
            assertThat(direct.path("omittedCount").asInt()).isEqualTo(11);
            assertThat(direct.path("truncated").asBoolean()).isTrue();
            String token = direct.path("nextCallerPage").asText();
            assertThat(token).startsWith("p1.10.");
            JsonNode receipt = call(gateway, 10, "first", "defer");
            // This tool is outside the MADD allowlist. A defer hint must still return the same page.
            assertThat(receipt).isEqualTo(direct);
            assertThat(receipt.has("resultHandle")).isFalse();
            JsonNode second = call(gateway, 10, token, "auto");
            assertThat(second.path("omittedCount").asInt()).isOne();
            assertThat(second.at("/candidates/0/rank").asInt()).isEqualTo(11);
            assertThat(second.path("generationId")).isEqualTo(direct.path("generationId"));
            JsonNode last = call(gateway, 10, second.path("nextCallerPage").asText(), "direct");
            assertThat(last.path("candidates").size()).isOne();
            assertThat(last.at("/candidates/0/rank").asInt()).isEqualTo(21);
            assertThat(last.path("omittedCount").asInt(-1)).isZero();
            assertThat(last.has("nextCallerPage")).isFalse();
            assertThat(last.path("truncated").asBoolean(true)).isFalse();
            assertThat(call(gateway, 10, token, "direct")).isEqualTo(second);
            var mismatched = call(gateway, 1, token, "direct");
            assertThat(mismatched.path("code").asText()).isEqualTo("caller.page_mismatch");
            assertThat(mismatched.has("candidates")).isFalse();
        } finally {
            service.release();
        }
    }
}
