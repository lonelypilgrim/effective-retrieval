package io.effective.retrieval.core.runtime.recommendtests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.output.CompactJsonSizer;
import io.effective.retrieval.core.runtime.output.CostSampler;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * Feature 453 (FR-002, US2): rider 427's worst case. {@code RecommendationResponsePacker} on 400 rows of the
 * {@code everyLargerCompletePrefixIsIndependentlyProvenTooLarge} shape (700 CJK characters of path each, its
 * tier split scaled x10), at the 262,144 MCP ceiling and at 30,000. Opt-in.
 */
@EnabledIfSystemProperty(named = "er.measure.packing", matches = "true")
@Isolated("timing and JVM-wide JFR: nothing else runs in this JVM meanwhile")
class RecommendationPackingCostMeasurementTest {

    static final List<String> FILTERS = List.of(
            "io.effective.retrieval.core.runtime.recommendtests.RecommendationResponsePacker::pack",
            "io.effective.retrieval.core.runtime.output.CompactJsonSizer::measure",
            "io.effective.retrieval.core.runtime.output.ResponseJson::toJson");

    @TempDir
    Path dir;

    @Test
    void measure() throws Exception {
        List<RecommendedTest> rows = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            Tier tier = i < 150 ? Tier.CALL_EVIDENCE : i < 250 ? Tier.CLASS_NAMING : Tier.IMPACT_RADIUS;
            rows.add(RecommendationPackerFixtures.row("test:%03d".formatted(i), tier, "path-" + i + "界".repeat(700)));
        }
        RecommendTestsResult input = RecommendationPackerFixtures.source(rows);
        Map<String, Object> report = CostSampler.header("453-packing-allocation");
        List<Map<String, Object>> cases = new ArrayList<>();
        for (int limit : new int[] {262_144, 30_000}) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("rider", "427");
            r.put("shape", "400-rows");
            r.put("limit", limit);
            r.put("producerRows", rows.size());
            r.put("pageBytes", RecommendationPackerFixtures.bytes(RecommendationPayload.toPayload(input)));
            RecommendationResponsePacker packer = new RecommendationResponsePacker(limit, CompactJsonSizer::measure);
            RecommendTestsResult out = packer.pack(input);
            int kept = out.totalDistinct();
            r.put("status", out.status());
            r.put("kept", kept);
            r.put("outputBytes", RecommendationPackerFixtures.bytes(RecommendationPayload.toPayload(out)));
            assertThat(out.ok()).as("427 at " + limit + " delivered").isTrue();
            assertThat(kept).as("427 at " + limit + " kept a proper prefix").isBetween(1, rows.size() - 1);
            CostSampler.Timing timing = CostSampler.time(() -> packer.pack(input));
            r.put("warmup", timing.warmup());
            r.put("samples", timing.samples());
            r.put("wallMicros", timing.wallMicros());
            r.put("allocatedBytes", timing.allocatedBytes());
            r.put("countsPerPack", CostSampler.counts(dir, FILTERS, () -> packer.pack(input)));
            System.out.println("453-RIDER " + r);
            cases.add(r);
        }
        report.put("cases", cases);
        CostSampler.write(report, "packing-rider-cost-427.json");
    }
}
