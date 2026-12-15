package io.effective.retrieval.mcp.tools;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.McpResponseTruncator;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.mcp.madd.CacheEntry;
import io.effective.retrieval.mcp.madd.DeferredDeliveryEnvelope;
import io.effective.retrieval.mcp.madd.MaddContext;
import io.effective.retrieval.mcp.madd.McpResultCache;
import io.effective.retrieval.mcp.madd.ResultHandle;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 179 (FR-023–FR-029) — the {@code read_cached_result} MCP tool. Serves a previously
 * deferred result from the in-memory cache with ZERO handler re-execution. Validates, IN ORDER
 * (FR-024): handle exists → not expired → binding matches → artifact gen matches → graph gen
 * matches (first failure wins). {@code delivery=full} serves the EXACT cached canonical bytes
 * (byte-identical to a direct execution, FR-009); {@code delivery=summary} strips source-heavy
 * fields at delivery; {@code include=[sections]} slices stable top-level keys.
 *
 * <p>FIX 3: ONE shaping vocabulary — {@code delivery} (summary|standard|full). {@code detailLevel}
 * is NOT accepted on the read tool (rejected as an unknown key).
 */
public class ReadCachedResultTool {

    public static final Set<String> KNOWN_KEYS =
            Set.of("resultHandle", "delivery", "maxResponseSize", "include");
    /**
     * The slim descriptor description is also the opening of the richer tool-docs manual (FR-004).
     */
    static final String DESCRIPTION =
            "Serve a previously deferred tool result from cache by its resultHandle, without "
                    + "re-running the tool (full, sectioned, or summary delivery).";
    static final String MANUAL = DESCRIPTION + " Canonical full/standard payloads use the originating tool's "
            + "output schema. For find_unreferenced, recommend_tests or get_test_coverage full/standard without include, omit maxResponseSize or pass "
            + "an integral numeric value 4096..2147483647; the effective ceiling is min(request/origin,262144). "
            + "Invalid overrides return JSON-RPC -32602 with the originating tool prefix .invalid_read_bound after stale/expired "
            + "checks and before TTL renewal. Other tools and summary/include keep their existing override policy. "
            + "Negative-search pages preserve complete identities and repair nextCursor after the last delivered row. "
            + "Its summary removes results/defaults/cursor and declares delivery.mode=summary,resumable=false; fetch "
            + "the same handle standard/full before continuing. Oversized summaries refuse explicitly. Reads never "
            + "rerun the originating handler or change cached canonical bytes. Recommendation reads return canonical "
            + "delivery whole if it fits. If needed omit only the optional testReferences section from a success. "
            + "If still oversized return recommend_tests.delivery_refused with reason=read_bound_too_small. Refetch the "
            + "same handle without maxResponseSize for its canonical delivery, which may already be partial/refused. "
            + "Delivery distinguishes canonical byte loss from recommendations withheld by this smaller read. "
            + "Coverage requires standard or full delivery without include. Retry refused reads without a size override. "
            + "Other origins may allow partial section views with include.";

    /** Top-level scaffolding keys always retained on a sectioned slice (R7). */
    private static final Set<String> SCAFFOLDING = Set.of("snapshotId", "meta");

    private final MaddContext context;
    private final McpResponseTruncator truncator;

    public ReadCachedResultTool(MaddContext context, McpResponseTruncator truncator) {
        this.context = context;
        this.truncator = truncator;
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor(
                "read_cached_result",
                DESCRIPTION,
                "mcp/tools/read_cached_result.schema.json", "mcp/tools/read_cached_result.schema.json",
                262_144, "FAST", List.of(), List.of("mcp-entrypoint"), "MCP_ONLY",
                "No CLI equivalent: result handles are an MCP-session delivery mechanism (FR-029).");
    }

    public Object handle(Map<String, Object> input) {
        Map<String, Object> values = input == null ? Map.of() : input;
        // Feature 266 (US3): the unknown-parameter rejection is now owned by the CENTRAL seam in
        // McpServerMain.callTool (CENTRAL_ALLOWED_KEYS mirrors KNOWN_KEYS); the inline loop was removed.
        Object rawHandle = values.get("resultHandle");
        String handle = rawHandle == null ? "" : String.valueOf(rawHandle).trim();
        if (handle.isBlank()) {
            return invalidParameters("resultHandle is required.");
        }
        String delivery = deliveryOf(values);

        McpResultCache cache = context.cache();
        Optional<CacheEntry> peeked = cache.peek(handle);
        // FR-024 validation chain: exists → not expired → binding → artifact gen → graph gen.
        if (peeked.isEmpty()) {
            return notFound(handle);
        }
        CacheEntry entry = peeked.get();
        long now = cache.clock().getAsLong();
        if (cache.isExpired(entry, now)) {
            return staleOrExpired("expired", handle, entry, "Result handle TTL elapsed.");
        }
        String currentBinding = context.currentBinding();
        if (!java.util.Objects.equals(entry.bindingKey(), currentBinding)) {
            return staleOrExpired("stale", handle, entry,
                    "Active project binding changed since this handle was minted.");
        }
        if (!java.util.Objects.equals(entry.artifactGenerationId(), context.currentArtifactGeneration())) {
            return staleOrExpired("stale", handle, entry,
                    "Artifact index generation changed since this handle was minted.");
        }
        if (!java.util.Objects.equals(entry.graphGenerationId(), context.currentGraphGeneration())) {
            return staleOrExpired("stale", handle, entry,
                    "Graph generation changed since this handle was minted.");
        }

        if (entry.epochGuard() != null && (!epochMatches(entry, currentBinding)
                || !java.util.Objects.equals(currentBinding, context.currentBinding()))) {
            return staleOrExpired("stale", handle, entry,
                    "The original serving generation or project binding is no longer active.");
        }

        // Narrow complete-page policy: bad recommendation/negative-search bounds never renew a handle's TTL.
        if (strictFullRead(entry, delivery, values)) strictReadBound(values, entry);
        // Valid → extend the sliding TTL and serve.
        cache.touch(handle);
        return serve(entry, delivery, values);
    }

    /** Only inspect the server's already matched project root, never a request argument. */
    private static boolean epochMatches(CacheEntry entry, String binding) {
        if (binding == null || binding.isBlank()) return false;
        try {
            var root = java.nio.file.Path.of(binding);
            if (!root.isAbsolute() || !GenerationPublication.hasReceipt(root)) {
                return entry.epochGuard().value() == null;
            }
            var state = GenerationPublication.inspect(root);
            return !state.incomplete() && state.servingEpoch() != null
                    && state.servingEpoch().equals(entry.epochGuard().value())
                    && state.generation().equals(entry.artifactGenerationId())
                    && state.generation().equals(entry.graphGenerationId());
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private Object serve(CacheEntry entry, String delivery, Map<String, Object> values) {
        byte[] canonicalBytes = McpResultCache.gunzip(entry.compressedBytes());
        @SuppressWarnings("unchecked")
        List<String> include = values.get("include") instanceof List<?> list
                ? (List<String>) (List<?>) list
                : List.of();

        if ("get_test_coverage".equals(entry.toolName())) {
            if (values.containsKey("include") || "summary".equals(delivery)
                    || canonicalBytes.length > strictReadBound(values, entry)) {
                return McpResponseTruncator.coverageRefusal();
            }
            return parse(canonicalBytes);
        }
        if (!include.isEmpty()) {
            return sliceSections(entry, canonicalBytes, include);
        }
        Object canonical = parse(canonicalBytes);
        if ("summary".equals(delivery)) {
            Object summary = stripSummary(canonical);
            if ("find_unreferenced".equals(entry.toolName()) && summary instanceof Map<?, ?> map) {
                Map<String, Object> out = new LinkedHashMap<>();
                map.forEach((key, value) -> out.put(String.valueOf(key), value));
                out.remove("resultsDefaults"); out.remove("nextCursor");
                out.put("delivery", Map.of("mode", "summary", "resumable", false, "message",
                        "Fetch the same handle with standard or full delivery before continuing the original query."));
                return truncator.enforce(boundDescriptor(entry.toolName(), 262_144), out);
            }
            return summary;
        }
        // full / standard: bound against the ORIGINATING tool's hard limit (or a per-read override),
        // NOT the read tool's own descriptor bound. When it fits, enforce is a no-op and the seam
        // re-serializes the SAME ResponseJson bytes → byte-identical to direct (FR-009). When it
        // exceeds the bound, enforce produces delivered_truncated framing with the original size (FR-025).
        int hardBound = strictFullRead(entry, delivery, values)
                ? strictReadBound(values, entry) : readBound(values, entry);
        if ("recommend_tests".equals(entry.toolName())) {
            // Canonical bytes are already compacted; count those exact content bytes, then return their parsed tree unchanged.
            if (canonicalBytes.length <= hardBound) return canonical;
            if (canonical instanceof Map<?,?> reply
                    && io.effective.retrieval.core.runtime.recommendtests.RecommendationPayload.hasOptionalReferences(reply)) {
                var original = new LinkedHashMap<>(reply);
                original.remove("testReferences");
                if (ResponseJson.toJsonRaw(original).getBytes(StandardCharsets.UTF_8).length <= hardBound)
                    return original;
            }
            return io.effective.retrieval.core.runtime.recommendtests.RecommendationPayload.readRefusal(
                    canonical instanceof Map<?, ?> map ? map : Map.of());
        }
        return truncator.enforce(
                ReadCachedResultTool.boundDescriptor(entry.toolName(), hardBound), canonical);
    }

    private static boolean strictFullRead(CacheEntry entry, String delivery, Map<String, Object> values) {
        return Set.of("find_unreferenced", "recommend_tests", "get_test_coverage").contains(entry.toolName()) && !"summary".equals(delivery)
                && !(values.get("include") instanceof List<?> list && !list.isEmpty());
    }

    private static int strictReadBound(Map<String, Object> values, CacheEntry entry) {
        int bound = entry.originMaxResponseSize() > 0 ? entry.originMaxResponseSize() : 262_144;
        if (values.containsKey("maxResponseSize")) {
            try {
                if (!(values.get("maxResponseSize") instanceof Number number)) throw new NumberFormatException();
                bound = new java.math.BigDecimal(number.toString()).intValueExact();
                if (bound < 4096) throw new ArithmeticException();
            } catch (NumberFormatException | ArithmeticException ex) {
                throw new IllegalArgumentException(entry.toolName() + ".invalid_read_bound: standard/full reads require "
                        + "an integral numeric maxResponseSize from 4096 through 2147483647, or omit the override.");
            }
        }
        return Math.min(bound, 262_144);
    }

    private int readBound(Map<String, Object> values, CacheEntry entry) {
        Object override = values.get("maxResponseSize");
        if (override instanceof Number n && n.intValue() > 0) {
            return n.intValue();
        }
        return entry.originMaxResponseSize() > 0 ? entry.originMaxResponseSize() : 262_144;
    }

    private static PluginToolDescriptor boundDescriptor(String toolName, int maxResponseSize) {
        return new PluginToolDescriptor(toolName, "cached delivery", "mcp/tools/" + toolName + ".schema.json",
                "mcp/tools/" + toolName + ".schema.json", maxResponseSize, "FAST", List.of(),
                List.of("mcp-bounded-response"), "SUPPORTED", "");
    }

    /** R7: keep only requested top-level keys (+ scaffolding); absent key → unsupported_delivery. */
    private Object sliceSections(CacheEntry entry, byte[] canonicalBytes, List<String> include) {
        JsonNode tree = parseTree(canonicalBytes);
        if (!tree.isObject()) {
            return unsupportedDelivery(entry, "Cached payload is not a sectionable object.");
        }
        List<String> missing = new ArrayList<>();
        for (String key : include) {
            if (tree.path(key).isMissingNode()) {
                missing.add(key);
            }
        }
        if (!missing.isEmpty()) {
            return unsupportedDelivery(entry,
                    "Requested section(s) not present in the cached payload: " + String.join(", ", missing));
        }
        Map<String, Object> sliced = new LinkedHashMap<>();
        Map<String, Object> full = asMap(parse(canonicalBytes));
        Set<String> carried = carriedWith(include);
        // A section with search rows must disclose the same degradation as the original page.
        if ("search_artifacts".equals(entry.toolName()) && (include.contains("data") || include.contains("files"))) {
            carried.add("freshness");
            carried.add("degradedCauses");
        }
        for (String key : full.keySet()) {
            if (carried.contains(key) || SCAFFOLDING.contains(key)) {
                sliced.put(key, full.get(key));
            }
        }
        return sliced;
    }

    /**
     * Feature 407 (FR-007): a section travels with its merge base. The cached bytes are the compacted
     * page, where the hoister moved each large array's shared fields into a sibling {@code <key>Defaults};
     * slicing to {@code key} alone dropped them, so every hoisted field silently vanished from the rows
     * (a gap older than 407: {@code include=[data]} lost {@code dataDefaults}). A grouped search page's
     * {@code files} also needs {@code artifactDefaults}, its members' page-wide constants.
     */
    private static Set<String> carriedWith(List<String> include) {
        Set<String> carried = new java.util.HashSet<>(include);
        for (String key : include) {
            carried.add(key + io.effective.retrieval.core.runtime.output.ArrayDefaultsHoister.DEFAULTS_SUFFIX);
        }
        if (include.contains("files")) {
            carried.add("artifactDefaults");
        }
        return carried;
    }

    private Object stripSummary(Object canonical) {
        if (!(canonical instanceof Map<?, ?> map)) {
            return canonical;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : map.entrySet()) {
            String key = String.valueOf(e.getKey());
            if (isSourceHeavy(key)) {
                continue;
            }
            out.put(key, e.getValue());
        }
        return out;
    }

    private static boolean isSourceHeavy(String key) {
        return key.equals("sourceFragments") || key.equals("source") || key.equals("body")
                || key.equals("sourceBody") || key.equals("results") || key.equals("explanation");
    }

    private Map<String, Object> baseSize(CacheEntry entry) {
        return Map.of("bytes", entry.uncompressedByteSize());
    }

    private Object notFound(String handle) {
        Map<String, Object> fresh = new LinkedHashMap<>();
        fresh.put("action", "re-run the original tool to obtain a fresh result");
        return DeferredDeliveryEnvelope.errorStatus("not_found", ResultHandle.looksLikeHandle(handle) ? handle : null,
                context.currentSnapshotId(), "read_cached_result", "direct", null, fresh,
                "Unknown or evicted result handle.");
    }

    private Object staleOrExpired(String status, String handle, CacheEntry entry, String message) {
        Map<String, Object> fresh = new LinkedHashMap<>();
        fresh.put("tool", entry.toolName());
        fresh.put("action", "re-run " + entry.toolName() + " against the current index");
        return DeferredDeliveryEnvelope.errorStatus(status, handle, context.currentSnapshotId(),
                entry.toolName(), "direct", null, fresh, message);
    }

    private Object unsupportedDelivery(CacheEntry entry, String message) {
        Map<String, Object> fresh = new LinkedHashMap<>();
        fresh.put("tool", entry.toolName());
        fresh.put("action", "re-run " + entry.toolName() + " with the needed detail to obtain this content");
        return DeferredDeliveryEnvelope.errorStatus("unsupported_delivery", entry.handle(),
                entry.snapshotId(), entry.toolName(), "direct", null, fresh, message);
    }

    private String deliveryOf(Map<String, Object> values) {
        Object raw = values.get("delivery");
        if (raw == null || String.valueOf(raw).isBlank()) {
            return "standard";
        }
        String normalized = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "summary", "standard", "full" -> normalized;
            default -> throw new IllegalArgumentException(
                    "delivery must be 'summary', 'standard', or 'full' (was: '" + raw + "')");
        };
    }

    private static JsonNode parseTree(byte[] bytes) {
        try {
            return ResponseJson.mapper().readTree(bytes);
        } catch (Exception ex) {
            return ResponseJson.mapper().createObjectNode();
        }
    }

    private static Object parse(byte[] bytes) {
        try {
            return ResponseJson.mapper().readValue(bytes, Object.class);
        } catch (Exception ex) {
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object parsed) {
        return parsed instanceof Map ? (Map<String, Object>) parsed : new LinkedHashMap<>();
    }

    private static Map<String, Object> invalidParameters(String message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("error", "invalid_parameters");
        payload.put("message", message);
        payload.put("tool", "read_cached_result");
        return payload;
    }
}
