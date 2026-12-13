package io.effective.retrieval.core.runtime.structure;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.structure.Direction;
import io.effective.retrieval.core.api.model.structure.RelationshipSummary;
import io.effective.retrieval.core.api.model.structure.StructureRelationship;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 230 (US2) — the pure {@link RelationshipSummaryBuilder}: exact total over the full set + exact byKind
 * counts ordered count-DESC then kind-ASC (T016), full counts even when the set exceeds the per-direction emit
 * caps (T016), empty sentinel (T017), determinism (T020). Exact assertions only.
 */
class RelationshipSummaryBuilderTest {

    private static StructureRelationship rel(Direction dir, String type, String neighborId) {
        return new StructureRelationship(dir, type, neighborId, "java.class", "n", Confidence.EXACT, "r", null);
    }

    @Test
    void totalAndByKindExactWithCountDescThenKindAscOrder() {
        // kinds: calls(3), uses(2), writes(2). Order: calls (3), then uses/writes tie → kind ASC (uses,writes).
        List<StructureRelationship> rels = List.of(
                rel(Direction.OUTGOING, "calls", "a:1"),
                rel(Direction.OUTGOING, "calls", "a:2"),
                rel(Direction.INCOMING, "calls", "a:3"),
                rel(Direction.OUTGOING, "uses", "a:4"),
                rel(Direction.OUTGOING, "uses", "a:5"),
                rel(Direction.OUTGOING, "writes", "a:6"),
                rel(Direction.INCOMING, "writes", "a:7"));

        RelationshipSummary summary = RelationshipSummaryBuilder.build(rels);

        assertThat(summary.total()).isEqualTo(7);
        assertThat(summary.byKind()).containsExactly(
                new RelationshipSummary.KindCount("calls", 3),
                new RelationshipSummary.KindCount("uses", 2),
                new RelationshipSummary.KindCount("writes", 2));
        // INVARIANT: total == sum(byKind.count).
        int sum = summary.byKind().stream().mapToInt(RelationshipSummary.KindCount::count).sum();
        assertThat(sum).isEqualTo(summary.total());
    }

    @Test
    void fullSetCountsHoldEvenWhenItExceedsTypicalPerDirectionCaps() {
        // 120 relationships of one kind — larger than the default 50/50 per-direction emit caps the SERVICE
        // applies. The builder counts the FULL set it is handed (the service hands it the pre-cap collector).
        List<StructureRelationship> rels = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            rels.add(rel(Direction.OUTGOING, "calls", "a:" + i));
        }

        RelationshipSummary summary = RelationshipSummaryBuilder.build(rels);

        assertThat(summary.total()).isEqualTo(120);
        assertThat(summary.byKind()).containsExactly(new RelationshipSummary.KindCount("calls", 120));
    }

    @Test
    void emptyOrNullInputReturnsNullSentinelSoBlockIsOmitted() {
        assertThat(RelationshipSummaryBuilder.build(List.of())).isNull();
        assertThat(RelationshipSummaryBuilder.build(null)).isNull();
    }

    @Test
    void sameInputTwiceYieldsEqualSummary() {
        List<StructureRelationship> rels = List.of(
                rel(Direction.OUTGOING, "uses", "a:1"),
                rel(Direction.INCOMING, "calls", "a:2"),
                rel(Direction.OUTGOING, "calls", "a:3"));

        assertThat(RelationshipSummaryBuilder.build(rels))
                .isEqualTo(RelationshipSummaryBuilder.build(rels));
    }
}
