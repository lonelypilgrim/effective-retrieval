package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.structural.MatchedAttribute;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate;
import io.effective.retrieval.core.api.model.structural.StructuralSearchOutcome;
import io.effective.retrieval.core.api.model.structural.StructuralSearchRequest;
import io.effective.retrieval.core.api.output.ArtifactRefFactory;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Feature 272 (T046, US3) — the {@code structural_search} advanced-tier MCP tool: match artifacts by a
 * predicate tree over {@code kind} (reserved leaf) and plugin-declared structural attributes, with glob
 * values and AND/OR nesting (FR-001/FR-025b). Modeled on {@link QueryGraphTool}: ctor(facade) +
 * {@link #name()} + {@link #descriptor()} + {@link #handle(Map)} + the SHARED static {@link #toPayload}.
 *
 * <p><b>Self-validating nested params (the {@code query_graph} pattern)</b>: the request is a nested
 * predicate TREE, so the central flat allow-list cannot validate it. This tool does its OWN top-level
 * key guard (rejecting an unknown top-level key with the stable {@code structural_search.unknown_parameter}
 * code) and parses the {@code match} tree into the typed {@link StructuralPredicate}; predicate-level
 * vocabulary/satisfiability validation lives in the service (lifted here into the same rejection envelope).
 *
 * <p><b>Byte parity (FR-001/RC-003, SC-005)</b>: {@link #toPayload(StructuralSearchOutcome, DetailLevel)}
 * is the ONE renderer both the MCP transport and the CLI {@code structural-search} verb call (then both
 * serialize through the shared {@code ResponseJson} choke point), so equivalent requests yield
 * byte-identical JSON.
 */
public class StructuralSearchTool {

    /** The tool's one-sentence served description (Feature 177 quality contract). */
    static final String DESCRIPTION =
            "Match artifacts by a structured predicate tree over kind and plugin-declared structural "
                    + "attributes (glob values, AND/OR nesting), returning bounded ranked matches with "
                    + "matchedAttributes disclosure.";

    /** The lossless get_tool_docs manual (Feature 199 catalog). */
    public static final String MANUAL =
            "Structural attribute search over the bound index. The query is a JSON predicate TREE of AND, "
            + "OR, and key->glob leaves, where the key is the reserved 'kind' or a plugin-declared "
            + "structural attribute (e.g. containingType, parameterTypes, annotations, visibility, key). "
            + "Glob values use * (any run, incl. empty) and ? (one char), are case-sensitive, and compile "
            + "to exact-keyword matching when metacharacter-free. A multi-valued attribute matches when ANY "
            + "of its values matches (any-match), disclosed per result. Cross-kind OR returns mixed kinds in "
            + "one ranked set ordered deterministically by qualifiedName, then name, then id. Bounded: "
            + "maxResults (rows) and maxResponseSize (bytes) are INDEPENDENT caps, each reporting truncation "
            + "+ an omitted count + a resumable cursor; the predicate tree is bounded to depth 8 / 64 nodes. "
            + "Self-validating: an unknown top-level parameter or a malformed predicate is a LOUD reject "
            + "naming a stable structural_search.* code (unknown_attribute / attribute_kind_mismatch / "
            + "contradictory_kind / glob_on_exact_attribute / unbounded_predicate / predicate_too_large / "
            + "malformed_predicate); a well-formed query matching nothing is an HONEST zero with freshness "
            + "metadata. A leading-wildcard-only branch emits an advisory structural_search.leading_wildcard_scan "
            + "without changing the match set. Every result is EXACT over the v1 parsed-declaration coverage.";

    /** The 176-style unknown-param rejection seam: the tool's exact known top-level key set. */
    static final Set<String> KNOWN_KEYS = Set.of(
            "match", "maxResults", "maxResponseSize", "cursor", "detailLevel", "responseFormat");

    /** The stable self-reject code for an unknown top-level key (mirrors graph_query.unknown_parameter). */
    static final String UNKNOWN_PARAMETER = "structural_search.unknown_parameter";

    /** The stable self-reject code for a structurally invalid request body (missing/ill-shaped match). */
    static final String INVALID_MATCH = "structural_search.invalid_match";

    /**
     * Parse-time recursion ceiling. Deliberately larger than the contract depth ceiling (the validator's
     * {@code MAX_DEPTH} = 8) so legitimate depth-9..16 trees still reach the validator and receive the
     * stable {@code predicate_too_large} diagnostic, while a truly adversarial deeply-nested body is
     * stopped cheaply at parse time. A dedicated constant (not the unrelated row-cap {@code maxResults}).
     */
    static final int PARSE_DEPTH_GUARD = 16;

    private final McpRetrievalFacade facade;
    private volatile DetailLevel lastDetailLevel = DetailLevel.STANDARD;

    public StructuralSearchTool() {
        this.facade = null;
    }

    public StructuralSearchTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "structural_search";
    }

    /** The detailLevel parsed by the most recent {@link #handle(Map)} call (initial/default STANDARD). */
    public DetailLevel lastDetailLevel() {
        return lastDetailLevel;
    }

    /** The documentation refs pinned by the descriptor-fields contract test. */
    public static List<String> documentationRefs() {
        return List.of("artifact-search", "mcp-bounded-response");
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("structural_search", DESCRIPTION,
                "mcp/tools/structural_search.schema.json", "mcp/tools/structural_search.schema.json",
                65_536, "FAST", List.of(), documentationRefs(), "SUPPORTED", "");
    }

    /**
     * Parse the self-validated nested request, run it through the facade, and build the JSON payload.
     * Returns the {@code invalid_parameters} reject envelope (unknown top-level key, or a malformed body
     * the typed model cannot accept) BEFORE touching the index.
     */
    public Map<String, Object> handle(Map<String, Object> input) {
        if (facade == null) {
            throw new IllegalStateException("StructuralSearchTool requires a retrieval facade");
        }
        Parsed parsed = parse(input);
        this.lastDetailLevel = parsed.detailLevel();
        if (parsed.reject() != null) {
            return parsed.reject();
        }
        StructuralSearchOutcome outcome = facade.structuralSearch(parsed.request());
        // Feature 533 (FR-007): the degraded state, read once per call after the search. The CLI verb shares
        // toPayload and is not decorated.
        return DegradedSearchState.decorate(toPayload(outcome, parsed.detailLevel()), facade.servedStatus());
    }

    /**
     * The SHARED self-validation + request parse used by BOTH the MCP {@link #handle(Map)} and the CLI
     * {@code structural-search} verb (so the two surfaces validate identically and stay byte-parallel). On
     * an unknown top-level key or a malformed {@code match} body it returns a {@link Parsed} carrying the
     * stable {@code invalid_parameters} reject envelope; otherwise it returns the typed
     * {@link StructuralSearchRequest}. The resolved {@code detailLevel} is always returned (so the CLI can
     * pick the rendering even on a reject).
     */
    public static Parsed parse(Map<String, Object> input) {
        Map<String, Object> values = input == null ? Map.of() : input;
        DetailLevel detailLevel = DetailLevel.parse(string(values, "detailLevel"));
        for (String key : values.keySet()) {
            if (!KNOWN_KEYS.contains(key)) {
                return Parsed.rejected(detailLevel, reject(UNKNOWN_PARAMETER, "unknown parameter '" + key
                        + "'; allowed: " + String.join(", ", new TreeSet<>(KNOWN_KEYS)) + "."));
            }
        }
        StructuralPredicate match;
        try {
            match = parsePredicate(values.get("match"), 0);
        } catch (PredicateParseException ex) {
            return Parsed.rejected(detailLevel, reject(INVALID_MATCH, ex.getMessage()));
        }
        StructuralSearchRequest request;
        try {
            request = new StructuralSearchRequest(match,
                    integer(values, "maxResults", StructuralSearchRequest.DEFAULT_MAX_RESULTS),
                    integer(values, "maxResponseSize", StructuralSearchRequest.DEFAULT_MAX_RESPONSE_SIZE),
                    string(values, "cursor"), detailLevel, string(values, "responseFormat"));
        } catch (IllegalArgumentException ex) {
            return Parsed.rejected(detailLevel, reject(INVALID_MATCH, ex.getMessage()));
        }
        return Parsed.accepted(detailLevel, request);
    }

    /**
     * The result of {@link #parse(Map)}: EITHER a typed {@code request} (reject is {@code null}) OR a
     * {@code reject} envelope (request is {@code null}). {@code detailLevel} is always resolved.
     */
    public record Parsed(DetailLevel detailLevel, StructuralSearchRequest request, Map<String, Object> reject) {
        static Parsed accepted(DetailLevel detailLevel, StructuralSearchRequest request) {
            return new Parsed(detailLevel, request, null);
        }

        static Parsed rejected(DetailLevel detailLevel, Map<String, Object> reject) {
            return new Parsed(detailLevel, null, reject);
        }
    }

    // --- nested predicate parsing (self-validating, the query_graph posture) ------------------------

    /** Thrown when the raw {@code match} body cannot be shaped into a typed predicate (FR-010 family). */
    private static final class PredicateParseException extends RuntimeException {
        PredicateParseException(String message) {
            super(message);
        }
    }

    /**
     * Translate the raw JSON {@code match} body into the typed {@link StructuralPredicate}. A null body,
     * a non-object, or an object that is neither {@code {AND:[...]}}/{@code {OR:[...]}} nor a single
     * key->string leaf is a structural reject HERE (the typed model never silently accepts it). Empty
     * AND/OR arrays ARE accepted into the model so the SERVICE emits the stable {@code malformed_predicate}
     * rejection (one validation home). Depth is bounded defensively so a pathological body cannot recurse
     * past the contract ceiling before the validator runs.
     */
    private static StructuralPredicate parsePredicate(Object body, int depth) {
        if (depth > PARSE_DEPTH_GUARD) {
            // Defensive: far beyond the contract depth ceiling (8); the validator reports predicate_too_large.
            throw new PredicateParseException("predicate is too deeply nested");
        }
        if (body == null) {
            throw new PredicateParseException("'match' is required (the root predicate).");
        }
        if (!(body instanceof Map<?, ?> map)) {
            throw new PredicateParseException("'match' must be a predicate object (got " + typeName(body) + ").");
        }
        if (map.isEmpty()) {
            throw new PredicateParseException("a predicate object must have exactly one key (AND, OR, or a leaf).");
        }
        Object and = map.get("AND");
        Object or = map.get("OR");
        if (and != null || or != null) {
            if (map.size() != 1) {
                throw new PredicateParseException(
                        "an AND/OR predicate must carry ONLY its operator key (got " + map.keySet() + ").");
            }
            Object clausesRaw = and != null ? and : or;
            if (!(clausesRaw instanceof List<?> clauseList)) {
                throw new PredicateParseException(
                        (and != null ? "AND" : "OR") + " must be an array of predicates.");
            }
            List<StructuralPredicate> clauses = new ArrayList<>(clauseList.size());
            for (Object clause : clauseList) {
                clauses.add(parsePredicate(clause, depth + 1));
            }
            return and != null
                    ? new StructuralPredicate.And(clauses)
                    : new StructuralPredicate.Or(clauses);
        }
        // A leaf: exactly one key -> string glob.
        if (map.size() != 1) {
            throw new PredicateParseException(
                    "a leaf predicate must have exactly one key->glob entry (got " + map.keySet() + ").");
        }
        Map.Entry<?, ?> entry = map.entrySet().iterator().next();
        Object rawKey = entry.getKey();
        Object rawValue = entry.getValue();
        if (!(rawKey instanceof String key) || key.isBlank()) {
            throw new PredicateParseException("a leaf key must be a non-blank string.");
        }
        if (rawValue instanceof Map || rawValue instanceof List) {
            throw new PredicateParseException(
                    "leaf '" + key + "' value must be a string glob (got " + typeName(rawValue) + ").");
        }
        return new StructuralPredicate.Leaf(key, rawValue == null ? "" : String.valueOf(rawValue));
    }

    // --- shared renderer (MCP transport + CLI verb -> byte parity) ----------------------------------

    /**
     * Feature 272 — the ONE shared payload builder used by BOTH the MCP transport and the CLI
     * {@code structural-search} JSON path, so the two surfaces are byte-identical (FR-001/SC-005). Each
     * row is the compact {@link ArtifactRefFactory} identity + the structural ranking fields
     * (matchPhase/rank/score/confidence/evidenceAvailable) + the per-result {@code matchedAttributes}
     * disclosure read from the outcome sidecar (FR-024). Response-level fields mirror
     * {@link SearchArtifactsTool#toPayload} (generationId/summary/diagnostics/responseConfidence/
     * refinementHints/pageInfo/truncated). Insertion-ordered maps only (byte determinism). The advisory
     * {@code structural_search.leading_wildcard_scan} and any freshness diagnostics ride
     * {@code response.diagnostics()} verbatim.
     */
    public static Map<String, Object> toPayload(StructuralSearchOutcome outcome, DetailLevel detailLevel) {
        AgentNavigationResponse<RankedResult> response = outcome.response();
        Map<String, List<MatchedAttribute>> sidecar = outcome.matchedAttributes();
        boolean concise = detailLevel != DetailLevel.FULL;

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("generationId", response.generationId());

        List<Map<String, Object>> data = new ArrayList<>(response.data().size());
        for (RankedResult r : response.data()) {
            Map<String, Object> e = ArtifactRefFactory.compactRef(r);
            e.put("matchPhase", r.matchPhase().name());
            e.put("rank", r.rank());
            e.put("score", r.score());
            e.put("confidence", r.confidence().name());
            e.put("evidenceAvailable", r.evidenceAvailable());
            // FR-024: the per-result matchedAttributes disclosure (key + concrete matched values + the
            // MULTI any-match flag), read from the outcome sidecar keyed by the stable artifact id.
            List<MatchedAttribute> matched = sidecar.getOrDefault(r.artifactId(), List.of());
            e.put("matchedAttributes", matchedAttributesPayload(matched));
            if (!concise) {
                // FULL adds the presentation-only matched-leaf field list (== matchedAttributes keys),
                // kept symmetric with search_artifacts' detail-level trim.
                e.put("matchedFields", r.matchedFields());
            }
            data.add(e);
        }
        payload.put("data", data);

        payload.put("summary", response.summary());
        payload.put("truncated", response.truncated());
        payload.put("diagnostics", response.diagnostics());

        Map<String, Object> confidence = new LinkedHashMap<>();
        confidence.put("highest", response.responseConfidence().highest() == null
                ? null : response.responseConfidence().highest().name());
        confidence.put("lowest", response.responseConfidence().lowest() == null
                ? null : response.responseConfidence().lowest().name());
        confidence.put("countsByBand", response.responseConfidence().countsByBand());
        payload.put("responseConfidence", confidence);

        List<Map<String, Object>> hints = new ArrayList<>(response.refinementHints().size());
        for (RefinementHint hint : response.refinementHints()) {
            Map<String, Object> h = new LinkedHashMap<>();
            h.put("reason", hint.reason());
            h.put("suggestedPatch", hint.suggestedPatch());
            h.put("expectedEffect", hint.expectedEffect());
            hints.add(h);
        }
        payload.put("refinementHints", hints);

        PageInfo info = response.pageInfo();
        payload.put("pageInfo", info == null ? null : PageInfoPayload.of(info));
        return payload;
    }

    private static List<Map<String, Object>> matchedAttributesPayload(List<MatchedAttribute> matched) {
        List<Map<String, Object>> out = new ArrayList<>(matched.size());
        for (MatchedAttribute attribute : matched) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", attribute.key());
            m.put("matchedValues", attribute.matchedValues());
            m.put("anyMatch", attribute.anyMatch());
            out.add(m);
        }
        return out;
    }

    // --- reject envelope (uniform invalid_parameters, like query_graph) -----------------------------

    private static Map<String, Object> reject(String code, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("error", "invalid_parameters");
        error.put("code", code);
        error.put("message", message);
        error.put("tool", "structural_search");
        return error;
    }

    // --- input coercion helpers (mirror the other tools) --------------------------------------------

    private static String string(Map<String, Object> values, String key) {
        Object value = values.get(key);
        return value == null ? null : String.valueOf(value).trim();
    }

    private static int integer(Map<String, Object> values, String key, int fallback) {
        Object value = values.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        return value == null || String.valueOf(value).isBlank()
                ? fallback : Integer.parseInt(String.valueOf(value).trim());
    }

    private static String typeName(Object value) {
        return value == null ? "null" : value.getClass().getSimpleName().toLowerCase(Locale.ROOT);
    }
}
