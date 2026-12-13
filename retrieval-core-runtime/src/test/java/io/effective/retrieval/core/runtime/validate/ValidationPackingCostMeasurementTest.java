package io.effective.retrieval.core.runtime.validate;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.output.CompactJsonSizer;
import io.effective.retrieval.core.runtime.output.CostSampler;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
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
 * Feature 453 (FR-002, US2): rider 425's worst case (451 since feature 493). {@code ValidationResponsePacker} on 451 findings (3
 * BREAKING, the rest REVIEW) from {@code ValidationResponsePackerTest.row(i, 500, ...)}, at the 262,144 MCP
 * ceiling and at 65,536. The rider's "separately allocated equal values" and "redundant full-length attempt"
 * show only through the allocated bytes and the {@code CompactJsonSizer.measure} attempt count. Opt-in.
 */
@EnabledIfSystemProperty(named = "er.measure.packing", matches = "true")
@Isolated("timing and JVM-wide JFR: nothing else runs in this JVM meanwhile")
class ValidationPackingCostMeasurementTest {

    static final List<String> FILTERS = List.of(
            "io.effective.retrieval.core.runtime.validate.ValidationResponsePacker::pack",
            "io.effective.retrieval.core.runtime.output.CompactJsonSizer::measure",
            "io.effective.retrieval.core.runtime.output.ResponseJson::toJson");

    @TempDir
    Path dir;

    @Test
    void measure() throws Exception {
        List<Finding> rows = new ArrayList<>();
        for (int i = 0; i < 451; i++) {
            rows.add(ValidationResponsePackerTest.row(i, 500, i < 3 ? Severity.BREAKING : Severity.REVIEW));
        }
        ValidationResult input = ValidationResponsePackerTest.result(rows, 0, ValidationResponsePackerTest.SUBJECT,
                List.of(), "note");
        Map<String, Object> report = CostSampler.header("453-packing-allocation");
        List<Map<String, Object>> cases = new ArrayList<>();
        for (int limit : new int[] {262_144, 65_536}) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("rider", "425");
            r.put("shape", "451-findings");
            r.put("limit", limit);
            r.put("producerRows", rows.size());
            r.put("pageBytes", bytes(input));
            ValidationResult out = ValidationResponsePackerTest.pack(input, limit);
            int kept = out.findings() == null ? 0 : out.findings().size();
            r.put("status", out.status());
            r.put("kept", kept);
            r.put("outputBytes", bytes(out));
            assertThat(out.status()).as("425 at " + limit + " delivered").isEqualTo("ok");
            assertThat(kept).as("425 at " + limit + " kept a proper prefix").isBetween(1, rows.size() - 1);
            ValidationResponsePacker packer = new ValidationResponsePacker(limit, CompactJsonSizer::measure);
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
        CostSampler.write(report, "packing-rider-cost-425.json");
    }

    private static int bytes(ValidationResult value) {
        return ResponseJson.toJson(ValidationPayload.toPayload(value)).getBytes(StandardCharsets.UTF_8).length;
    }
}
