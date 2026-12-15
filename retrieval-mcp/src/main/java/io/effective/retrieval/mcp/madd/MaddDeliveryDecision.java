package io.effective.retrieval.mcp.madd;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.McpResponseTruncator;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

/**
 * Feature 179 (R1 / FR-002–FR-010) — the auto/defer/direct delivery decision applied at the
 * {@code McpServerMain.callTool} byte seam, AFTER {@code transportResult} and BEFORE
 * {@code wrapToolCallResult}. It serializes the canonical payload ONCE via
 * {@code ResponseJson.toJson} (the single canonical serializer), sizes that exact byte array,
 * decides direct vs deferred, and on direct delivery applies the relocated hard truncation
 * (FR-005). The handler is NOT re-executed and the bytes are NOT re-serialized for the cache.
 */
public final class MaddDeliveryDecision {

    /**
     * Coverage joins the supported tools in 544 with explicit opt-in and whole-page delivery only.
     *
     * <p>Feature 186: reconciled with the live consolidated MCP surface
     * (the registered tool roster, {@code McpServerMain.gatewayForTier(true).descriptors()}). The three dead
     * pre-176 trace names ({@code trace_path}, {@code trace_from_entrypoint}, {@code trace_from_table}) were removed
     * and the two live trace tools ({@code traverse}, {@code trace_boundary_flow}) added so their large
     * payloads can defer. Membership is hardcode-plus-guard (IM-2): defer-soundness is a per-tool
     * capability (needs {@link ResultStatsExtractor} support + correct {@code hasSource} + sliceability)
     * not expressible from the name list alone, so the set is NOT derived from the roster; the
     * {@code MaddSupportedToolsConsistencyTest} guard asserts every entry is a live tool name AND pins
     * the exact membership.
     */
    public static final Set<String> SUPPORTED_TOOLS = Set.of(
            "search_artifacts", "search_source", "impact", "describe_artifact_structure",
            "recommend_tests", "assemble_fix_context",
            // Feature 180: the large orchestration packet defers through MADD (allow-list gated).
            "assemble_related_context",
            // Feature 186: the two live trace tools (post-176 consolidation) defer their large payloads.
            "traverse", "trace_boundary_flow",
            // Feature 191: a worst-case 200-entry negative-search page exceeds the 32768 threshold
            // (descriptor pinned 262144 → effective threshold 32768 unconditional-by-design).
            "find_unreferenced",
            // Feature 193: a 300-frame resolved trace far exceeds the 32768 threshold; `frames`
            // is the sliceable section (descriptor 65536 → effective threshold 32768).
            "explain_stack_trace", "get_test_coverage");

    /** Verified producer identity when the handler captured one. */
    public record Stamp(String binding, String artifactGeneration, String graphGeneration,
                        CacheEntry.EpochGuard epochGuard) {
        public Stamp(String binding, String artifactGeneration, String graphGeneration) {
            this(binding, artifactGeneration, graphGeneration, null);
        }
    }

    private final MaddContext context;
    private final McpResponseTruncator truncator;

    public MaddDeliveryDecision(MaddContext context, McpResponseTruncator truncator) {
        this.context = context;
        this.truncator = truncator;
    }

    /** Whether {@code toolName} is a MADD-supported tool (FR-036). */
    public static boolean isSupported(String toolName) {
        return SUPPORTED_TOOLS.contains(toolName);
    }

    /**
     * Applies the MADD decision to the canonical (post-{@code transportResult}) {@code canonical}
     * object for {@code toolName}, returning the object to hand to {@code wrapToolCallResult}.
     *
     * @param policy the requested delivery policy (already resolved against the FR-039 gate)
     */
    public Object deliver(String toolName, Object canonical, PluginToolDescriptor descriptor, DeliveryPolicy policy) {
        return deliver(toolName, canonical, descriptor, policy, null);
    }

    public Object deliver(String toolName, Object canonical, PluginToolDescriptor descriptor, DeliveryPolicy policy,
            Stamp stamp) {
        int hardLimit = descriptor.maxResponseSize();
        int threshold = context.config().directThresholdBytes(hardLimit);

        // Single canonical serialization (FR-008): one byte array, sized + cached + re-emitted.
        String json = ResponseJson.toJson(canonical);
        byte[] canonicalBytes = json.getBytes(StandardCharsets.UTF_8);
        int bytes = canonicalBytes.length;

        boolean overThreshold = bytes > threshold;
        boolean defer = policy == DeliveryPolicy.DEFER
                || (policy == DeliveryPolicy.AUTO && overThreshold);

        if (!defer || ("get_test_coverage".equals(toolName) && !currentCoverage(stamp))) {
            // Direct delivery: relocated hard truncation (R1) — a no-op when under the hard bound,
            // preserving pre-MADD direct framing byte-for-byte.
            return truncator.enforce(descriptor, canonical);
        }

        // Deferred: cache the EXACT canonical bytes and return the small envelope (no data).
        return buildDeferred(toolName, canonical, canonicalBytes, policy, threshold, hardLimit, stamp);
    }

    /** Never substitute ambient identity if dispatch and delivery raced a switch or republication. */
    private boolean currentCoverage(Stamp stamp) {
        if (stamp == null || stamp.binding() == null || stamp.epochGuard() == null
                || stamp.epochGuard().value() == null || stamp.artifactGeneration() == null
                || !stamp.artifactGeneration().equals(stamp.graphGeneration())
                || !stamp.binding().equals(context.currentBinding())
                || !stamp.artifactGeneration().equals(context.currentArtifactGeneration())
                || !stamp.graphGeneration().equals(context.currentGraphGeneration())) return false;
        try {
            var root = java.nio.file.Path.of(stamp.binding());
            // Legacy indexes have a synthetic serving epoch but cannot satisfy a guarded cache read.
            if (!root.isAbsolute() || !io.effective.retrieval.core.runtime.index.GenerationPublication.hasReceipt(root)) {
                return false;
            }
            var live = io.effective.retrieval.core.runtime.index.GenerationPublication.inspect(root);
            return !live.incomplete() && stamp.artifactGeneration().equals(live.generation())
                    && stamp.epochGuard().value().equals(live.servingEpoch())
                    && stamp.binding().equals(context.currentBinding());
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private Object buildDeferred(
            String toolName,
            Object canonical,
            byte[] canonicalBytes,
            DeliveryPolicy policy,
            int threshold,
            int hardLimit,
            Stamp stamp
    ) {
        int bytes = canonicalBytes.length;
        JsonNode tree = parse(canonicalBytes);
        boolean sourceCached = hasSource(toolName, tree);
        CacheMode cacheMode = sourceCached ? CacheMode.PAYLOAD_FULL : CacheMode.PAYLOAD_NO_SOURCE;
        ResultStats stats = ResultStatsExtractor.extract(toolName, tree);

        long now = context.cache().clock().getAsLong();
        String handle = ResultHandle.mint();
        byte[] compressed = McpResultCache.gzip(canonicalBytes);
        CacheEntry entry = new CacheEntry(
                handle,
                toolName,
                fingerprint(canonical),
                stamp == null ? context.currentBinding() : stamp.binding(),
                stamp == null ? context.currentArtifactGeneration() : stamp.artifactGeneration(),
                stamp == null ? context.currentGraphGeneration() : stamp.graphGeneration(),
                cacheMode,
                sourceCached,
                compressed,
                bytes,
                hardLimit,
                topLevelKeys(tree),
                stats,
                now,
                context.cache().initialExpiry(now), stamp == null ? null : stamp.epochGuard());
        context.cache().put(entry);

        DeferredDeliveryEnvelope.SizeStats size = new DeferredDeliveryEnvelope.SizeStats(
                bytes,
                threshold,
                hardLimit,
                tokenEstimate(bytes),
                bytes > threshold,
                bytes > hardLimit,
                bytes <= hardLimit);
        return DeferredDeliveryEnvelope.deferred(
                handle, entry.snapshotId(), toolName, policy.wire(), cacheMode, sourceCached, size, stats);
    }

    private static JsonNode parse(byte[] canonicalBytes) {
        try {
            return ResponseJson.mapper().readTree(canonicalBytes);
        } catch (Exception ex) {
            return ResponseJson.mapper().createObjectNode();
        }
    }

    private static List<String> topLevelKeys(JsonNode tree) {
        java.util.List<String> keys = new java.util.ArrayList<>();
        if (tree != null && tree.isObject()) {
            tree.fieldNames().forEachRemaining(keys::add);
        }
        return keys;
    }

    /** Detects whether the canonical bytes carry source fragments (FR-033). */
    private static boolean hasSource(String toolName, JsonNode tree) {
        if (tree == null || !tree.isObject()) {
            return false;
        }
        // assemble_fix_context / get_code_fragment are the only v1 tools that emit raw bodies.
        return !tree.path("sourceFragments").isMissingNode()
                || !tree.path("source").isMissingNode()
                || !tree.path("body").isMissingNode()
                || jsonContainsKey(tree, "sourceBody");
    }

    private static boolean jsonContainsKey(JsonNode node, String key) {
        if (node.isObject()) {
            if (!node.path(key).isMissingNode()) {
                return true;
            }
            for (JsonNode child : node) {
                if (jsonContainsKey(child, key)) {
                    return true;
                }
            }
        } else if (node.isArray()) {
            for (JsonNode child : node) {
                if (jsonContainsKey(child, key)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Rough token estimate (~4 chars/token), matching the project's existing byte→token heuristic. */
    static int tokenEstimate(int bytes) {
        return (bytes + 3) / 4;
    }

    private static String fingerprint(Object canonical) {
        return Integer.toHexString(System.identityHashCode(canonical));
    }
}
