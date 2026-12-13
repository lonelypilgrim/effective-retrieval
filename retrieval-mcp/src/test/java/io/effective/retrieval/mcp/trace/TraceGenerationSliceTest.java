package io.effective.retrieval.mcp.trace;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370 (FR-018, research D11): the generation slice rule.
 *
 * <p>A session belongs to generation G iff it has at least one entry bound to G, and its counts in
 * G use ONLY the entries bound to G. The failure this guards against is subtle and would never show
 * up as a crash: an implementation that classified a whole session from the header's
 * {@code generationIdAtStart} produces plausible numbers that silently pool the rank-4 substrate
 * across generations.
 */
class TraceGenerationSliceTest {

    private final TraceSummariser summariser = new TraceSummariser(TraceConfigResources.load());

    private TraceSummariser.GenerationBlock block(TraceSummariser.Summary summary, String generationId) {
        return summary.generations().stream()
                .filter(b -> b.generationId().equals(generationId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no block for generation " + generationId));
    }

    private Map<String, Object> value(TraceSummariser.GenerationBlock block, String name) {
        return block.counts().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().value();
    }

    @Test
    void aSessionSpanningTwoGenerationsIsJudgedIndependentlyInEach(@TempDir Path dir) throws Exception {
        // ONE session. In g1 it reached a composite tool; in g2 it chained primitives only.
        // Pooling would call the whole session "composite" and lose the g2 signal entirely.
        TraceRecordFixture.session("spanning", "g1")
                .call("search_artifacts", "g1")
                .call("assemble_related_context", "g1")
                .call("search_source", "g2")
                .call("get_code_fragment", "g2")
                .writeTo(dir);

        TraceSummariser.Summary summary = summariser.summarise(dir);

        assertThat(summary.generations().stream().map(TraceSummariser.GenerationBlock::generationId))
                .containsExactlyInAnyOrder("g1", "g2");
        assertThat(value(block(summary, "g1"), "compositeVsPrimitiveTrajectories"))
                .isEqualTo(Map.of("composite", 1, "primitive", 0));
        assertThat(value(block(summary, "g2"), "compositeVsPrimitiveTrajectories"))
                .isEqualTo(Map.of("composite", 0, "primitive", 1));
    }

    @Test
    void countsInAGenerationUseOnlyThatGenerationsEntries(@TempDir Path dir) throws Exception {
        // The hit list is in g1, the fragment in g2. Follow-through must NOT cross the boundary.
        TraceRecordFixture.session("s1", "g1")
                .call("search_artifacts", "g1")
                .call("get_code_fragment", "g2")
                .writeTo(dir);

        TraceSummariser.Summary summary = summariser.summarise(dir);

        assertThat(value(block(summary, "g1"), "hitListFollowThrough"))
                .isEqualTo(Map.of("followed", 0));
    }

    @Test
    void repeatsDoNotGroupAcrossGenerations(@TempDir Path dir) throws Exception {
        TraceRecordFixture.session("s1", "g1")
                .call("search_artifacts", TraceEntry.OUTCOME_OK, "g1", "SAME", null)
                .call("search_artifacts", TraceEntry.OUTCOME_OK, "g2", "SAME", null)
                .writeTo(dir);

        TraceSummariser.Summary summary = summariser.summarise(dir);

        assertThat(value(block(summary, "g1"), "repeatCallIncidence"))
                .isEqualTo(Map.of("events", 0, "groups", 0));
        assertThat(value(block(summary, "g2"), "repeatCallIncidence"))
                .isEqualTo(Map.of("events", 0, "groups", 0));
    }

    @Test
    void unboundEntriesFormTheirOwnSliceAndNeverMergeIntoARealGeneration(@TempDir Path dir)
            throws Exception {
        TraceRecordFixture.session("s1", null)
                .call("search_artifacts", (String) null)
                .call("search_artifacts", "g1")
                .writeTo(dir);

        TraceSummariser.Summary summary = summariser.summarise(dir);

        assertThat(summary.generations().stream().map(TraceSummariser.GenerationBlock::generationId))
                .containsExactlyInAnyOrder(TraceSummariser.UNBOUND, "g1");
        assertThat(value(block(summary, TraceSummariser.UNBOUND), "compositeVsPrimitiveTrajectories"))
                .isEqualTo(Map.of("composite", 0, "primitive", 1));
    }

    @Test
    void theHeaderGenerationDoesNotDecideAnEntrysSlice(@TempDir Path dir) throws Exception {
        // The header says g1; every ENTRY says g2. If the header decided, the g2 block would be
        // missing entirely -- which is the exact false-green D11 exists to prevent.
        TraceRecordFixture.session("s1", "g1")
                .call("search_artifacts", "g2")
                .call("get_code_fragment", "g2")
                .writeTo(dir);

        TraceSummariser.Summary summary = summariser.summarise(dir);

        assertThat(summary.generations().stream().map(TraceSummariser.GenerationBlock::generationId))
                .containsExactly("g2");
        assertThat(value(block(summary, "g2"), "hitListFollowThrough"))
                .isEqualTo(Map.of("followed", 1));
    }

    @Test
    void headerOnlySessionsInflateNoBlockAtAll(@TempDir Path dir) throws Exception {
        TraceRecordFixture.session("empty1", "g1").writeTo(dir);
        TraceRecordFixture.session("empty2", "g1").writeTo(dir);
        TraceRecordFixture.session("s1", "g1").call("search_source", "g1").writeTo(dir);

        TraceSummariser.Summary summary = summariser.summarise(dir);

        assertThat(summary.sessionsWithZeroCalls()).isEqualTo(2);
        assertThat(value(block(summary, "g1"), "compositeVsPrimitiveTrajectories"))
                .isEqualTo(Map.of("composite", 0, "primitive", 1));
        assertThat(block(summary, "g1").counts().stream()
                .filter(c -> c.name().equals("compositeVsPrimitiveTrajectories"))
                .findFirst().orElseThrow().population())
                .isEqualTo(Map.of("sessionsWithCallsInGeneration", 1));
    }

    @Test
    void multipleSessionsInMultipleGenerationsAllSliceIndependently(@TempDir Path dir) throws Exception {
        TraceRecordFixture.session("a", "g1").call("assemble_fix_context", "g1").writeTo(dir);
        TraceRecordFixture.session("b", "g1").call("search_source", "g1").writeTo(dir);
        TraceRecordFixture.session("c", "g2").call("search_source", "g2").writeTo(dir);

        TraceSummariser.Summary summary = summariser.summarise(dir);

        assertThat(value(block(summary, "g1"), "compositeVsPrimitiveTrajectories"))
                .isEqualTo(Map.of("composite", 1, "primitive", 1));
        assertThat(value(block(summary, "g2"), "compositeVsPrimitiveTrajectories"))
                .isEqualTo(Map.of("composite", 0, "primitive", 1));
        assertThat(summary.sessionsRead()).isEqualTo(3);
        assertThat(summary.entriesRead()).isEqualTo(3);
    }

    @Test
    void generationBlocksAreOrderedDeterministically(@TempDir Path dir) throws Exception {
        TraceRecordFixture.session("s1", "g2").call("search_source", "g2").writeTo(dir);
        TraceRecordFixture.session("s2", "g1").call("search_source", "g1").writeTo(dir);

        List<String> first = summariser.summarise(dir).generations().stream()
                .map(TraceSummariser.GenerationBlock::generationId).toList();
        List<String> second = summariser.summarise(dir).generations().stream()
                .map(TraceSummariser.GenerationBlock::generationId).toList();

        assertThat(first).containsExactly("g1", "g2");
        assertThat(second).isEqualTo(first);
    }
}
