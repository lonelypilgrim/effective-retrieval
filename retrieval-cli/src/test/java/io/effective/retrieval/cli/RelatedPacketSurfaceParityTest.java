package io.effective.retrieval.cli;

import static io.effective.retrieval.mcp.RelatedGenerationFixture.ID;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.mcp.RelatedGenerationFixture;
import io.effective.retrieval.mcp.RelatedGenerationFixture.Detail;
import io.effective.retrieval.mcp.RelatedGenerationFixture.State;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Feature 498 T014 (spec R5, "one serializer on both surfaces"): the MCP {@code assemble_related_context} bytes equal
 * {@code er related-context --format json} bytes for an understand, a modify and an empty packet, and on both the
 * 498 economy holds — no {@code rankFeature.value}, and no null, empty-list or empty-map value anywhere on an indexed
 * packet (its {@code generationId} is known, so even the one always-present key is non-null). Placed in
 * retrieval-cli beside feature 433's transport parity test, whose real-gateway fixture it reuses.
 */
class RelatedPacketSurfaceParityTest {
    @TempDir Path root;

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "understand, how does OrderService work, understand, true",
            "modify, safely change OrderService, modify, true",
            "empty, zzqx qqvv, understand, false"})
    void mcpAndCliServeTheSameBytesAndNeitherCarriesAnEmptyValue(String label, String prompt, String intent,
            boolean seeded) throws Exception {
        try (var fixture = new RelatedGenerationFixture(root, State.INDEXED, Detail.SPARSE)) {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("prompt", prompt);
            args.put("intent", intent);
            List<String> cliArgs = new ArrayList<>(List.of("related-context", prompt, "--intent", intent,
                    "--format", "json"));
            if (seeded) {
                args.put("seedArtifactIds", List.of(ID));
                cliArgs.addAll(List.of("--seeds", ID));
            }
            String mcp = fixture.call(args);
            var cli = CliTestFixture.run(new RetrievalCliFacade(fixture.service()), cliArgs.toArray(String[]::new));
            assertThat(cli.exitCode()).as(cli.stderr()).isZero();
            assertThat(cli.stderr()).isEmpty();
            assertThat(cli.stdout().getBytes(StandardCharsets.UTF_8))
                    .as("%s: CLI bytes are the MCP bytes plus the line terminator", label)
                    .isEqualTo((mcp + "\n").getBytes(StandardCharsets.UTF_8));

            assertThat(mcp).as("%s: the interpreted intent is the requested one", label)
                    .contains("\"interpretedIntent\":\"" + intent + "\"");
            assertThat(mcp.contains("\"rankedResources\"")).as("%s: rows iff seeded", label).isEqualTo(seeded);
            assertThat(mcp).as("%s: no rankFeature.value", label).doesNotContain("\"value\":");
            assertThat(mcp).as("%s: no explicit null", label).doesNotContain(":null");
            assertThat(mcp).as("%s: no empty list", label).doesNotContain(":[]");
            assertThat(mcp).as("%s: no empty map", label).doesNotContain(":{}");
            assertThat(mcp).as("%s: no empty string", label).doesNotContain(":\"\"");
        }
    }
}
