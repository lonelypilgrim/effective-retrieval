package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 453 (R3): the probe share is full-stack containment, never the first project frame. */
class AllocationAttributionTest {

    private static final String PROBE = AllocationAttribution.PROBE;

    @Test
    void containmentFindsTheSiteAtAnyDepthAndNotWhenAbsent() {
        assertThat(AllocationAttribution.contains(List.of(PROBE, "McpToolGateway.call"), PROBE)).isTrue();
        assertThat(AllocationAttribution.contains(List.of("ArrayUtil.grow", "DataInput.readString",
                "DocumentStoredFieldVisitor.stringField", "StoredFields.document", "Lucene90.document", PROBE,
                "LuceneArtifactSearch.search"), PROBE)).isTrue();
        assertThat(AllocationAttribution.contains(List.of("ArrayUtil.grow", "LuceneArtifactSearch.rank"), PROBE))
                .isFalse();
        assertThat(AllocationAttribution.contains(List.of(), PROBE)).isFalse();
        assertThat(AllocationAttribution.contains(List.of("LuceneArtifactSearch.probeMatchesX"), PROBE)).isFalse();
    }

    @Test
    void anEarlierProjectFrameNeitherHidesTheProbeNorIsMistakenForIt() {
        List<String> frames = List.of("SearchArtifactsRegistration.lambda$handler$0", PROBE, "McpServerMain.serve");
        List<String> qualified = List.of("io.effective.retrieval.mcp.SearchArtifactsRegistration",
                "io.effective.retrieval.index.lucene.LuceneArtifactSearch", "io.effective.retrieval.mcp.McpServerMain");
        assertThat(AllocationAttribution.firstProjectFrame(frames, qualified))
                .isEqualTo("SearchArtifactsRegistration.lambda$handler$0");
        assertThat(AllocationAttribution.contains(frames, PROBE)).isTrue();
        assertThat(AllocationAttribution.firstProjectFrame(List.of("ArrayUtil.grow"), List.of("org.apache.lucene.util.ArrayUtil")))
                .isEqualTo("<none>");
    }
}
