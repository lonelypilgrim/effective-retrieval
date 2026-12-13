package io.effective.retrieval.mcp.madd;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 187 (179-FU) FR-013/SC-005 — the wording sweep: no production resource or Javadoc retains an
 * "auto-OFF" / "gated by FR-040" / "gate is OFF" / "resolves to DIRECT" / "autoDefaultEnabled = false"
 * claim. Asserts the 4 {@code deliveryPolicy}-bearing schemas (on the classpath) carry the auto-ON
 * wording, and source-greps the 2 Javadoc-bearing Java files for the stale phrases (C2: broadened to
 * catch the {@code DeliveryPolicy.java} FR-039 gate-OFF phrasing too).
 */
class MaddAutoOnWordingSweepTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final List<String> STALE_PHRASES = List.of(
            "gated by FR-040", "gated by FR-039", "auto-as-default is gated", "ships OFF",
            "auto-OFF", "while the gate is OFF", "resolves to DIRECT", "resolves to {@link #DIRECT}",
            "autoDefaultEnabled = false", "autoDefaultEnabled=false", "byte-for-byte non-disruptive");

    private static final List<String> DELIVERY_POLICY_SCHEMAS =
            List.of("impact", "search_artifacts", "search_source", "assemble_fix_context");

    @Test
    void deliveryPolicyDescriptionsCarryAutoOnWordingNotGating() throws Exception {
        for (String tool : DELIVERY_POLICY_SCHEMAS) {
            String resource = "/mcp/tools/" + tool + ".schema.json";
            try (InputStream in = getClass().getResourceAsStream(resource)) {
                assertThat(in).as("%s resource present", resource).isNotNull();
                JsonNode schema = JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                String desc = schema.path("inputSchema").path("properties")
                        .path("deliveryPolicy").path("description").asText();
                assertThat(desc).as("%s deliveryPolicy description present", tool).isNotBlank();
                for (String stale : STALE_PHRASES) {
                    assertThat(desc).as("%s deliveryPolicy retains no stale phrase '%s'", tool, stale)
                            .doesNotContain(stale);
                }
                assertThat(desc).as("%s deliveryPolicy states auto is default", tool)
                        .contains("auto is the default delivery policy");
            }
        }
    }

    @Test
    void javadocBearingSourceFilesCarryNoStaleGatingClaim() throws Exception {
        for (String file : List.of("MaddConfig.java", "DeliveryPolicy.java")) {
            Path source = locateSource(file);
            String text = Files.readString(source);
            for (String stale : STALE_PHRASES) {
                assertThat(text).as("%s retains no stale phrase '%s'", file, stale).doesNotContain(stale);
            }
        }
    }

    /** Resolve the MADD source file by walking up from the working dir to the module root. */
    private Path locateSource(String fileName) {
        Path rel = Path.of("src", "main", "java", "io", "effective", "retrieval", "mcp", "madd", fileName);
        Path dir = Path.of("").toAbsolutePath();
        for (int i = 0; i < 6 && dir != null; i++) {
            Path candidate = dir.resolve("retrieval-mcp").resolve(rel);
            if (Files.exists(candidate)) {
                return candidate;
            }
            Path direct = dir.resolve(rel);
            if (Files.exists(direct)) {
                return direct;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("Could not locate source file " + fileName
                + " from working dir " + Path.of("").toAbsolutePath());
    }
}
