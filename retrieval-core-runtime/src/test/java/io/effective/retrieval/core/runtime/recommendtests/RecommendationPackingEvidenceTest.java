package io.effective.retrieval.core.runtime.recommendtests;

import static io.effective.retrieval.core.runtime.recommendtests.RecommendationPackerFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidence;
import io.effective.retrieval.core.runtime.output.CompactJsonSizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RecommendationPackingEvidenceTest {
    @Test
    void capAndByteEvidenceMergeWholeTopSamplesAndKeepRadiusSeparate() {
        List<RecommendedTest> rows = new ArrayList<>();
        String[] confidences = {"EXACT", "INFERRED", "HEURISTIC", "INFERRED", "HEURISTIC", "INFERRED", "HEURISTIC"};
        for (int i = 0; i < 7; i++) {
            String id = String.valueOf((char) ('a' + i));
            var row = row(id, i < 3 ? Tier.CALL_EVIDENCE : i < 5 ? Tier.CLASS_NAMING : Tier.IMPACT_RADIUS,
                    "path" + i + "x".repeat(1800));
            rows.add(new RecommendedTest(id, row.testClass(), row.method(), row.selector(), row.tier(), confidences[i],
                    row.coversArtifacts(), row.sourcePath(), row.module(), row.command(), null));
        }
        var base = source(rows);
        PackingEvidence cap = PackingEvidence.builder("confidence").truncated(true).kept(7).dropped(10)
                .minKeptScore(2).maxDroppedScore(0).addDropped("z", 2).addDropped("y", 2)
                .addDropped("x", 1).addDropped("w", 1).addDropped("v", 0).build();
        var input = new RecommendTestsResult("ok", null, base.changeSet(), base.directEvidenceTests(), base.extendedTests(),
                base.coverageGaps(), base.countsByTier(), 7, Map.of("call-evidence", 6, "class-naming", 2, "impact-radius", 2),
                true, 10, true, 11, "after=g", base.caveat(), "artifact-gen", "graph-gen", cap, List.of());
        var result = new RecommendationResponsePacker(6000, CompactJsonSizer::measure).pack(input);
        int keep = result.totalDistinct(); assertThat(keep).isBetween(1, 2);
        assertThat(result.truncated()).isTrue(); assertThat(result.radiusTruncated()).isTrue();
        assertThat(result.radiusOmittedCount()).isEqualTo(11);
        assertThat(result.followupHandle()).isEqualTo("after=" + rows.get(keep - 1).testId());
        assertThat(result.omittedCount()).isEqualTo(17 - keep);
        assertThat(result.omittedByTier()).isEqualTo(Map.of("call-evidence", 9 - keep, "class-naming", 4, "impact-radius", 4));
        assertThat(result.countsByTier()).isEqualTo(Map.of("call-evidence", keep));
        assertThat(result.delivery().capOmittedCount()).isEqualTo(10);
        assertThat(result.delivery().byteOmittedCount()).isEqualTo(7 - keep);
        assertThat(result.delivery().knownCountsByTier()).isEqualTo(Map.of("call-evidence", 3, "class-naming", 2, "impact-radius", 2));
        PackingEvidence actual = result.packingEvidence();
        assertThat(actual.scoreBasis()).isEqualTo("confidence");
        assertThat(actual.kept()).isEqualTo(keep); assertThat(actual.dropped()).isEqualTo(17 - keep);
        assertThat(actual.byteTrimmed()).isEqualTo(7 - keep);
        assertThat(actual.minKeptScore()).isEqualTo(keep == 1 ? 0 : 1);
        assertThat(actual.maxDroppedScore()).isZero();
        assertThat(actual.topDropped()).containsExactly(new PackingEvidence.Dropped("c", 2), new PackingEvidence.Dropped("e", 2),
                new PackingEvidence.Dropped("g", 2), new PackingEvidence.Dropped("y", 2), new PackingEvidence.Dropped("z", 2));
        assertThat(input.packingEvidence()).isEqualTo(cap); assertThat(input.followupHandle()).isEqualTo("after=g");
        assertThat(bytes(RecommendationPayload.toPayload(result))).isLessThanOrEqualTo(6000);
    }

    @Test
    void countCapOnlyFittingBytesAndNoneBasisAreUnchanged() {
        var base = source(List.of(row("test:a", Tier.CALL_EVIDENCE, "Tests.java")));
        PackingEvidence cap = PackingEvidence.builder("none").truncated(true).kept(1).dropped(2)
                .addDropped("test:b", 1).addDropped("test:c", 1).build();
        var input = new RecommendTestsResult("ok", null, base.changeSet(), base.directEvidenceTests(), List.of(), base.coverageGaps(),
                base.countsByTier(), 1, Map.of("call-evidence", 2), true, 2, false, 0, "after=test:a", base.caveat(),
                "artifact-gen", "graph-gen", cap, List.of());
        var result = new RecommendationResponsePacker().pack(input);
        assertThat(result).isSameAs(input); assertThat(result.delivery()).isNull();
        assertThat(result.packingEvidence().scoreBasis()).isEqualTo("none");
        assertThat(result.packingEvidence().minKeptScore()).isNull(); assertThat(result.packingEvidence().maxDroppedScore()).isNull();
        assertThat(result.packingEvidence().byteTrimmed()).isZero();
    }

    @Test
    void radiusOnlyDoesNotSetOutputTruncatedButItsBytePartialLocatorTracksLastDeliveredRow() {
        List<RecommendedTest> rows = new ArrayList<>();
        for (int i = 0; i < 6; i++) rows.add(row("test:" + i, Tier.IMPACT_RADIUS, i + "x".repeat(2000)));
        var base = source(rows);
        var input = new RecommendTestsResult("ok", null, base.changeSet(), base.directEvidenceTests(), base.extendedTests(),
                base.coverageGaps(), base.countsByTier(), 6, Map.of(), false, 0, true, 7, "after=test:5",
                base.caveat(), "artifact-gen", "graph-gen");
        assertThat(new RecommendationResponsePacker().pack(input)).isSameAs(input);
        assertThat(input.truncated()).isFalse();
        var partial = new RecommendationResponsePacker(6000, CompactJsonSizer::measure).pack(input);
        assertThat(partial.ok()).isTrue(); assertThat(partial.totalDistinct()).isBetween(1, 5);
        assertThat(partial.truncated()).isTrue(); assertThat(partial.radiusOmittedCount()).isEqualTo(7);
        assertThat(partial.followupHandle()).isEqualTo("after=" + all(partial).getLast().testId());
        assertThat(partial.delivery().capOmittedCount()).isZero();
        assertThat(partial.omittedCount()).isEqualTo(6 - partial.totalDistinct());
    }
}
