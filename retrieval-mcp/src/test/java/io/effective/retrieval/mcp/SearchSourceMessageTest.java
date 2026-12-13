package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.mcp.tools.SearchSourceTool;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 398 (T012, FR-003, SC-005) — the rejection message must not advertise a key the server
 * does not accept.
 *
 * <p>Finding 1: {@code SearchSourceTool} rejects a missing {@code projectRoot} with "search_source
 * requires projectRoot (or project_root)", but feature 176 (FR-013) removed snake_case aliases
 * server-wide — {@code McpServerMain:1299} says so — and this tool's own {@code string(values, key,
 * fallback)} helper does a plain {@code values.get(key)} with no alias. A client that reads the
 * error and does exactly what it says receives the identical error a second time.
 *
 * <p>The expected string below is the POST-FIX message, so this test is red at HEAD because of the
 * alias rather than because it snapshotted whatever HEAD happened to say.
 */
class SearchSourceMessageTest {

    private static final String EXPECTED = "search_source requires projectRoot";

    @Test
    void theRejectionMessageDoesNotAdvertiseARemovedAlias() {
        assertThatThrownBy(() -> new SearchSourceTool().handle(Map.of("query", "x")))
                .isInstanceOf(IllegalArgumentException.class)
                .satisfies(ex -> {
                    assertThat(ex.getMessage())
                            .as("FR-003: feature 176 removed snake_case aliases, so naming "
                                    + "project_root sends a client round a loop that cannot succeed")
                            .doesNotContain("project_root")
                            .doesNotContain("snake_case");
                    assertThat(ex.getMessage()).isEqualTo(EXPECTED);
                });
    }

    @Test
    void theAdvertisedSpellingIsTheOneTheToolActuallyReads() {
        // The positive half: the camelCase key the message names really is accepted, so the test
        // above is not merely asserting that the message says less.
        assertThatThrownBy(() -> new SearchSourceTool().handle(Map.of("query", "x", "project_root", "/tmp")))
                .as("project_root must NOT satisfy the requirement — that is why naming it is wrong")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(EXPECTED);
    }
}
