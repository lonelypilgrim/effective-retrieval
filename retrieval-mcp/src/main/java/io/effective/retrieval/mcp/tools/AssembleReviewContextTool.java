package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.ReviewExecution;
import io.effective.retrieval.core.api.model.review.ReviewFragment;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.core.runtime.review.ReviewPacketWire;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Feature 212 (RC1a) + 213 (RC1b): the {@code assemble_review_context} MCP tool — deterministic, no-LLM,
 * evidence-backed review packet for one or more targets, shaped by a reviewer role. Implements
 * {@code code-reviewer} (212) and {@code test-reviewer} (213, coverage + uncoveredCallees) in packet-only
 * mode; {@code architecture-reviewer} returns a {@code role.not_available} diagnostic (RC2).
 * Delegates to the SHARED service path (the same {@code review-context} CLI command uses) and maps
 * the bounded {@link ReviewPacket} to the JSON payload declared by {@code assemble_review_context.schema.json}.
 */
public class AssembleReviewContextTool {

    static final int MAX_RESPONSE_SIZE = 262_144;

    private static final String DESCRIPTION =
            "Assemble one bounded, evidence-backed review packet (structure, neighborhood, coverage, "
            + "uncovered callees, architecture) for targets, shaped by a reviewer role: code-reviewer, "
            + "test-reviewer, or architecture-reviewer.";

    /** Lossless manual prose surfaced via get_tool_docs (Feature 199 catalog drift guard). */
    public static final String MANUAL =
            "Experimental testReferences on explicit production classes identify test types only. Each item carries "
            + "a source witness and a local test owner, never a run hint or proof of a call. Merge itemsDefaults into "
            + "each item before reading it. A partial or absent section is inconclusive. "
            + "Deterministic, no-LLM, evidence-backed REVIEW packet for one or more targets, shaped by a "
            + "reviewer role. Implements role=code-reviewer, role=test-reviewer, and role=architecture-reviewer "
            + "in packet-only mode (NO network, NO model). Resolves each target (kind artifactId|path|name) to a "
            + "stable artifact id, honest about ambiguity (multi-hit name/path -> resolution=ambiguous with a "
            + "capped candidate list, NEVER an arbitrary pick) and misses (resolution=unresolved); the packet "
            + "still returns for whatever resolved. The code-reviewer packet carries, per resolved target: the "
            + "structure (members), the neighborhood (callers/callees with confidence + file:line), the "
            + "reverse-impact radius, and the feature-207 covering tests. The test-reviewer packet centers "
            + "coverage: the feature-207 member-union covering tests PLUS uncoveredCallees (the target's callees "
            + "with no call-evidence test). Feature 334: EVERY covering test states how it covers - "
            + "evidenceKind=call-evidence (the test reaches the code) or naming-only (a FooTest->Foo name match: "
            + "a lead, not verification) - call-evidence entries are listed first and are dropped last of the target's own lists "
            + "under budget pressure, and the section's callEvidenceCount/namingOnlyCount come from the coverage "
            + "view itself, so they stay truthful even when the list is trimmed away. The architecture-reviewer "
            + "packet carries flag-and-explain facts: the "
            + "target's module, MODULE-level Martin instability I=Ce/(Ca+Ce), module dependency-cycle membership "
            + "(+ bounded cyclePath), a structural hub signal, AND deterministic claimChecks that fact-check "
            + "structured/designDoc architecture claims (depends-only-on | no-cycle | lives-in-layer) against "
            + "the graph as confirmed|refuted|unverifiable with evidence. Every item is stamped with file:line "
            + "evidence and a confidence label. "
            + "Envelope: meta (always) + deterministic (always; provenance=deterministic, generation-keyed, "
            + "byte-reproducible) + an OPTIONAL advisory zone. Feature 216: execution.mode=advisory runs an "
            + "OFF-BY-DEFAULT local-LLM executor (only when the retrieval-review-llm module is present AND "
            + "pluginSettings.review-llm.enabled) over the same packet and appends a NON-AUTHORITATIVE advisory "
            + "zone (provenance=llm-advisory) whose every cited artifact ID is verified against the graph "
            + "(grounding=VERIFIED|PARTIAL|UNRESOLVED; policy annotate-and-downgrade default / reject) + a "
            + "verifierReport; it NEVER mutates the deterministic zone and degrades to packet-only + an "
            + "execution.degraded_packet_only (or execution.executor_unavailable) diagnostic when no enabled "
            + "executor is configured. The advisory key is ABSENT in packet-only mode (byte parity). "
            + "Feature 218: on the advisory path ER ALSO auto-retrieves bounded REAL source bodies for "
            + "high-signal members (the target's own members + uncoveredCallees + smell-flagged) into a "
            + "fragments section (deterministic, byte-budgeted with truncated/omittedCount/followupHandle); the "
            + "SAME list is fed to the executor, and the fragments key is ABSENT in packet-only mode (byte "
            + "parity preserved). An unrecognized role returns a role.not_available diagnostic. smells "
            + "requested with no detector -> empty section + smells.detector_unavailable diagnostic. Mints NO "
            + "new facts/links and calls NO LLM in packet-only mode; raw source bodies appear ONLY in the "
            + "advisory-path fragments section. Every list is bounded "
            + "(truncated/omittedCount/section-disambiguated followupHandle + cursor); no silent drops.";

    private final McpRetrievalFacade facade;

    public AssembleReviewContextTool() {
        this.facade = null;
    }

    public AssembleReviewContextTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "assemble_review_context";
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("assemble_review_context", DESCRIPTION,
                "mcp/tools/assemble_review_context.schema.json",
                "mcp/tools/assemble_review_context.schema.json",
                MAX_RESPONSE_SIZE, "FAST", List.of(),
                List.of("review-context", "mcp-bounded-response"), "SUPPORTED", "");
    }

    public Map<String, Object> handle(Map<String, Object> input) {
        if (facade == null) {
            throw new IllegalStateException("AssembleReviewContextTool requires a retrieval facade");
        }
        Map<String, Object> values = input == null ? Map.of() : input;
        String role = string(values, "role", "");
        List<ReviewTarget> targets = parseTargets(values.get("targets"));
        List<ReviewFragment> fragments = parseFragments(values.get("fragments"));
        ReviewControls controls = parseControls(values.get("controls"));
        ReviewExecution execution = parseExecution(values.get("execution"));
        String cursor = string(values, "cursor", null);
        String projectRoot = string(values, "projectRoot", "");
        List<io.effective.retrieval.core.api.model.review.ClaimInput> claims = parseClaims(values.get("claims"));

        ReviewPacket packet = facade.assembleReviewContext(role, targets, fragments, controls, execution,
                cursor, projectRoot.isBlank() ? null : Path.of(projectRoot), claims);
        return toPayload(packet, facade.edgeTypeRegistry());
    }

    /** Maps the bounded packet to the JSON output payload via the ONE canonical wire projection. */
    public static Map<String, Object> toPayload(ReviewPacket packet) {
        return ReviewPacketWire.toWire(packet);
    }

    /** Feature 339 — as above, with the registry supplying the completeness block's posture. */
    public static Map<String, Object> toPayload(ReviewPacket packet,
            io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry registry) {
        return ReviewPacketWire.toWire(packet, registry);
    }

    @SuppressWarnings("unchecked")
    private static List<ReviewTarget> parseTargets(Object raw) {
        List<ReviewTarget> out = new ArrayList<>();
        if (!(raw instanceof List<?> list)) {
            return out;
        }
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> m)) {
                continue;
            }
            String ref = str(m.get("ref"));
            TargetKind kind = TargetKind.fromToken(str(m.get("kind"))).orElse(null);
            if (kind == null) {
                continue;
            }
            out.add(new ReviewTarget(ref, kind));
        }
        return out;
    }

    private static List<io.effective.retrieval.core.api.model.review.ClaimInput> parseClaims(Object raw) {
        List<io.effective.retrieval.core.api.model.review.ClaimInput> out = new ArrayList<>();
        if (!(raw instanceof List<?> list)) {
            return out;
        }
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> m)) {
                continue;
            }
            io.effective.retrieval.core.api.model.review.ClaimType type =
                    io.effective.retrieval.core.api.model.review.ClaimType.fromToken(str(m.get("type")))
                            .orElse(null);
            if (type == null) {
                continue;
            }
            // subject: {ref, kind} (kind defaults to artifactId).
            String ref;
            TargetKind kind = TargetKind.ARTIFACT_ID;
            Object subj = m.get("subject");
            if (subj instanceof Map<?, ?> sm) {
                ref = str(sm.get("ref"));
                kind = TargetKind.fromToken(str(sm.get("kind"))).orElse(TargetKind.ARTIFACT_ID);
            } else {
                ref = str(subj);
            }
            if (ref.isBlank()) {
                continue;
            }
            out.add(new io.effective.retrieval.core.api.model.review.ClaimInput(type,
                    new ReviewTarget(ref, kind), str(m.get("value"))));
        }
        return out;
    }

    private static List<ReviewFragment> parseFragments(Object raw) {
        List<ReviewFragment> out = new ArrayList<>();
        if (!(raw instanceof List<?> list)) {
            return out;
        }
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> m)) {
                continue;
            }
            out.add(new ReviewFragment(str(m.get("fragmentId")), str(m.get("type")), str(m.get("mapsTo")),
                    str(m.get("path")), str(m.get("lines")), str(m.get("language")), str(m.get("text"))));
        }
        return out;
    }

    private static ReviewControls parseControls(Object raw) {
        if (!(raw instanceof Map<?, ?> m)) {
            return ReviewControls.defaults();
        }
        List<String> include = new ArrayList<>();
        if (m.get("include") instanceof List<?> incl) {
            for (Object o : incl) {
                if (o != null) {
                    include.add(String.valueOf(o));
                }
            }
        }
        int hops = intOr(m.get("neighborhoodHops"), ReviewControls.DEFAULT_NEIGHBORHOOD_HOPS);
        Confidence minConfidence = confidenceOr(m.get("minConfidence"), Confidence.INFERRED);
        int maxContextItems = intOr(m.get("maxContextItems"), ReviewControls.DEFAULT_MAX_CONTEXT_ITEMS);
        int maxResponseSize = intOr(m.get("maxResponseSize"), ReviewControls.DEFAULT_MAX_RESPONSE_SIZE);
        return new ReviewControls(include, hops, minConfidence, maxContextItems, maxResponseSize,
                ReviewControls.DEFAULT_PER_SECTION_CAP);
    }

    private static ReviewExecution parseExecution(Object raw) {
        if (!(raw instanceof Map<?, ?> m)) {
            return ReviewExecution.defaults();
        }
        List<String> dimensions = new ArrayList<>();
        if (m.get("dimensions") instanceof List<?> dims) {
            for (Object o : dims) {
                if (o != null) {
                    dimensions.add(String.valueOf(o));
                }
            }
        }
        return new ReviewExecution(str(m.get("mode")), str(m.get("backend")), dimensions,
                str(m.get("policy")));
    }

    private static Confidence confidenceOr(Object value, Confidence fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return Confidence.valueOf(String.valueOf(value).trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }

    private static int intOr(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String string(Map<String, Object> values, String key, String fallback) {
        Object value = values.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            return fallback;
        }
        return String.valueOf(value).trim();
    }
}
