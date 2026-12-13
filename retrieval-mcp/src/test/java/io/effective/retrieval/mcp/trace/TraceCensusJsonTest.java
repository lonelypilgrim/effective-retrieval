package io.effective.retrieval.mcp.trace;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T005 / guard <strong>C4</strong> — the census line's ON-DISK text, not its Java shape.
 *
 * <p><strong>Why the raw text and not a record assertion.</strong> A Java {@code null} field and an
 * omitted JSON key are the same object in memory: {@code assertThat(line.artifactCount()).isNull()}
 * passes identically whether the serialiser writes {@code "artifactCount":null} or writes nothing at
 * all. An omitted key and a recorded absence are DIFFERENT FACTS in this record's contract, so the
 * only assertion that can see the difference is one over the bytes.
 *
 * <p>A serialiser that omits null keys must FAIL this class. That is the C4 sabotage.
 */
class TraceCensusJsonTest {

    private static String json(String state, String generationId, Integer artifacts, Integer links) {
        return new TraceCensusLine(TraceCensusLine.KIND, 1725400000000L, 0,
                state, generationId, artifacts, links).toJsonLine();
    }

    @Test
    void anUnboundCensusWritesThreeExplicitNullKeys() {
        String line = json(TraceCensusLine.STATE_UNBOUND, null, null, null);
        assertThat(line)
                .contains("\"kind\":\"census\"")
                .contains("\"state\":\"unbound\"")
                .contains("\"generationId\":null")
                .contains("\"artifactCount\":null")
                .contains("\"linkCount\":null");
    }

    @Test
    void anUnavailableCensusWritesTheSameThreeExplicitNullKeys() {
        String line = json(TraceCensusLine.STATE_UNAVAILABLE, null, null, null);
        assertThat(line)
                .contains("\"state\":\"unavailable\"")
                .contains("\"generationId\":null")
                .contains("\"artifactCount\":null")
                .contains("\"linkCount\":null");
    }

    @Test
    void aBoundCensusWithAnUnsubstantiatedLinkCountWritesAnExplicitNullBesideAMeasurement() {
        // The legacy-manifest case (D6). `0` here would say "no relations existed"; the truth is
        // "we could not count them", and the two must not share a serialisation.
        String line = json(TraceCensusLine.STATE_BOUND, "generation-a", 41032, null);
        assertThat(line)
                .contains("\"artifactCount\":41032")
                .contains("\"linkCount\":null")
                .doesNotContain("\"linkCount\":0");
    }

    @Test
    void aMeasuredZeroIsWrittenAsZeroAndNotAsNull() {
        // The other direction of the same rule: bound+0 is a MEASUREMENT of an empty index, and it
        // must not be compacted away into an absence.
        String line = json(TraceCensusLine.STATE_BOUND, "generation-a", 0, 0);
        assertThat(line)
                .contains("\"artifactCount\":0")
                .contains("\"linkCount\":0")
                .doesNotContain("\"artifactCount\":null")
                .doesNotContain("\"linkCount\":null");
    }

    @Test
    void everyDeclaredKeyIsPresentInEveryStateAndNoOtherKeyIs() {
        // The key set is the contract (data-model.md) and 375's widened G10 validates against it.
        // Enumerated by reading the parsed object, never by pattern-matching the text (TQ-004).
        for (String line : new String[]{
                json(TraceCensusLine.STATE_UNBOUND, null, null, null),
                json(TraceCensusLine.STATE_UNAVAILABLE, null, null, null),
                json(TraceCensusLine.STATE_BOUND, "generation-a", 41032, null)}) {
            com.fasterxml.jackson.databind.JsonNode node;
            try {
                node = io.effective.retrieval.core.runtime.output.ResponseJson.mapper().readTree(line);
            } catch (Exception ex) {
                throw new AssertionError("the census line is not valid JSON: " + line, ex);
            }
            java.util.List<String> keys = new java.util.ArrayList<>();
            node.fieldNames().forEachRemaining(keys::add);
            assertThat(keys).containsExactlyInAnyOrder(
                    "kind", "atEpochMs", "afterSeq", "state",
                    "generationId", "artifactCount", "linkCount");
        }
    }
}
