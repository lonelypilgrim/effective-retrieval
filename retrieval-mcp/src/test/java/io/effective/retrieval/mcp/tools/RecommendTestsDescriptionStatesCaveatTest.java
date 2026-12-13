package io.effective.retrieval.mcp.tools;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 T042 (FR-017, the 133/149 over-trust lesson) — the tool description AND the loadable schema
 * literally state the tier-honesty caveat (no synthetic EXACT; {@code same_method_as} is the JOIN not a tier;
 * absence of a test means no link, never no test) so an agent does not over-trust a small/empty test set.
 */
class RecommendTestsDescriptionStatesCaveatTest {

    @Test
    void toolDescriptionStatesTierHonesty() {
        // Feature 177 (FIX 1): the rich tier-honesty prose moved from the slim served description to MANUAL
        // (recoverable via get_tool_docs). The caveat is asserted on the lossless MANUAL.
        String desc = RecommendTestsTool.MANUAL;
        assertThat(desc).contains("EVIDENCE-KIND");
        assertThat(desc).contains("never a synthetic EXACT");
        assertThat(desc).contains("same_method_as is the JOIN");
        assertThat(desc).containsIgnoringCase("absence of a test");
        assertThat(desc).contains("NEVER that no test exists");
    }

    @Test
    void schemaResourceStatesTierHonesty() throws Exception {
        String schema = new String(Thread.currentThread().getContextClassLoader()
                .getResourceAsStream("mcp/tools/recommend_tests.schema.json").readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8);
        assertThat(schema).contains("EVIDENCE-KIND");
        assertThat(schema).contains("never a synthetic EXACT");
        assertThat(schema).contains("NEVER that no test exists");
    }
}
