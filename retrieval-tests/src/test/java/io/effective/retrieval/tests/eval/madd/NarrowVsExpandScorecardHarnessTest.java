package io.effective.retrieval.tests.eval.madd;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.madd.DeliveryPolicy;
import io.effective.retrieval.mcp.madd.MaddConfig;
import io.effective.retrieval.mcp.madd.MaddContext;
import io.effective.retrieval.mcp.madd.MaddDeliveryDecision;
import io.effective.retrieval.mcp.madd.McpResultCache;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.mcp.tools.ReadCachedResultTool;
import io.effective.retrieval.mcp.McpResponseTruncator;
import com.fasterxml.jackson.core.JsonProcessingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * Feature 179 (T049 / FR-040, research.md R6): the narrow-vs-expand DEFAULT gate. A 170-style
 * in-process Java scorecard (0 production Java) that MEASURES, for a small set of fixed oversized
 * agent tasks, whether MADD deferral+scripted-expand reduces the bytes the agent pulls into context
 * WITHOUT hurting task completion. The verdict GATES the {@code autoDefaultEnabled} flip (FR-039/FR-040),
 * NOT the machinery merge.
 *
 * <p>Per task, deterministically (no LLM, no sleep, no network):
 * <ul>
 *   <li><b>deferral-OFF</b> {@code deliveredBytes} = the FULL direct payload bytes
 *       ({@code ResponseJson.toJson} length) the agent would pull in without MADD.</li>
 *   <li><b>deferral-ON</b> {@code deliveredBytes} = the deferred envelope bytes + the bytes of the
 *       scripted-expand follow-up the agent fetches via {@code read_cached_result} (a section slice
 *       for the sectioned tasks; a full fetch when the task genuinely needs everything).</li>
 *   <li><b>taskCompletion</b> = pure SUBSET-equality: the deferral-ON expand recovers ALL of the
 *       task-relevant ground-truth facts (no fuzzy score).</li>
 * </ul>
 *
 * <p><b>Pinned PASS verdict</b> (FR-040): ALL tasks complete AND {@code sum(on) < sum(off)} AND every
 * deferred envelope is under 8 KiB. A completion regression FAILS the gate.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NarrowVsExpandScorecardHarnessTest {

    private static final int EIGHT_KIB = 8 * 1024;

    // The MADD machinery under test, with auto-ON config (the gate evaluates the auto behavior).
    private final AtomicLong clock = new AtomicLong(1_000L);
    private final MaddConfig config =
            new MaddConfig(32_768, 64, 32L * 1024 * 1024, 300_000, 900_000, true);
    private final McpResultCache cache = new McpResultCache(config, clock::get);
    private final MaddContext context = new MaddContext(cache, config,
            () -> "artifacts-1", () -> "graph-1", () -> "/proj");
    private final McpResponseTruncator truncator = new McpResponseTruncator();
    private final MaddDeliveryDecision decision = new MaddDeliveryDecision(context, truncator);
    private final ReadCachedResultTool readTool = new ReadCachedResultTool(context, truncator);

    @Test
    void narrowVsExpandGatePassesAndAuthorizesAutoDefault() {
        List<Task> tasks = List.of(
                searchTask(),
                fixContextTask(),
                traceTask());

        long sumOn = 0;
        long sumOff = 0;
        Map<String, Boolean> completion = new TreeMap<>();
        Map<String, Integer> envelopeBytes = new TreeMap<>();

        for (Task task : tasks) {
            // deferral-OFF: the full direct payload bytes.
            int offBytes = utf8(ResponseJson.toJson(task.payload));
            sumOff += offBytes;

            // deferral-ON: defer (policy AUTO over threshold → deferred envelope), then scripted-expand.
            Object env = decision.deliver(task.tool, task.payload, descriptor(task.tool), DeliveryPolicy.AUTO);
            String envJson = ResponseJson.toJson(env);
            JsonNode envTree = parseTree(envJson);
            assertThat(envTree.path("status").asText())
                    .as(task.name + " must defer over threshold").isEqualTo("deferred");
            String handle = envTree.path("resultHandle").asText();
            int envBytes = utf8(envJson);
            envelopeBytes.put(task.name, envBytes);

            // The scripted expand the agent performs (section slice when the task is sectioned).
            Map<String, Object> readArgs = new LinkedHashMap<>();
            readArgs.put("resultHandle", handle);
            if (task.includeSections.isEmpty()) {
                readArgs.put("delivery", "full");
            } else {
                readArgs.put("include", task.includeSections);
            }
            Object expanded = readTool.handle(readArgs);
            String expandedJson = ResponseJson.toJson(expanded);
            int expandBytes = utf8(expandedJson);

            sumOn += envBytes + expandBytes;

            // taskCompletion: the expanded payload contains every task-relevant fact.
            boolean complete = task.relevantFacts.stream().allMatch(expandedJson::contains);
            completion.put(task.name, complete);
        }

        // ---- the pinned gate ----
        // (1) every deferred envelope < 8 KiB
        for (Map.Entry<String, Integer> e : envelopeBytes.entrySet()) {
            assertThat(e.getValue())
                    .as("deferred envelope for " + e.getKey() + " must be < 8 KiB").isLessThan(EIGHT_KIB);
        }
        // (2) every task completes via deferral+expand
        assertThat(completion.values()).as("all tasks must complete via deferral+expand")
                .allMatch(Boolean::booleanValue);
        // (3) deferral reduces delivered bytes overall
        assertThat(sumOn).as("sum(deferral-ON bytes) must be < sum(deferral-OFF bytes)")
                .isLessThan(sumOff);

        // VERDICT: PASS → autoDefaultEnabled may be flipped true.
        boolean pass = completion.values().stream().allMatch(Boolean::booleanValue)
                && sumOn < sumOff
                && envelopeBytes.values().stream().allMatch(b -> b < EIGHT_KIB);
        assertThat(pass).as("narrow-vs-expand gate VERDICT (gates autoDefaultEnabled)").isTrue();
    }

    // ===== fixed oversized tasks =====

    /** Broad search — the agent only needs the top hit + page totals, not every row's prose. */
    private Task searchTask() {
        String topId = "java.class:com.example.OrderService";
        List<Map<String, Object>> data = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", i == 0 ? topId : "java.class:com.example.Hit" + i);
            row.put("rank", i + 1);
            row.put("score", 0.99 - i * 0.001);
            row.put("explanation", "BM25 token overlap rationale for hit " + i + " " + "lexical ".repeat(20));
            row.put("matchedTokens", List.of("order" + i, "service" + i, "save" + i, "repo" + i, "entity" + i));
            data.add(row);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        // The compact section carrying exactly the task-relevant facts (top hit + totals).
        payload.put("pageInfo", Map.of("total", 200, "returned", 200, "hasMore", false,
                "cursor", "c0", "topResult", topId));
        // The bulk the agent does NOT need for this task (the 60 rows of prose/tokens).
        payload.put("data", data);
        return new Task("search", "search_artifacts", payload,
                List.of("pageInfo"), List.of(topId, "\"total\":200"));
    }

    /** assemble_fix_context — the agent only needs the testView coverage gap, not the source bodies. */
    private Task fixContextTask() {
        Map<String, Object> testView = new LinkedHashMap<>();
        testView.put("coverageGap", "no-test-link");
        testView.put("coveringTests", List.of("test.junit.method:com.example.OrderServiceTest#shouldSave"));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", "ok");
        payload.put("testView", testView);
        // A large source-bearing section the agent does NOT need for this task.
        payload.put("sourceFragments",
                List.of(Map.of("path", "Order.java", "body", "class Order { /* ... */ }\n".repeat(1500))));
        return new Task("fix_context", "assemble_fix_context", payload,
                List.of("testView"), List.of("no-test-link", "coverageGap"));
    }

    /** Deep trace — the agent needs the path endpoints + hop count, not every hop's evidence prose. */
    private Task traceTask() {
        List<Map<String, Object>> hops = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            Map<String, Object> hop = new LinkedHashMap<>();
            hop.put("from", "java.method:com.example.N" + i + "#m()");
            hop.put("to", "java.method:com.example.N" + (i + 1) + "#m()");
            hop.put("linkType", "calls");
            hop.put("evidence", "resolved call-site evidence narrative hop " + i + " " + "trace ".repeat(15));
            hops.add(hop);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("pathInfo", Map.of("hopCount", 200, "origin",
                "java.method:com.example.N0#m()", "terminal", "java.method:com.example.N200#m()"));
        payload.put("hops", hops);
        // The task needs the endpoints + hop count — in the pathInfo section (no per-hop prose needed).
        return new Task("trace", "trace_path", payload,
                List.of("pathInfo"), List.of("\"hopCount\":200", "com.example.N0#m()", "com.example.N200#m()"));
    }

    private static PluginToolDescriptor descriptor(String tool) {
        return new PluginToolDescriptor(tool, "fixture " + tool, "mcp/tools/" + tool + ".schema.json",
                "mcp/tools/" + tool + ".schema.json", 262_144, "FAST", List.of(),
                List.of("mcp-bounded-response"), "SUPPORTED", "");
    }

    private static int utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }

    private static JsonNode parseTree(String json) {
        try {
            return ResponseJson.mapper().readTree(json);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("envelope JSON must parse", ex);
        }
    }

    private record Task(String name, String tool, Map<String, Object> payload,
                        List<String> includeSections, List<String> relevantFacts) {
    }
}
