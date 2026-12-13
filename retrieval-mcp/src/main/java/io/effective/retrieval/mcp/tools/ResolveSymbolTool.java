package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.service.resolve.ResolveDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest;
import io.effective.retrieval.core.runtime.service.resolve.ResolvedRef;
import io.effective.retrieval.index.lucene.NearMissCandidate;
import io.effective.retrieval.index.lucene.TokenNearMissCandidate;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Feature 292 — Core-tier {@code resolve_symbol} MCP tool. Shares {@link #toPayload} with the CLI
 * {@code resolve} verb for byte-identical JSON (mirrors {@link StructuralSearchTool}).
 */
public class ResolveSymbolTool {

    static final String DESCRIPTION =
            "Resolve a symbol name in any common form to a unique artifact id, or an honest bounded "
                    + "candidate set when the name genuinely collides.";

    public static final String MANUAL =
            "Core name→id resolver. Accepts a symbol name (Type, pkg.Type, Type.method, Type#method, "
                    + "bare method, or FQN), optional kind hint, and optional limit (default 10, max 50). "
                    + "Returns exactly one of {unique}, {candidates}, or {none} with evidence-backed rows "
                    + "(matchedAttributes, confidence, sourceLocation, and location: path plus line range, "
                    + "so no follow-up lookup is needed to cite or read the code). Blank name is a stable reject; "
                    + "unknown kind is ignored with resolve.invalid_kind; empty index returns resolve.index_unavailable. "
                    + "A checked absence (resolve.no_match) sets noExactMatch: true, the key search_artifacts sets "
                    + "when the request names no indexed artifact; index_unavailable never sets it. "
                    + "A dotted type name (pkg.Type, Outer.Inner) matches only a type whose qualified name equals it "
                    + "or ends with it on a segment boundary, so a wrong package is no_match; nearMisses then "
                    + "measure distance on the simple name, where 0 means the same name in another package, "
                    + "and rows at the same distance are ordered by how much of the qualified name they share. "
                    + "A member name with an owner (Type#member, pkg.Type.member) that matches nothing lists nearMisses "
                    + "at each distance by how much of that owner they share. "
                    + "A no_match also lists tokenNearMisses: up to 5 indexed names whose identifier pieces all occur "
                    + "in the requested name (needing at least two pieces of two or more characters), with extraTokens "
                    + "naming the pieces the request adds; absent when none qualify.";

    static final Set<String> KNOWN_KEYS = Set.of("name", "kind", "limit", "responseFormat", "deliveryPolicy");

    private final McpRetrievalFacade facade;

    public ResolveSymbolTool() {
        this.facade = null;
    }

    public ResolveSymbolTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "resolve_symbol";
    }

    public static List<String> documentationRefs() {
        return List.of("artifact-search", "mcp-bounded-response");
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("resolve_symbol", DESCRIPTION,
                "mcp/tools/resolve_symbol.schema.json", "mcp/tools/resolve_symbol.schema.json",
                65_536, "FAST", List.of(), documentationRefs(), "SUPPORTED", "");
    }

    public Map<String, Object> handle(Map<String, Object> input) {
        if (facade == null) {
            throw new IllegalStateException("ResolveSymbolTool requires a retrieval facade");
        }
        Parsed parsed = parse(input);
        if (parsed.reject() != null) {
            return parsed.reject();
        }
        ResolveSymbolOutcome outcome = facade.resolveSymbol(parsed.request());
        return toPayload(outcome);
    }

    public static Parsed parse(Map<String, Object> input) {
        Map<String, Object> values = input == null ? Map.of() : input;
        String name = string(values, "name");
        if (name == null || name.isBlank()) {
            return Parsed.rejected(reject(ResolveDiagnosticCodes.BLANK_NAME,
                    "name is required and must be non-blank after trim."));
        }
        String kind = string(values, "kind");
        Integer limit = integerOrNull(values, "limit");
        return Parsed.accepted(new ResolveSymbolRequest(name, kind, limit));
    }

    public record Parsed(ResolveSymbolRequest request, Map<String, Object> reject) {
        static Parsed accepted(ResolveSymbolRequest request) {
            return new Parsed(request, null);
        }

        static Parsed rejected(Map<String, Object> reject) {
            return new Parsed(null, reject);
        }
    }

    public static Map<String, Object> toPayload(ResolveSymbolOutcome outcome) {
        if (outcome == null) {
            throw new IllegalArgumentException("outcome must not be null");
        }
        if (outcome.diagnostics().stream().anyMatch(d -> ResolveDiagnosticCodes.BLANK_NAME.equals(d.code()))) {
            return reject(ResolveDiagnosticCodes.BLANK_NAME,
                    "name is required and must be non-blank after trim.");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        switch (outcome.variant()) {
            case UNIQUE -> payload.put("unique", rowPayload(outcome.unique()));
            case CANDIDATES -> {
                List<Map<String, Object>> rows = new ArrayList<>(outcome.candidates().size());
                for (ResolvedRef ref : outcome.candidates()) {
                    rows.add(rowPayload(ref));
                }
                payload.put("candidates", rows);
                payload.put("omittedCount", outcome.omittedCount());
                payload.put("truncated", outcome.truncated());
            }
            case NONE -> {
                // Feature 507 (FR-003): the cross-tool absence marker, the FIRST key, where `none` stands. Only a
                // checked absence (resolve.no_match) carries it: index_unavailable examined nothing. The serializer
                // strips the empty `none` and `nearMisses`, so this key is what the NONE schema branch keys on.
                if (outcome.diagnostics().stream().anyMatch(d -> ResolveDiagnosticCodes.NO_MATCH.equals(d.code()))) {
                    payload.put("noExactMatch", true);
                }
                payload.put("none", Map.of());
                // Feature 317 (FR-006/FR-008): `nearMisses` exists ONLY on the NONE path. Emitting
                // it as an empty list on UNIQUE/CANDIDATES would break their byte-identity goldens,
                // so the key is absent there rather than empty. On NONE it is always present — an
                // empty list is the honest answer to "did you mean", not a missing field.
                payload.put("nearMisses", nearMissesPayload(outcome.nearMisses()));
                // Feature 515 (FR-001/FR-004): the serializer strips an empty list, and an empty extraTokens.
                payload.put("tokenNearMisses", tokenNearMissesPayload(outcome.tokenNearMisses()));
            }
            default -> throw new IllegalStateException("unexpected variant: " + outcome.variant());
        }
        payload.put("generationId", outcome.generationId());
        payload.put("freshness", outcome.freshness() == null ? null : outcome.freshness().name());
        payload.put("diagnostics", diagnosticsPayload(outcome.diagnostics()));
        return payload;
    }

    /** Feature 515 (FR-004): a projection of the Lucene read's FR-003 order; it must not re-sort. */
    private static List<Map<String, Object>> tokenNearMissesPayload(List<TokenNearMissCandidate> rows) {
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (TokenNearMissCandidate candidate : rows) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", candidate.name());
            row.put("artifactId", candidate.artifactId());
            row.put("extraTokens", candidate.extraTokens());
            out.add(row);
        }
        return out;
    }

    /**
     * Feature 317 (FR-006): the {@code nearMisses} rows, already totally ordered by the Lucene read
     * (ascending Damerau distance, then name, then artifact id) — this is a projection, not a
     * second ranking, so it must not re-sort.
     */
    private static List<Map<String, Object>> nearMissesPayload(List<NearMissCandidate> nearMisses) {
        List<Map<String, Object>> rows = new ArrayList<>(nearMisses.size());
        for (NearMissCandidate candidate : nearMisses) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", candidate.name());
            row.put("distance", candidate.distance());
            row.put("artifactId", candidate.artifactId());
            rows.add(row);
        }
        return rows;
    }

    private static Map<String, Object> rowPayload(ResolvedRef ref) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("artifactId", ref.artifactId());
        row.put("kind", ref.kind());
        row.put("name", ref.name());
        row.put("qualifiedName", ref.qualifiedName());
        row.put("confidence", ref.confidence().name());
        row.put("matchedAttributes", matchedAttributesPayload(ref.matchedAttributes()));
        row.put("sourceLocation", ref.sourceLocation());
        // Feature 505: the stored coordinate, in the shape search rows use (absent on a row built without one).
        if (ref.location() != null) {
            row.put("location", io.effective.retrieval.core.api.output.ArtifactRefFactory.location(ref.location()));
        }
        row.put("rank", ref.rank());
        return row;
    }

    private static List<Map<String, Object>> matchedAttributesPayload(
            List<io.effective.retrieval.core.api.model.structural.MatchedAttribute> matched) {
        List<Map<String, Object>> out = new ArrayList<>(matched.size());
        for (var attribute : matched) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", attribute.key());
            m.put("matchedValues", attribute.matchedValues());
            m.put("anyMatch", attribute.anyMatch());
            out.add(m);
        }
        return out;
    }

    private static List<Map<String, Object>> diagnosticsPayload(List<Diagnostic> diagnostics) {
        List<Map<String, Object>> out = new ArrayList<>(diagnostics.size());
        for (Diagnostic diagnostic : diagnostics) {
            if (ResolveDiagnosticCodes.BLANK_NAME.equals(diagnostic.code())) {
                continue;
            }
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("code", diagnostic.code());
            d.put("severity", diagnostic.severity().name());
            d.put("message", diagnostic.message());
            out.add(d);
        }
        return out;
    }

    private static Map<String, Object> reject(String code, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("error", "invalid_parameters");
        error.put("code", code);
        error.put("message", message);
        error.put("tool", "resolve_symbol");
        return error;
    }

    private static String string(Map<String, Object> values, String key) {
        Object value = values.get(key);
        return value == null ? null : String.valueOf(value).trim();
    }

    private static Integer integerOrNull(Map<String, Object> values, String key) {
        Object value = values.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }
}
