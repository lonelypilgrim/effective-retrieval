package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.runtime.stacktrace.FrameResolution;
import io.effective.retrieval.core.runtime.stacktrace.ParsedTrace;
import io.effective.retrieval.core.runtime.stacktrace.Recommendation;
import io.effective.retrieval.core.runtime.stacktrace.StackFrame;
import io.effective.retrieval.core.runtime.stacktrace.StackTraceExplainResult;
import io.effective.retrieval.mcp.tools.ExplainStackTraceTool;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 193 (FR-029/FR-030 — the wire projection pinned at FIELD level) — {@code toPayload}'s
 * exact emission rules: redundant raw forms are omitted when identical to the normalized form,
 * conditional keys appear ONLY in their status ({@code artifactId} never on ambiguous frames,
 * {@code candidates} never on single-winner frames), booleans are omit-when-false, and both error
 * envelopes serialize the full verbatim-required key set with their coded diagnostics.
 */
class ExplainStackTraceWireProjectionTest {

    private static StackTraceExplainResult result(StackFrame frame, FrameResolution resolution) {
        ParsedTrace trace = new ParsedTrace(
                List.of(new ParsedTrace.ExceptionSection(0, "java.lang.RuntimeException", "x", 0,
                        false, null, List.of(0), List.of())),
                List.of(frame),
                new ParsedTrace.ParseStats(2, 1, 1, 0, List.of(), null));
        return new StackTraceExplainResult("ok", "g1", "gg1", "FRESH", trace, List.of(resolution),
                new Recommendation(Recommendation.STATUS_RESOLVED, 0, 0, resolution.artifactId(),
                        resolution.qualifiedName(), resolution.evidence(), resolution.confidence(),
                        null, "reason", null),
                StackTraceExplainResult.UnmappedSummary.tally(List.of(resolution)), List.of());
    }

    @Test
    void plainFrameOmitsRedundantRawFormsAndFalseFlags() {
        StackFrame frame = new StackFrame(0, "\tat com.x.Foo.bar(Foo.java:5)", 0,
                "com.x.Foo", "com.x.Foo", "bar", "bar", StackFrame.MemberKind.METHOD,
                false, "Foo.java", 5);
        FrameResolution resolution = new FrameResolution("exact", "EXACT",
                "java.method:com.x.Foo#bar()", "com.x.Foo#bar()",
                new FrameResolution.EvidenceRef("src/Foo.java", 3, 8, "EXACT"), null, null);

        Map<String, Object> wire = framePayload(result(frame, resolution));

        // Pinned key set: redundant rawClassFqn/resolutionMember + false syntheticClass omitted.
        assertThat(wire.keySet()).containsExactly("frameIndex", "rawLine", "sectionIndex",
                "classFqn", "member", "memberKind", "sourceFile", "line", "status", "confidence",
                "artifactId", "qualifiedName", "evidence");
        assertThat(wire.get("memberKind")).isEqualTo("method");
        @SuppressWarnings("unchecked")
        Map<String, Object> evidence = (Map<String, Object>) wire.get("evidence");
        assertThat(evidence).containsExactly(Map.entry("path", "src/Foo.java"),
                Map.entry("lineStart", 3), Map.entry("lineEnd", 8), Map.entry("confidence", "EXACT"));
    }

    @Test
    void nestedLambdaFrameKeepsTheDivergentRawForms() {
        StackFrame frame = new StackFrame(0, "\tat com.x.Foo$In.lambda$bar$0(Foo.java:5)", 0,
                "com.x.Foo$In", "com.x.Foo.In", "lambda$bar$0", "bar",
                StackFrame.MemberKind.METHOD, false, "Foo.java", 5);
        FrameResolution resolution = new FrameResolution("exact", "EXACT",
                "java.method:com.x.Foo.In#bar()", "com.x.Foo.In#bar()", null, null, null);

        Map<String, Object> wire = framePayload(result(frame, resolution));

        assertThat(wire.get("classFqn")).isEqualTo("com.x.Foo.In");
        assertThat(wire.get("rawClassFqn")).isEqualTo("com.x.Foo$In");
        assertThat(wire.get("member")).isEqualTo("lambda$bar$0");
        assertThat(wire.get("resolutionMember")).isEqualTo("bar");
        assertThat(wire).doesNotContainKey("evidence"); // null evidence never emitted as null.
    }

    @Test
    void ambiguousFrameCarriesCandidatesAndNeverASingleWinnerKey() {
        StackFrame frame = new StackFrame(0, "\tat com.x.Foo.run(Unknown Source)", 0,
                "com.x.Foo", "com.x.Foo", "run", "run", StackFrame.MemberKind.METHOD,
                false, null, null);
        FrameResolution resolution = new FrameResolution("ambiguous_overload", "HEURISTIC",
                null, null, null,
                List.of(new FrameResolution.Candidate("java.method:com.x.Foo#run()",
                                "com.x.Foo#run()", new FrameResolution.EvidenceRef("src/Foo.java", null, null, "HEURISTIC")),
                        new FrameResolution.Candidate("java.method:com.x.Foo#run(int)",
                                "com.x.Foo#run(int)", null)),
                null);

        Map<String, Object> wire = framePayload(result(frame, resolution));

        assertThat(wire).doesNotContainKeys("artifactId", "qualifiedName", "evidence",
                "sourceFile", "line", "unmappedReason");
        assertThat(wire.get("status")).isEqualTo("ambiguous_overload");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> candidates = (List<Map<String, Object>>) wire.get("candidates");
        assertThat(candidates).hasSize(2);
        assertThat(candidates.get(0)).containsKeys("artifactId", "qualifiedName", "evidence");
        assertThat(candidates.get(1)).containsOnlyKeys("artifactId", "qualifiedName");
    }

    @Test
    void syntheticUnmappedFrameCarriesTheFlagAndReasonOnly() {
        StackFrame frame = new StackFrame(0, "\tat com.x.Foo$$Lambda/0x1.run(Unknown Source)", 0,
                "com.x.Foo$$Lambda/0x1", "com.x.Foo..Lambda/0x1", "run", "run",
                StackFrame.MemberKind.METHOD, true, null, null);
        FrameResolution resolution = new FrameResolution("unmapped", "HEURISTIC", null, null, null,
                null, "synthetic");

        Map<String, Object> wire = framePayload(result(frame, resolution));

        assertThat(wire.get("syntheticClass")).isEqualTo(true);
        assertThat(wire.get("unmappedReason")).isEqualTo("synthetic");
        assertThat(wire).doesNotContainKeys("artifactId", "candidates");
    }

    @Test
    void errorEnvelopePayloadKeepsRequiredKeysSummaryZerosAndCodedDiagnostics() {
        StackTraceExplainResult error = new StackTraceExplainResult(
                StackTraceExplainResult.STATUS_NOT_INDEXED, null, null, "NOT_INDEXED",
                new ParsedTrace(List.of(), List.of(),
                        new ParsedTrace.ParseStats(0, 0, 0, 0, List.of(), null)),
                List.of(),
                new Recommendation(Recommendation.STATUS_NO_PROJECT_FRAME, null, null, null, null,
                        null, null, null, "reason", null),
                new StackTraceExplainResult.UnmappedSummary(0, 0, 0, 0, 0),
                List.of(new Diagnostic("explain_stack_trace.not_indexed", DiagnosticSeverity.ERROR,
                        "msg", List.of(), null, List.of(), "act", "not-indexed", "test")));

        Map<String, Object> payload = ExplainStackTraceTool.toPayload(error);

        assertThat(payload.keySet()).containsExactly("status", "generationId", "graphGenerationId",
                "freshness", "exceptionChain", "frames", "recommendation", "unmappedSummary",
                "parseStats", "diagnostics");
        assertThat(payload.get("status")).isEqualTo("explain_stack_trace.not_indexed");
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) payload.get("unmappedSummary");
        assertThat(summary).containsExactly(Map.entry("jdk", 0), Map.entry("third_party", 0),
                Map.entry("synthetic", 0), Map.entry("not_indexed", 0), Map.entry("total", 0));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> diagnostics = (List<Map<String, Object>>) payload.get("diagnostics");
        assertThat(diagnostics.get(0).get("code")).isEqualTo("explain_stack_trace.not_indexed");
        assertThat(diagnostics.get(0).get("severity")).isEqualTo("ERROR");
        assertThat(diagnostics.get(0).get("recommendedAction")).isEqualTo("act");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> framePayload(StackTraceExplainResult result) {
        List<Map<String, Object>> frames =
                (List<Map<String, Object>>) ExplainStackTraceTool.toPayload(result).get("frames");
        assertThat(frames).hasSize(1);
        return frames.get(0);
    }
}
