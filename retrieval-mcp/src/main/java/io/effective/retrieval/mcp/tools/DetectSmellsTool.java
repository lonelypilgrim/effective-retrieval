package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.smell.DetectSmellsResult;
import io.effective.retrieval.core.api.model.smell.SmellEvidence;
import io.effective.retrieval.core.api.model.smell.SmellFinding;
import io.effective.retrieval.core.runtime.smells.DetectSmellsRequest;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Feature 236: the {@code detect_smells} MCP tool — a bounded, deterministic project-wide (or scoped) scan
 * for the dependency-structure smell family ({@code dependency.cycle}/{@code dependency.hub}/
 * {@code dependency.unstable}) over one pinned graph snapshot. Thin renderer over the SHARED
 * {@code RetrievalService.detectSmells} path (the CLI {@code smells} command uses the same service +
 * the same {@link #toPayload} mapping — constitution rule 5 parity).
 *
 * <p>Advanced tier only. Bounded: top-K {@code maxFindings} + honest {@code omittedCount} + a deterministic
 * continuation {@code cursor} (silent truncation forbidden). {@code snapshot==null} →
 * {@code detect_smells.not_indexed}; loaded-but-empty → honest empty success (status ok, zero findings).
 */
public class DetectSmellsTool {

    public static final int MAX_RESPONSE_SIZE = 65_536;

    private static final String DESCRIPTION =
            "Scan the graph for structural smells: dependency cycles, hubs, unstable modules.";

    public static final String MANUAL =
            "Deterministic, bounded, offline structural-smell scan over the indexed graph - answers 'what's "
            + "structurally wrong here?' in ONE call. Three dependency-structure kinds: dependency.cycle (per "
            + "cyclic Maven module; structural cycle-path evidence + cycleSize/truncated metrics; severity "
            + "warning), dependency.hub (per top-by-degree artifact; fanIn/fanOut metrics; severity info - a "
            + "coupling attention hint, NOT a defect), and dependency.unstable (the relative top-K most "
            + "UNSTABLE modules among those that are DEPENDED UPON (afferent>=1), by Martin instability "
            + "I=Ce/(Ca+Ce); metrics carry instability + selectionRule/rankPosition/candidateCount/k so an "
            + "agent can judge representativeness - NOT a magic absolute cutoff; ties broken by module id). "
            + "Each finding carries a stable smellId (kind + sorted subjects), typed evidence (source "
            + "path/1-based-lines where available, else an explicit structural marker that SAYS it has no "
            + "single source line), worst-of confidence, a deterministic templated explanation, and followUp "
            + "handles (impact/get_artifact/describe_artifact_structure). Inputs: smellKinds (filter), scope "
            + "(whole-project | artifactId:<id> | module:<path>), maxFindings (top-K, default 50), "
            + "minConfidence (floor), cursor (continuation). Deterministic ordering: kind precedence "
            + "cycle->unstable->hub, then severityBand DESC, then smellId ASC. BOUNDED + HONEST: top-K per "
            + "page with an exact omittedCount + a continuation cursor (never a silent drop). snapshot==null "
            + "-> detect_smells.not_indexed; a loaded-but-empty index is an honest empty success (status ok, "
            + "zero findings), NOT not_indexed. Increment 3 (feature 268) adds three more kinds: "
            + "coverage.untested-impact (a java.class/java.method whose reverse-impact count >= 25 AND that NO "
            + "test reaches by CALL EVIDENCE - a naming-only FooTest->Foo match is a lead, not verification, "
            + "and does NOT silence the finding (feature 334); metrics impactCount/callEvidenceTests/"
            + "namingOnlyTests/coveringTests/coveringTestsTruncated/threshold, where callEvidenceTests is "
            + "always 0 on a finding, namingOnlyTests tells you how many name-matched tests exist to go "
            + "and look at, and coveringTestsTruncated=true means those counts are LOWER BOUNDS because "
            + "the coverage view's entry cap fired - ask get_test_coverage for the complete set; "
            + "severity warning), link.dangling "
            + "(dropped cross-references of a link type that OPTED IN via reportWhenDropped; one finding per "
            + "(source, linkType) with sorted droppedTargetIds + droppedCount + droppedTargetIdsTruncated; "
            + "severity warning; diagnostics detect_smells.dangling.no_opt_in / .dropped_set_unavailable), and "
            + "artifact.orphan (a zero-inbound node that is neither a registered entrypoint kind nor role.entry; "
            + "severity info). Increment 3 also makes scope=artifactId:<java.class|java.method> ROLL UP member + "
            + "module-neighborhood findings, so 'is THIS class smelly?' is answerable. "
            + "MCP pages also obey a 65,536-byte limit: a delivery cut preserves complete findings and "
            + "resumes at nextCursor with the same scan controls. An indivisible finding or envelope returns "
            + "detect_smells.delivery_refused, not an empty scan. Use CLI smells with the same controls "
            + "to avoid the MCP byte cap (count paging remains). This tool does not support MADD deferral.";

    /** The 176 unknown-param rejection seam: the tool's exact known-key set. */
    static final Set<String> KNOWN_KEYS = Set.of(
            "smellKinds", "scope", "maxFindings", "minConfidence", "cursor", "deliveryPolicy");

    private final McpRetrievalFacade facade;

    public DetectSmellsTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "detect_smells";
    }

    public static List<String> documentationRefs() {
        return List.of("detect-smells", "mcp-bounded-response");
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("detect_smells", DESCRIPTION,
                "mcp/tools/detect_smells.schema.json", "mcp/tools/detect_smells.schema.json",
                MAX_RESPONSE_SIZE, "FAST", List.of(), documentationRefs(), "SUPPORTED", "");
    }

    public Map<String, Object> handle(Map<String, Object> input) {
        Map<String, Object> values = input == null ? Map.of() : input;
        // Feature 266 (US3): unknown-parameter rejection is now owned by the CENTRAL seam in
        // McpServerMain.callTool; the inline loop was removed to converge onto one helper.
        return toPayload(facade.detectSmells(toRequest(values)));
    }

    /** Map raw tool arguments to the shared request (smellKinds CSV-or-array; maxFindings/minConfidence parsed). */
    public static DetectSmellsRequest toRequest(Map<String, Object> values) {
        return new DetectSmellsRequest(
                string(values, "scope"),
                smellKinds(values.get("smellKinds")),
                integerOrNull(values, "maxFindings"),
                confidence(string(values, "minConfidence")),
                string(values, "cursor"));
    }

    private static Set<String> smellKinds(Object raw) {
        Set<String> kinds = new LinkedHashSet<>();
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                if (o != null && !String.valueOf(o).isBlank()) {
                    kinds.add(String.valueOf(o).trim());
                }
            }
        } else if (raw != null && !String.valueOf(raw).isBlank()) {
            for (String part : String.valueOf(raw).split(",")) {
                if (!part.isBlank()) {
                    kinds.add(part.trim());
                }
            }
        }
        return kinds;
    }

    private static Confidence confidence(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Confidence.valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null; // unknown floor → no floor (honest; never silently drops everything).
        }
    }

    /**
     * The deterministic JSON payload for {@code detect_smells}. ALWAYS emits the full direct-branch required
     * key set; insertion-ordered maps only (byte determinism); conditional keys (omittedCount/nextCursor)
     * omitted when not applicable (no null-stuffing).
     */
    public static Map<String, Object> toPayload(DetectSmellsResult result) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", result.status());
        payload.put("generationId", result.generationId());
        payload.put("graphGenerationId", result.graphGenerationId());
        payload.put("freshness", result.freshness());
        payload.put("scopeEcho", result.scopeEcho());
        payload.put("findings", findingsPayload(result.findings()));
        payload.put("findingsCount", result.findingsCount());
        if (result.omittedCount() > 0) {
            payload.put("omittedCount", result.omittedCount());
        }
        if (result.nextCursor() != null) {
            payload.put("nextCursor", result.nextCursor());
        }
        payload.put("diagnostics", diagnosticsPayload(result.diagnostics()));
        Map<String, Object> confidence = new LinkedHashMap<>();
        confidence.put("highest", result.responseConfidence() == null
                || result.responseConfidence().highest() == null
                ? null : result.responseConfidence().highest().name());
        confidence.put("lowest", result.responseConfidence() == null
                || result.responseConfidence().lowest() == null
                ? null : result.responseConfidence().lowest().name());
        confidence.put("countsByBand", result.responseConfidence() == null
                ? Map.of() : result.responseConfidence().countsByBand());
        payload.put("responseConfidence", confidence);
        return payload;
    }

    private static List<Map<String, Object>> findingsPayload(List<SmellFinding> findings) {
        List<Map<String, Object>> out = new ArrayList<>(findings.size());
        for (SmellFinding f : findings) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("smellId", f.smellId());
            m.put("smellKind", f.smellKind());
            m.put("subjects", f.subjects());
            m.put("evidence", evidencePayload(f.evidence()));
            m.put("metrics", f.metrics());
            m.put("confidence", f.confidence() == null ? null : f.confidence().name());
            m.put("severityBand", f.severityBand());
            m.put("explanation", f.explanation());
            m.put("followUp", f.followUp());
            out.add(m);
        }
        return out;
    }

    private static List<Map<String, Object>> evidencePayload(List<SmellEvidence> evidence) {
        List<Map<String, Object>> out = new ArrayList<>(evidence.size());
        for (SmellEvidence ev : evidence) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("structural", ev.structural());
            if (ev.structural()) {
                m.put("detail", ev.detail());
            } else {
                m.put("path", ev.path());
                m.put("lineStart", ev.lineStart());
                m.put("lineEnd", ev.lineEnd());
            }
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

    private static Integer integerOrNull(Map<String, Object> values, String key) {
        Object value = values.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null || String.valueOf(value).isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
