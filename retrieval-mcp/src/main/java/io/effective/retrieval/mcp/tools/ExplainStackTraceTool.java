package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.stacktrace.FrameResolution;
import io.effective.retrieval.core.runtime.stacktrace.ParsedTrace;
import io.effective.retrieval.core.runtime.stacktrace.Recommendation;
import io.effective.retrieval.core.runtime.stacktrace.StackFrame;
import io.effective.retrieval.core.runtime.stacktrace.StackTraceExplainResult;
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
 * Feature 193: the {@code explain_stack_trace} MCP tool — deterministic per-frame resolution of a
 * raw Java stack trace against the pinned snapshot + the deterministic "where to start"
 * recommendation. Thin renderer over the SHARED {@code RetrievalService.explainStackTrace} path
 * (the CLI {@code explain-stack-trace} command uses the same service + the same {@link #toPayload}
 * mapping — constitution V parity).
 *
 * <p>Advanced tier only. The descriptor PINS {@code maxResponseSize = 65536} so the MADD effective
 * auto-defer threshold is {@code min(65536/2, 32768) = 32768}; the tool is a MADD allow-list
 * member with a candidateStats branch and {@code frames} as the sliceable top-level section.
 */
public class ExplainStackTraceTool {
    /** FR-031 pin — min(65536/2, 32768) = 32768 effective auto-defer threshold. */
    public static final int MAX_RESPONSE_SIZE = 65_536;

    // Feature 177 conventions: slim served description; lossless rich prose in MANUAL via get_tool_docs.
    private static final String DESCRIPTION =
            "Parse a raw Java stack trace and deterministically resolve every frame against the "
                    + "indexed artifacts, with a deterministic where-to-start recommendation.";

    public static final String MANUAL =
            "Deterministic stack-trace ingester - paste a production Java stack trace and get every frame "
            + "classified and resolved against the EXISTING index in ONE bounded call (no LLM, one pinned "
            + "snapshot, read-only). INPUT: stackTrace text, capped at 65536 bytes AND 300 frames "
            + "(whichever first; the prefix is parsed and parseStats.truncation discloses the cap kind, "
            + "raw size, and parsed counts). Grammar v1 handles: multi-cause 'Caused by:' chains at any "
            + "depth, 'Suppressed:' blocks, '... N more' elisions, concatenated traces (new depth-0 "
            + "sections), JDK9+ classloader/module prefixes in class position (java.base/..., app//..., "
            + "loader/mod@ver/...), inner classes (pkg.Foo$Bar -> pkg.Foo.Bar), <init>/<clinit>, lambda "
            + "frames (lambda$bar$0 resolves the enclosing method; $$Lambda/0x... classes classify "
            + "synthetic), $Proxy/CGLIB synthetics, Native Method/Unknown Source refs, log-prefixed lines "
            + "(first-anchor rule), and log-framework suffixes; unrecognizable lines are recorded "
            + "unparsed, never dropped. RESOLUTION ladder per frame: exact (unique class+member match, or "
            + "the frame line falls inside exactly one overload's EXACT evidence range, inclusive), "
            + "ambiguous_overload (>=2 candidates the line cannot single out - ALL candidates returned, "
            + "sorted by artifactId, NEVER a guessed winner), class_only (type artifact only - any of the "
            + "five Java type kinds), unmapped with a pinned reason ladder: synthetic > jdk (pinned JDK "
            + "namespaces incl. the genuinely-JDK javax subset only - javax.persistence/servlet etc. are "
            + "NOT jdk) > not_indexed (package project-owned via the packageName field but class absent) > "
            + "third_party. The unmappedSummary counts always equal the per-frame statuses. "
            + "RECOMMENDATION (pinned total order): status priority exact > ambiguous_overload > "
            + "class_only, then deepest 'Caused by:' cause first (an all-library deepest cause is skipped "
            + "- the project WRAPPING frame wins), suppressed sections last, topmost frame first; a "
            + "single winner carries evidence + a suggested assemble_fix_context call, an ambiguous winner "
            + "carries candidates and NO call, and when nothing project-owned resolves the status is the "
            + "honest no_project_frame_resolved. ERRORS: empty input -> explain_stack_trace.invalid_input "
            + "(distinct from a zero-frame success); unbound/unindexed -> explain_stack_trace.not_indexed "
            + "with the standing binding diagnosis. Bounded: over-threshold responses defer via MADD "
            + "(status=deferred + resultHandle; fetch full/section('frames')/summary via read_cached_result).";

    /** The 176 unknown-param rejection seam: the tool's exact known-key set. */
    static final Set<String> KNOWN_KEYS = Set.of("stackTrace", "deliveryPolicy");

    private final McpRetrievalFacade facade;

    public ExplainStackTraceTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "explain_stack_trace";
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("explain_stack_trace", DESCRIPTION,
                "mcp/tools/explain_stack_trace.schema.json", "mcp/tools/explain_stack_trace.schema.json",
                MAX_RESPONSE_SIZE, "FAST", List.of(),
                List.of("explain-stack-trace", "mcp-bounded-response"), "SUPPORTED", "");
    }

    public Map<String, Object> handle(Map<String, Object> input) {
        Map<String, Object> values = input == null ? Map.of() : input;
        // Feature 266 (US3): unknown-parameter rejection is now owned by the CENTRAL seam in
        // McpServerMain.callTool; the inline loop was removed to converge onto one helper.
        Object stackTrace = values.get("stackTrace");
        return toPayload(facade.explainStackTrace(stackTrace == null ? null : String.valueOf(stackTrace)));
    }

    /**
     * Maps the canonical result to the JSON payload declared by
     * {@code explain_stack_trace.schema.json} (direct oneOf branch). Every RESULT envelope —
     * {@code ok}, {@code not_indexed}, and {@code invalid_input} all flow through here — emits the
     * full required-key set, so it validates against branch 0 (and never branch 1: {@code status}
     * is never the string {@code "deferred"}). The unknown-parameter rejection in {@code handle}
     * bypasses this method and returns the house {@code {error,message,tool}} shape instead
     * (matching the surface-wide unknown-param pattern), which matches neither oneOf branch.
     * Insertion-ordered maps only (byte determinism, FR-030). The shared {@code ResponseJson}
     * Rule 1 may drop EMPTY arrays at serialization time per the house absent≡empty convention.
     */
    public static Map<String, Object> toPayload(StackTraceExplainResult result) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", result.status());
        payload.put("generationId", result.generationId());
        payload.put("graphGenerationId", result.graphGenerationId());
        payload.put("freshness", result.freshness());
        payload.put("exceptionChain", sectionsPayload(result.trace().sections()));
        payload.put("frames", framesPayload(result.trace().frames(), result.resolutions()));
        payload.put("recommendation", recommendationPayload(result.recommendation()));
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("jdk", result.unmappedSummary().jdk());
        summary.put("third_party", result.unmappedSummary().thirdParty());
        summary.put("synthetic", result.unmappedSummary().synthetic());
        summary.put("not_indexed", result.unmappedSummary().notIndexed());
        summary.put("total", result.unmappedSummary().total());
        payload.put("unmappedSummary", summary);
        payload.put("parseStats", parseStatsPayload(result.trace().parseStats()));
        payload.put("diagnostics", diagnosticsPayload(result.diagnostics()));
        return payload;
    }

    private static List<Map<String, Object>> sectionsPayload(List<ParsedTrace.ExceptionSection> sections) {
        List<Map<String, Object>> out = new ArrayList<>(sections.size());
        for (ParsedTrace.ExceptionSection section : sections) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("index", section.index());
            if (section.headerType() != null) {
                m.put("headerType", section.headerType());
            }
            if (section.headerMessage() != null) {
                m.put("headerMessage", section.headerMessage());
            }
            m.put("depth", section.depth());
            if (section.suppressed()) {
                m.put("suppressed", true);
            }
            if (section.parentSection() != null) {
                m.put("parentSection", section.parentSection());
            }
            m.put("frameIndexes", section.frameIndexes());
            if (!section.elisions().isEmpty()) {
                List<Map<String, Object>> elisions = new ArrayList<>();
                for (ParsedTrace.ElisionMarker marker : section.elisions()) {
                    elisions.add(Map.of("count", marker.count()));
                }
                m.put("elisions", elisions);
            }
            out.add(m);
        }
        return out;
    }

    private static List<Map<String, Object>> framesPayload(List<StackFrame> frames,
                                                           List<FrameResolution> resolutions) {
        List<Map<String, Object>> out = new ArrayList<>(frames.size());
        for (int i = 0; i < frames.size(); i++) {
            StackFrame frame = frames.get(i);
            FrameResolution resolution = resolutions.get(i);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("frameIndex", frame.frameIndex());
            m.put("rawLine", frame.rawLine());
            m.put("sectionIndex", frame.sectionIndex());
            m.put("classFqn", frame.normalizedClassFqn());
            if (!frame.rawClassFqn().equals(frame.normalizedClassFqn())) {
                m.put("rawClassFqn", frame.rawClassFqn());
            }
            m.put("member", frame.rawMember());
            if (frame.resolutionMember() != null
                    && !frame.resolutionMember().equals(frame.rawMember())) {
                m.put("resolutionMember", frame.resolutionMember());
            }
            m.put("memberKind", frame.memberKind().name().toLowerCase(Locale.ROOT));
            if (frame.syntheticClass()) {
                m.put("syntheticClass", true);
            }
            if (frame.sourceFile() != null) {
                m.put("sourceFile", frame.sourceFile());
            }
            if (frame.line() != null) {
                m.put("line", frame.line());
            }
            m.put("status", resolution.status());
            m.put("confidence", resolution.confidence());
            if (resolution.artifactId() != null) {
                m.put("artifactId", resolution.artifactId());
            }
            if (resolution.qualifiedName() != null) {
                m.put("qualifiedName", resolution.qualifiedName());
            }
            if (resolution.evidence() != null) {
                m.put("evidence", evidencePayload(resolution.evidence()));
            }
            if (resolution.candidates() != null) {
                m.put("candidates", candidatesPayload(resolution.candidates()));
            }
            if (resolution.unmappedReason() != null) {
                m.put("unmappedReason", resolution.unmappedReason());
            }
            out.add(m);
        }
        return out;
    }

    private static Map<String, Object> recommendationPayload(Recommendation recommendation) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", recommendation.status());
        if (recommendation.frameIndex() != null) {
            m.put("frameIndex", recommendation.frameIndex());
        }
        if (recommendation.sectionIndex() != null) {
            m.put("sectionIndex", recommendation.sectionIndex());
        }
        if (recommendation.artifactId() != null) {
            m.put("artifactId", recommendation.artifactId());
        }
        if (recommendation.qualifiedName() != null) {
            m.put("qualifiedName", recommendation.qualifiedName());
        }
        if (recommendation.evidence() != null) {
            m.put("evidence", evidencePayload(recommendation.evidence()));
        }
        if (recommendation.confidence() != null) {
            m.put("confidence", recommendation.confidence());
        }
        if (recommendation.candidates() != null) {
            m.put("candidates", candidatesPayload(recommendation.candidates()));
        }
        m.put("reason", recommendation.reason());
        if (recommendation.suggestedCall() != null) {
            Map<String, Object> call = new LinkedHashMap<>();
            call.put("tool", recommendation.suggestedCall().tool());
            Map<String, Object> arguments = new LinkedHashMap<>();
            arguments.put("artifactId", recommendation.suggestedCall().artifactId());
            call.put("arguments", arguments);
            m.put("suggestedCall", call);
        }
        return m;
    }

    private static Map<String, Object> parseStatsPayload(ParsedTrace.ParseStats stats) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("inputLines", stats.inputLines());
        m.put("parsedFrames", stats.parsedFrames());
        m.put("sections", stats.sections());
        m.put("elisions", stats.elisions());
        m.put("unparsedLines", stats.unparsedLines());
        if (!stats.unparsed().isEmpty()) {
            List<Map<String, Object>> unparsed = new ArrayList<>();
            for (ParsedTrace.UnparsedLine line : stats.unparsed()) {
                Map<String, Object> u = new LinkedHashMap<>();
                u.put("lineNumber", line.lineNumber());
                u.put("text", line.text());
                u.put("sectionIndex", line.sectionIndex());
                unparsed.add(u);
            }
            m.put("unparsed", unparsed);
        }
        if (stats.truncation() != null) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("capKind", stats.truncation().capKind());
            t.put("rawSizeBytes", stats.truncation().rawSizeBytes());
            t.put("parsedBytes", stats.truncation().parsedBytes());
            t.put("parsedFrames", stats.truncation().parsedFrames());
            m.put("truncation", t);
        }
        return m;
    }

    private static List<Map<String, Object>> candidatesPayload(List<FrameResolution.Candidate> candidates) {
        List<Map<String, Object>> out = new ArrayList<>(candidates.size());
        for (FrameResolution.Candidate candidate : candidates) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("artifactId", candidate.artifactId());
            m.put("qualifiedName", candidate.qualifiedName());
            if (candidate.evidence() != null) {
                m.put("evidence", evidencePayload(candidate.evidence()));
            }
            out.add(m);
        }
        return out;
    }

    private static Map<String, Object> evidencePayload(FrameResolution.EvidenceRef evidence) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("path", evidence.path());
        if (evidence.lineStart() != null) {
            m.put("lineStart", evidence.lineStart());
        }
        if (evidence.lineEnd() != null) {
            m.put("lineEnd", evidence.lineEnd());
        }
        m.put("confidence", evidence.confidence());
        return m;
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
}
