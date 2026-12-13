package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedRequest;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Feature 191: the {@code find_unreferenced} MCP tool — deterministic negative search ({@code no_test}
 * / {@code no_incoming} / {@code orphan}) over one pinned graph snapshot. Thin renderer over the
 * SHARED {@code RetrievalService.findUnreferenced} path (the CLI {@code find-unreferenced} command
 * uses the same service + the same {@link #toPayload} mapping — constitution V parity).
 *
 * <p>Advanced tier only. The descriptor PINS {@code maxResponseSize = 262144} (FR-013) so the MADD
 * effective auto-defer threshold is {@code min(262144/2, 32768) = 32768} unconditional-by-design; the
 * tool is a MADD allow-list member with candidateStats wiring (FR-020/FR-021).
 */
public class FindUnreferencedTool {
    /** FR-013 pin — a guard test asserts this exact value (a smaller value would silently change deferral). */
    public static final int MAX_RESPONSE_SIZE = 262_144;

    // Feature 177 conventions: slim served description; lossless rich prose in MANUAL via get_tool_docs.
    private static final String DESCRIPTION =
            "Find artifacts with no extracted test evidence, no incoming links, or no links at all "
                    + "(negative search with honest absence caveats).";

    public static final String MANUAL =
            "Deterministic, bounded negative search over the indexed graph - answers absence questions in "
            + "ONE call instead of N positive queries plus client-side set math. Modes: no_test (coverable "
            + "java.method/java.class whose existing 152/118 test-coverage view is empty - the same oracle "
            + "recommend_tests uses; naming-only coverage counts as covered), no_incoming (zero extracted "
            + "incoming links, optionally restricted to one registry-known linkType incl. manual.*), and "
            + "orphan (zero incoming AND zero outgoing; a self-loop counts as both). Conjunctive scope "
            + "filters: kind (exact), module glob, path glob (artifacts without a source location never "
            + "match a path glob). productionOnly (boolean, default true): for mode=no_test, EXCLUDES "
            + "artifacts whose project-root-relative source path is under src/test/ (forward-slash "
            + "normalized) so test methods/fixtures do not inflate the production test-coverage gap; set "
            + "productionOnly=false to re-include test-source artifacts (pre-feature behavior). A "
            + "missing/blank source path is treated as production-side and is never dropped. Results are "
            + "identity projections sorted ascending by artifact id; "
            + "totalMatched is the honest pre-truncation total recomputed every page; pagination uses an "
            + "opaque generation-pinned cursor - a stale cursor is HARD-rejected with "
            + "find_unreferenced.stale_cursor (restart; no partial results), a malformed one with "
            + "find_unreferenced.invalid_cursor. HONESTY: absence of extracted evidence is NOT evidence of "
            + "absence - reflection/runtime-wired references and non-extracted test frameworks are "
            + "invisible; every response carries a mandatory caveat plus per-mode provenance "
            + "(evidenceLinkTypes + the plugins active for the CURRENT index that could produce them), and "
            + "cleanNegative=true flags a vacuous result when no active plugin produces the mode's "
            + "trigger evidence types (for no_test: tests/same_method_as). This tool NEVER claims 'dead "
            + "code' or 'unused'; confidence is at most HEURISTIC. The descoped fourth mode "
            + "no_entrypoint_path (unreachable-from-any-entrypoint) is a follow-up (191-FU). Bounded: "
            + "limit default 50 / cap 200 per PAGE; over-threshold pages defer via MADD "
            + "(status=deferred + resultHandle; fetch via read_cached_result). Oversized direct or cached "
            + "standard/full pages retain the largest complete identity prefix within the effective UTF8 content "
            + "bound. delivery.mode=page counts the original producerRows, returnedRows, byteOmittedCount and "
            + "remainingMatches; omittedCount includes byte-withheld rows and later matches, while totalMatched "
            + "and original warnings retain query scope. nextCursor resumes after the LAST DELIVERED identity. "
            + "Reuse ALL original request controls unchanged, including productionOnly, and replace only cursor; "
            + "the cursor pins generations but does not fingerprint the query. If no safe complete row/envelope "
            + "fits, status=find_unreferenced.delivery_refused is a delivery failure, never an empty absence "
            + "finding. Whole optional refusal metadata may be omitted with truncation.omittedFields disclosure. "
            + "Cached summary is explicitly nonresumable and removes results, resultsDefaults and nextCursor; "
            + "fetch the same handle standard/full before continuing. Explicit include is a requested section "
            + "view, outside this complete-page guarantee.";

    /** The 176 unknown-param rejection seam: the tool's exact known-key set. */
    static final Set<String> KNOWN_KEYS = Set.of(
            "mode", "linkType", "kind", "module", "path", "limit", "cursor", "productionOnly",
            "deliveryPolicy");

    private final McpRetrievalFacade facade;

    public FindUnreferencedTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "find_unreferenced";
    }

    /** The documentation refs pinned by the descriptor-fields contract test. */
    public static List<String> documentationRefs() {
        return List.of("find-unreferenced", "mcp-bounded-response");
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("find_unreferenced", DESCRIPTION,
                "mcp/tools/find_unreferenced.schema.json", "mcp/tools/find_unreferenced.schema.json",
                MAX_RESPONSE_SIZE, "FAST", List.of(), documentationRefs(), "SUPPORTED", "");
    }

    public Map<String, Object> handle(Map<String, Object> input) {
        Map<String, Object> values = input == null ? Map.of() : input;
        // Feature 266 (US3): unknown-parameter rejection is now owned by the CENTRAL seam in
        // McpServerMain.callTool; the inline loop was removed to converge onto one helper.
        return toPayload(facade.findUnreferenced(toRequest(values)));
    }

    /** Map raw tool arguments to the shared request (limit stays RAW — validated in ONE place). */
    static FindUnreferencedRequest toRequest(Map<String, Object> values) {
        return new FindUnreferencedRequest(
                string(values, "mode"),
                string(values, "linkType"),
                string(values, "kind"),
                string(values, "module"),
                string(values, "path"),
                string(values, "limit"),
                string(values, "cursor"),
                bool(values, "productionOnly"));
    }

    /**
     * Feature 207 (I-2) — parse {@code productionOnly}: absent → {@code null} (the read model defaults it to
     * {@code true}); a JSON boolean or a "true"/"false" string is honored. Any other value resolves to
     * {@code true} (the safe, honest default — excludes test source).
     */
    private static Boolean bool(Map<String, Object> values, String key) {
        Object value = values.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof Boolean b) {
            return b;
        }
        // Only an explicit "false" string opts out; any other (malformed) string resolves to the safe,
        // honest default true (excludes test source), matching the documented intent.
        return !"false".equalsIgnoreCase(String.valueOf(value).trim());
    }

    /**
     * Maps the read-model value to the JSON payload declared by {@code find_unreferenced.schema.json}
     * (direct oneOf branch). ALWAYS emits the full required-key set — including on error envelopes —
     * so every non-deferred shape validates against branch 0 (and never branch 1: {@code status} is
     * never the string {@code "deferred"}). Insertion-ordered maps only (byte determinism).
     */
    public static Map<String, Object> toPayload(FindUnreferencedResult result) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", result.status());
        payload.put("generationId", result.generationId());
        payload.put("graphGenerationId", result.graphGenerationId());
        payload.put("freshness", result.freshness());
        payload.put("mode", result.mode());
        payload.put("scopeEcho", result.scopeEcho());
        payload.put("totalMatched", result.totalMatched());
        payload.put("results", entriesPayload(result.entries()));
        if (result.omittedCount() > 0) {
            payload.put("omittedCount", result.omittedCount());
        }
        if (result.nextCursor() != null) {
            payload.put("nextCursor", result.nextCursor());
        }
        payload.put("caveat", result.caveat());
        Map<String, Object> provenance = new LinkedHashMap<>();
        provenance.put("evidenceLinkTypes", result.provenance() == null
                ? List.of() : result.provenance().evidenceLinkTypes());
        provenance.put("activePlugins", result.provenance() == null
                ? List.of() : result.provenance().activePlugins());
        payload.put("provenance", provenance);
        if (result.cleanNegative()) {
            payload.put("cleanNegative", true);
        }
        payload.put("diagnostics", diagnosticsPayload(result.diagnostics()));
        return payload;
    }

    private static List<Map<String, Object>> entriesPayload(List<FindUnreferencedResult.Entry> entries) {
        List<Map<String, Object>> out = new ArrayList<>(entries.size());
        for (FindUnreferencedResult.Entry entry : entries) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("artifactId", entry.artifactId());
            m.put("kind", entry.kind());
            m.put("name", entry.name());
            m.put("qualifiedName", entry.qualifiedName());
            m.put("module", entry.module());
            out.add(m);
        }
        return out;
    }

    private static List<Map<String, Object>> diagnosticsPayload(List<Diagnostic> diagnostics) {
        List<Map<String, Object>> out = new ArrayList<>(diagnostics.size());
        for (Diagnostic diagnostic : diagnostics) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", diagnostic.code());
            m.put("severity", diagnostic.severity() == null ? null : diagnostic.severity().name());
            m.put("message", diagnostic.message());
            m.put("recommendedAction", diagnostic.recommendedAction());
            out.add(m);
        }
        return out;
    }

    private static String string(Map<String, Object> values, String key) {
        Object value = values.get(key);
        return value == null ? null : String.valueOf(value);
    }
}
