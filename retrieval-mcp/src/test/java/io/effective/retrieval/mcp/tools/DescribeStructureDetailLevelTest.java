package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.DetailLevel;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 230 (US2 / T019) — the transport-only {@code detailLevel} parse on describe_artifact_structure:
 * standard/full/absent→standard/summary→standard, and an unknown non-blank value → IllegalArgumentException
 * with the SHARED {@link DetailLevel#parse} message (FR-020, US2 AC5).
 */
class DescribeStructureDetailLevelTest {

    private static Map<String, Object> input(String detailLevel) {
        Map<String, Object> m = new HashMap<>();
        if (detailLevel != null) {
            m.put("detailLevel", detailLevel);
        }
        return m;
    }

    @Test
    void standardFullAbsentAndSummaryParseToTheExpectedLevels() {
        assertThat(DescribeArtifactStructureTool.detailLevelOf(input("standard"))).isEqualTo(DetailLevel.STANDARD);
        assertThat(DescribeArtifactStructureTool.detailLevelOf(input("full"))).isEqualTo(DetailLevel.FULL);
        assertThat(DescribeArtifactStructureTool.detailLevelOf(input(null))).isEqualTo(DetailLevel.STANDARD);
        assertThat(DescribeArtifactStructureTool.detailLevelOf(input("  "))).isEqualTo(DetailLevel.STANDARD);
        // summary parses successfully; for describe it is TREATED AS standard by the payload selector (full=false).
        assertThat(DescribeArtifactStructureTool.detailLevelOf(input("summary"))).isEqualTo(DetailLevel.SUMMARY);
    }

    @Test
    void unknownDetailLevelIsRejectedWithTheSharedMessage() {
        assertThatThrownBy(() -> DescribeArtifactStructureTool.detailLevelOf(input("verbose")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("detailLevel must be 'summary', 'standard', or 'full' (was: 'verbose')");
    }
}
