package io.effective.retrieval.core.runtime.recommendtests;

import static io.effective.retrieval.core.runtime.recommendtests.RecommendationPackerFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.output.CompactJsonSizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class RecommendationFloorTest {
    @Test
    void generatedContextAndIdentityFloorsNeverExceedActualCompactedPrefixes() throws Exception {
        Random random = new Random(427);
        String[] alphabets = {"plain", "界", "😀", "\"\\\n", "\uD800"};
        RecommendationResponsePacker packer = new RecommendationResponsePacker(65536, CompactJsonSizer::measure);
        for (int sample = 0; sample < 80; sample++) {
            int size = 1 + random.nextInt(14); List<RecommendedTest> rows = new ArrayList<>();
            List<CoversEntry> covers = new ArrayList<>();
            for (int c = 0; c < 9; c++) covers.add(new CoversEntry("java.method:" + c + "界".repeat(100), Tier.CALL_EVIDENCE));
            for (int i = 0; i < size; i++) {
                String id = "test:" + i + alphabets[sample % alphabets.length].repeat(random.nextInt(20));
                var t = row(id, Tier.CALL_EVIDENCE, "shared/" + "界".repeat(80));
                rows.add(new RecommendedTest(t.testId(), t.testClass(), t.method(), t.selector(), t.tier(), t.confidence(),
                        covers, t.sourcePath(), t.module(), t.command(), null));
            }
            RecommendTestsResult input = source(rows);
            for (int keep = 1; keep <= size; keep++)
                assertThat(packer.lowerBound(input, keep)).as("sample%s prefix%s", sample, keep)
                        .isLessThanOrEqualTo(bytes(oraclePrefix(input, keep)));
        }
    }

    @Test
    void uniqueIdPruningSeparatesLinearIdentityScansFromFullCandidateMeasurements() {
        List<RecommendedTest> rows = new ArrayList<>();
        for (int i = 0; i < 5000; i++) rows.add(row("test:" + i + "界".repeat(400), Tier.CALL_EVIDENCE, "Tests.java"));
        CountingMeasurer counter = new CountingMeasurer();
        var result = new RecommendationResponsePacker(4096, counter).pack(source(rows));
        assertThat(counter.identities).isEqualTo(5000);
        assertThat(counter.contexts).isEqualTo(1);
        // At least1200 bytes per indispensable ID: <=3 positive prefixes, plus initial full and zero-row probe.
        assertThat(counter.full).isLessThanOrEqualTo(5);
        assertThat(counter.full).isGreaterThanOrEqualTo(2);
        assertThat(counter.other).isLessThanOrEqualTo(3);
        assertThat(result.delivery().materializedTests()).isEqualTo(5000);
        assertThat(bytes(RecommendationPayload.toPayload(result))).isLessThanOrEqualTo(4096);
    }

    @Test
    void giantMandatoryEnvelopeSkipsAllIdentityAndPrefixSweeps() {
        List<RecommendedTest> rows = new ArrayList<>();
        for (int i = 0; i < 5000; i++) rows.add(row("test:" + i, Tier.CALL_EVIDENCE, "Tests.java"));
        var base = source(rows);
        var input = new RecommendTestsResult(base.status(), null, base.changeSet(), base.directEvidenceTests(), base.extendedTests(),
                List.of(CoverageGap.noTestLink("java.method:" + "界".repeat(5000))), base.countsByTier(), base.totalDistinct(),
                Map.of(), false, 0, false, 0, null, base.caveat(), "artifact-gen", "graph-gen");
        CountingMeasurer counter = new CountingMeasurer();
        var result = new RecommendationResponsePacker(4096, counter).pack(input);
        assertThat(result.delivery().reason()).isEqualTo("envelope_too_large");
        assertThat(counter.full).isEqualTo(1);
        assertThat(counter.contexts).isEqualTo(1);
        assertThat(counter.identities).isZero();
        assertThat(result.delivery().coverageGapCount()).isEqualTo(1);
        assertThat(result.delivery().materializedTests()).isEqualTo(5000);
        assertThat(bytes(RecommendationPayload.toPayload(result))).isLessThanOrEqualTo(4096);
    }

    private static final class CountingMeasurer implements RecommendationResponsePacker.Measurer {
        int identities; int contexts; int full; int other;
        @Override public CompactJsonSizer.Measurement measure(Object payload, int limit) throws java.io.IOException {
            Map<?, ?> map = (Map<?, ?>) payload;
            if (map.size() == 1 && map.containsKey("testId")) identities++;
            else if (map.containsKey("directEvidenceTests")) full++;
            else if (!map.containsKey("status") && map.containsKey("coverageGaps")) contexts++;
            else other++;
            return CompactJsonSizer.measure(payload, limit);
        }
    }
}
