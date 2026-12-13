package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidence;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Feature 086: the {@code assemble_fix_context} MCP tool — deterministic, no-LLM, evidence-backed
 * change-context for ONE {@code java.method}. Delegates to the SHARED fix-context service (the same path the
 * CLI {@code fix-context} command uses) and maps the bounded {@link FixContextPacket} to the JSON payload
 * declared by {@code assemble_fix_context.schema.json}.
 *
 * <p>Bounded by construction: every list is capped + carries {@code truncated}/{@code omittedCount}/a
 * section-disambiguated {@code followupHandle}; the uncertainty scalar counts stay full; there is NO full
 * dump and NO raw source body. Returns {@code fix_context.unsupported_subject_kind} for a non-java.method
 * subject and {@code fix_context.not_indexed} when nothing is bound/indexed or the subject is unknown.
 */
public class AssembleFixContextTool {
    static final int MAX_RESPONSE_SIZE = 262_144;
    // Feature 177 (FR-001): slim served description; lossless prose preserved in MANUAL (FR-010/FIX 1).
    private static final String DESCRIPTION =
            "Assemble one bounded change-context packet for a single java.method: its callers, callees, "
            + "covering tests, and evidence.";

    public static final String MANUAL =
            "Deterministic, no-LLM, evidence-backed change-context for ONE java.method. Composes "
            + "already-persisted graph edges + read models into one BOUNDED packet: the subject (id/name/"
            + "qualifiedName/kind/containingTypeId + source evidence + confidence), the callers (incoming "
            + "`calls`) and callees (outgoing `calls`) - each with a DISTINCT confidence band "
            + "(EXACT|INFERRED|HEURISTIC) AND resolutionStrategy (exact-member|single-implementor-interface|"
            + "declaring-class-fallback|unknown) + candidateCount + interfaceCoverage, the covering tests "
            + "(delegated to the feature-118 test-coverage read model; call-evidence before naming-only) + "
            + "coverageGap, likelyChangeFiles (subject+callees) and doNotTouchFiles (containing-type+callers), "
            + "and an uncertainty summary of four scalar counts (codes is the deliberate v1 honest-empty list). "
            + "Mints NO new facts/links, re-runs NO resolver, calls NO LLM, emits NO raw source bodies. Every "
            + "list is capped (truncated/omittedCount/section-disambiguated followupHandle); scalar counts stay "
            + "full. Returns fix_context.unsupported_subject_kind for a non-java.method subject and "
            + "fix_context.not_indexed when nothing is bound/indexed or the subject is unknown. On an ok packet "
            + "it also carries a deterministic, integer, rule-weighted `risk` block: four disjoint sub-scores "
            + "(testGap/blastRadius/dataRisk/uncertainty), each banded low/medium/high with reason codes + a "
            + "missingEvidence honesty list, plus an overall band, a dominantAxis, echoed weights, a mandatory "
            + "basis disclaimer, and a configWarnings channel. The bands ORDER REVIEW ATTENTION; they are NOT a "
            + "verdict (never 'safe'/'unsafe'/'writes the DB').";

    private final McpRetrievalFacade facade;

    public AssembleFixContextTool() {
        this.facade = null;
    }

    public AssembleFixContextTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "assemble_fix_context";
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("assemble_fix_context", DESCRIPTION,
                "mcp/tools/assemble_fix_context.schema.json", "mcp/tools/assemble_fix_context.schema.json",
                MAX_RESPONSE_SIZE, "FAST", List.of(),
                List.of("fix-context", "mcp-bounded-response"), "SUPPORTED", "");
    }

    /** Feature 168: zero/negative token budget rejection (boundary at exactly 0 and any negative value). */
    public static final String STATUS_INVALID_TOKEN_BUDGET = "validation.invalid_token_budget";
    public static final String INVALID_TOKEN_BUDGET_HINT =
            "tokenBudget must be a positive integer; omit it (no budget — the full evolved packet) or pass a "
            + "value >= 1. The guarantee is on BYTES (serialized bytes <= tokenBudget*4), not tokens.";

    public Map<String, Object> handle(Map<String, Object> input) {
        if (facade == null) {
            throw new IllegalStateException("AssembleFixContextTool requires a retrieval facade");
        }
        Map<String, Object> values = input == null ? Map.of() : input;
        // Feature 179 (US5/FR-038): STANDARD (the single default) is a documented NO-OP for
        // assemble_fix_context, but an UNKNOWN detailLevel VALUE is rejected (no silent fallback).
        // Absent-arg behavior is byte-identical to the legacy projection no-op (parse-to-validate only).
        io.effective.retrieval.core.api.model.DetailLevel.parse(string(values, "detailLevel", null));
        // Feature 176 (FR-013): canonical camelCase only; snake_case aliases removed.
        String subjectId = string(values, "artifactId", "");
        String projectRoot = string(values, "projectRoot", "");

        // Feature 168 — optional tokenBudget + intent (snake_case alias removed in 176).
        Integer tokenBudget = integer(values, "tokenBudget");
        if (tokenBudget != null && tokenBudget <= 0) {
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("status", STATUS_INVALID_TOKEN_BUDGET);
            error.put("recoveryHint", INVALID_TOKEN_BUDGET_HINT);
            return error;
        }
        io.effective.retrieval.core.runtime.fixcontext.Intent intent =
                io.effective.retrieval.core.runtime.fixcontext.Intent.parse(string(values, "intent", null));

        FixContextPacket packet = projectRoot.isBlank()
                ? facade.assembleFixContext(subjectId, tokenBudget, intent)
                : facade.assembleFixContext(subjectId, tokenBudget, intent, Path.of(projectRoot));
        return toPayload(packet);
    }

    /** Parse an integer input (canonical camelCase only); null when absent/blank/non-numeric. */
    private static Integer integer(Map<String, Object> values, String camel) {
        Object value = values.get(camel);
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        String s = String.valueOf(value).trim();
        if (s.isEmpty()) {
            return null;
        }
        try {
            return Integer.valueOf(s);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /**
     * Maps the bounded read-model value to the JSON output payload (assemble_fix_context.schema.json).
     *
     * <p>Feature 168 (C1) — delegates to the ONE canonical wire projection {@link ChangePacketWire#toWire}
     * (in core-runtime), the SAME projection the {@link ChangePacketReadModel} packer sizes the budget
     * against. So the bytes MEASURED by the packer (and stamped into {@code serializedByteSize}) are EXACTLY
     * the bytes EMITTED here — measured == emitted, by construction (a single code path; no second shape).
     */
    public static Map<String, Object> toPayload(FixContextPacket packet) {
        return io.effective.retrieval.core.runtime.fixcontext.ChangePacketWire.toWire(packet);
    }

    /**
     * Feature 156 (FR-009/FR-014) — the shared {@link PackingEvidence} payload mapping, rendered identically by
     * the three tools + the CLI. {@code minKeptScore}/{@code maxDroppedScore} are OMITTED when null (degenerate
     * {@code "none"} basis). {@code topDropped} is the bounded sample of {id, score}.
     */
    public static Map<String, Object> packingEvidencePayload(PackingEvidence ev) {
        return io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidencePayload.toPayload(ev);
    }

    private static String string(Map<String, Object> values, String key, String fallback) {
        Object value = values.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            return fallback;
        }
        return String.valueOf(value).trim();
    }
}
