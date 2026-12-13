package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 498 US1 (FR-001, ROADMAP #304) — a rank feature carries ONE number. Before 498 every entry was
 * {@code {feature, value, contribution}} with {@code value} a copy of {@code contribution} at the only
 * construction site, so the wire paid for each number twice.
 */
class RankFeatureWireTest {

    @Test
    void anEntryIsExactlyFeatureAndContributionInThatOrder() {
        Map<String, Object> wire = PacketWire.tree(new RankFeature("seedMatch", 3500L));
        assertThat(List.copyOf(wire.keySet())).containsExactly("feature", "contribution");
        assertThat(wire).containsEntry("feature", "seedMatch").containsEntry("contribution", 3500);
    }

    @Test
    void aZeroContributionIsKeptNotOmitted() {
        // NON_EMPTY never drops a primitive 0: a zero-weight feature is information, not absence.
        Map<String, Object> wire = PacketWire.tree(new RankFeature("lexical", 0L));
        assertThat(wire).containsEntry("contribution", 0);
    }

    @Test
    void aResourceWithRankExplanationOffCarriesNoRankEvidenceKey() {
        RankedResource off = new RankedResource(1, "a:b", "java.method", "b", "a.b", "m", "p", 9000,
                "primary", null, List.of("why"), null, List.of(), List.of(), null);
        assertThat(PacketWire.tree(off)).doesNotContainKey("rankEvidence");
    }

    @Test
    void aResourceWithRankExplanationOnKeepsTheScorersOrderAndNumbers() {
        RankedResource on = new RankedResource(1, "a:b", "java.method", "b", "a.b", "m", "p", 3600,
                "primary", null, List.of("why"),
                List.of(new RankFeature("seedMatch", 3500L), new RankFeature("lexical", 100L)),
                List.of(), List.of(), null);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> ev = (List<Map<String, Object>>) PacketWire.tree(on).get("rankEvidence");
        assertThat(ev).extracting(m -> m.get("feature")).containsExactly("seedMatch", "lexical");
        assertThat(ev).extracting(m -> m.get("contribution")).containsExactly(3500, 100);
        assertThat(ev).allSatisfy(m -> assertThat(m).doesNotContainKey("value"));
    }
}
