package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 394 — the recovered page as the caller receives it.
 *
 * <p>{@link HintShedRecoveryTest} asserts on the served object; this asserts on the bytes that leave
 * the process, through the same MADD tool seam feature 387 used. The distinction is not ceremonial:
 * {@code refinementHints} is removed from an object, and "removed" and "serialized as absent" are
 * different claims — an empty list left behind would satisfy the first and not the second.
 */
class HintShedWireTest {

    private static final String SHED_CODE = "retrieval.refinement_hints_shed";

    @Test
    @DisplayName("the recovered page on the wire: rows present, refinementHints absent, the shed disclosed, bytes within the bound")
    void theRecoveredPageOnTheWire() throws Exception {
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        seam.register("probe_shed", 65_536, in -> RowCarryingPages.search(5, 40, "h".repeat(70_000)));

        String text = seam.callText("probe_shed", Map.of());

        assertThat(text).as("the rows are on the wire").contains("\"data\":");
        assertThat(text).as("the shed key is gone, not emptied").doesNotContain("\"refinementHints\"");
        assertThat(text).as("and the caller is told why").contains(SHED_CODE);
        assertThat(text).contains("\"truncated\":true");
        assertThat(text).contains("\"response_too_large\"");
        assertThat(text.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(65_536);
    }

    @Test
    @DisplayName("the tight-fit recovered page is within the bound ON THE WIRE, disclosure included")
    void theTightFitRecoveredPageIsWithinTheBoundOnTheWire() throws Exception {
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        seam.register("probe_shed_tight", 65_536, in -> RowCarryingPages.search(100, 800, "h".repeat(64_500)));

        String text = seam.callText("probe_shed_tight", Map.of());

        assertThat(text).contains(SHED_CODE);
        assertThat(text).doesNotContain("\"refinementHints\"");
        assertThat(text.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(65_536);
    }

    @Test
    @DisplayName("a page the shed does not touch carries no shed code on the wire")
    void anUntouchedPageCarriesNoShedCodeOnTheWire() throws Exception {
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        seam.register("probe_untouched", 65_536, in -> RowCarryingPages.search(100, 800, "x".repeat(64)));

        String text = seam.callText("probe_untouched", Map.of());

        assertThat(text).contains("\"refinementHints\"");
        assertThat(text).doesNotContain(SHED_CODE);
    }
}
