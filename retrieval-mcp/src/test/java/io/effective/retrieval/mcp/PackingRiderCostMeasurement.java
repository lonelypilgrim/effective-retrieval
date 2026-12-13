package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.output.CostSampler;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * Feature 453 (FR-002, US2): the absolute worst-case cost of the two MCP bounders, 423's
 * {@code FactResponseBounder} (check_facts, at most 50 rows) and 426's {@code UnreferencedResponseBounder}
 * (find_unreferenced, at most 200 rows). Both run an exhaustive descending prefix search, so the worst case is
 * the one where nearly every prefix is rejected: "floor" pads each row to about 0.6x the bound so only one row
 * fits; "half" pads the page to about 2x the bound. Inputs come from each rider's own test builder. Opt-in.
 */
@EnabledIfSystemProperty(named = "er.measure.packing", matches = "true")
@Isolated("timing and JVM-wide JFR: nothing else runs in this JVM meanwhile")
class PackingRiderCostMeasurement {

    static final int BOUND = 262_144;
    static final List<String> FILTERS = List.of(
            "io.effective.retrieval.core.runtime.output.ResponseJson::toJson",
            "io.effective.retrieval.core.runtime.output.ResponseJson::compact",
            "io.effective.retrieval.core.runtime.output.CompactJsonSizer::measure",
            "io.effective.retrieval.mcp.McpResponseSizer::estimate");

    @TempDir
    Path dir;

    @Test
    void measure() throws Exception {
        Map<String, Object> report = CostSampler.header("453-packing-allocation");
        List<Map<String, Object>> cases = new ArrayList<>();
        IntFunction<Map<String, Object>> facts = p -> FactResponseBounderTest.page(50, p);
        IntFunction<Map<String, Object>> unreferenced = p -> UnreferencedResponseBounderTest.page(200, 0, p);
        cases.add(measure("423", "half", "check_facts", BOUND, 50, facts, 2L * BOUND));
        cases.add(measure("423", "floor", "check_facts", BOUND, 50, facts, (long) (50 * 0.6 * BOUND)));
        cases.add(measure("426", "half", "find_unreferenced", BOUND, 200, unreferenced, 2L * BOUND));
        cases.add(measure("426", "floor", "find_unreferenced", BOUND, 200, unreferenced, (long) (200 * 0.6 * BOUND)));
        cases.add(measure("426", "twoHundredRows-4096", "find_unreferenced", 4096, 200,
                p -> UnreferencedResponseBounderTest.page(200, 0, 25), -1));
        report.put("cases", cases);
        CostSampler.write(report, "packing-rider-cost-mcp.json");
    }

    private Map<String, Object> measure(String rider, String shape, String tool, int limit, int rows,
            IntFunction<Map<String, Object>> builder, long targetBytes) throws Exception {
        int padding = targetBytes < 0 ? 25 : padding(builder, targetBytes);
        Map<String, Object> page = builder.apply(padding);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("rider", rider);
        r.put("shape", shape);
        r.put("limit", limit);
        r.put("producerRows", rows);
        r.put("padding", padding);
        r.put("pageBytes", bytes(ResponseJson.toJson(page)));
        var descriptor = MaddSeamTestSupport.descriptor(tool, limit);
        Object result = new McpResponseTruncator().enforce(descriptor, page);
        JsonNode out = new ObjectMapper().readTree(ResponseJson.toJson(result));
        String status = out.path("status").asText(null);
        int kept = out.path("results").size();
        r.put("status", status == null ? "delivered" : status);
        r.put("kept", kept);
        r.put("outputBytes", bytes(ResponseJson.toJson(result)));
        // 423 delivers a page with no status field; 426 delivers status ok (spec FR-002).
        assertThat(rider.equals("423") ? status == null : "ok".equals(status))
                .as(rider + " " + shape + " delivered, not refused: " + status).isTrue();
        assertThat(kept).as(rider + " " + shape + " kept a proper prefix").isBetween(1, rows - 1);
        CostSampler.Timing timing = CostSampler.time(() -> new McpResponseTruncator().enforce(descriptor, page));
        r.put("warmup", timing.warmup());
        r.put("samples", timing.samples());
        r.put("wallMicros", timing.wallMicros());
        r.put("allocatedBytes", timing.allocatedBytes());
        r.put("countsPerPack", CostSampler.counts(dir, FILTERS, () -> new McpResponseTruncator().enforce(descriptor, page)));
        if (rider.equals("423")) {
            // The rider asks for compact traversal separately from output serialization.
            r.put("compactPageMicros", CostSampler.time(() -> ResponseJson.compact(page)).wallMicros());
            r.put("serializeResultMicros", CostSampler.time(() -> ResponseJson.toJson(result)).wallMicros());
        }
        System.out.println("453-RIDER " + r);
        return r;
    }

    /** Smallest padding whose page is at least {@code target} bytes: exponential bracket, then bisection. */
    static int padding(IntFunction<Map<String, Object>> builder, long target) {
        int low = 0;
        int high = 1;
        while (bytes(ResponseJson.toJson(builder.apply(high))) < target) {
            low = high;
            high *= 2;
        }
        while (low + 1 < high) {
            int mid = (low + high) >>> 1;
            if (bytes(ResponseJson.toJson(builder.apply(mid))) < target) {
                low = mid;
            } else {
                high = mid;
            }
        }
        return high;
    }

    static int bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }
}
