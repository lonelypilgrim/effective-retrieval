package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest;
import io.effective.retrieval.core.runtime.explain.ProofHop;
import io.effective.retrieval.core.runtime.explain.ProofPath;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 182 (T032) — CLI {@code explain <from> [<to>] [--style] [--max-paths] [--max-depth]
 * [--direction]}: with {@code to} → proof trace (JSON = the shared ExplainRelatedTool.toPayload);
 * with no {@code to} → forward-flow special case; missing {@code from} → usage error.
 */
class ExplainRelatedCliTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void explainWithToRoutesToProofTraceJson() throws Exception {
        CapturingFacade facade = new CapturingFacade();
        Invocation inv = invoke(facade, "explain", "action:A", "db.table:T");

        assertThat(inv.exitCode).isZero();
        assertThat(facade.request).isNotNull();
        assertThat(facade.request.from()).isEqualTo("action:A");
        assertThat(facade.request.to()).isEqualTo("db.table:T");
        assertThat(facade.request.style()).isEqualTo("proof");
        // JSON output is the proof-trace payload shape.
        var node = JSON.readTree(inv.stdout.strip());
        assertThat(node.path("from").asText()).isEqualTo("action:A");
        assertThat(node.path("to").asText()).isEqualTo("db.table:T");
        assertThat(node.path("paths").isArray()).isTrue();
        assertThat(node.path("paths").get(0).path("aggregateBand").asText()).isEqualTo("EXACT");
    }

    @Test
    void explainStyleSummaryIsForwardedAndOmitsEvidencePacket() throws Exception {
        CapturingFacade facade = new CapturingFacade();
        Invocation inv = invoke(facade, "explain", "action:A", "db.table:T", "--style", "summary");

        assertThat(facade.request.style()).isEqualTo("summary");
        var node = JSON.readTree(inv.stdout.strip());
        assertThat(node.has("evidencePacket")).isFalse();
    }

    @Test
    void explainBoundsAndDirectionAreForwarded() {
        CapturingFacade facade = new CapturingFacade();
        invoke(facade, "explain", "action:A", "db.table:T", "--max-paths", "5", "--max-depth", "9",
                "--direction", "both");
        assertThat(facade.request.maxPaths()).isEqualTo(5);
        assertThat(facade.request.maxDepth()).isEqualTo(9);
        assertThat(facade.request.direction()).isEqualTo("both");
    }

    @Test
    void cliJsonEqualsTheSharedToolPayloadBuilder() throws Exception {
        // FR-015/SC-005: the CLI serializes the SAME ExplainRelatedTool.toPayload the MCP tool emits, so
        // the two surfaces are byte-identical. The CLI output must parse to that exact payload structure.
        CapturingFacade facade = new CapturingFacade();
        Invocation inv = invoke(facade, "explain", "action:A", "db.table:T");
        ProofTrace served = facade.explainRelated(facade.request); // re-derive the same trace shape
        var cliNode = JSON.readTree(inv.stdout.strip());
        // The MCP tool + CLI share the SAME ExplainRelatedTool.toPayload builder and the SAME strict-JSON
        // serializer (ResponseJson.toJson); the CLI output must equal that exact serialized form.
        var sharedJson = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(
                io.effective.retrieval.mcp.tools.ExplainRelatedTool.toPayload(served));
        assertThat(cliNode).isEqualTo(JSON.readTree(sharedJson));
    }

    @Test
    void explainWithoutToRoutesToForwardFlow() {
        CapturingFacade facade = new CapturingFacade();
        Invocation inv = invoke(facade, "explain", "action:A");
        assertThat(inv.exitCode).isZero();
        assertThat(facade.request).as("no proof-trace request when to is absent").isNull();
        assertThat(facade.flowEntry).isEqualTo("action:A");
    }

    @Test
    void singleArgExplainHonorsMaxPathsAsResultBound() {
        CapturingFacade facade = new CapturingFacade();
        invoke(facade, "explain", "action:A", "--max-paths", "7");
        // Single-arg explain routes to flow; --max-paths aliases the flow result bound.
        assertThat(facade.flowQuery.controls().maxResults()).isEqualTo(7);
    }

    @Test
    void singleArgExplainMaxResultsWinsOverMaxPaths() {
        CapturingFacade facade = new CapturingFacade();
        invoke(facade, "explain", "action:A", "--max-paths", "7", "--max-results", "3");
        assertThat(facade.flowQuery.controls().maxResults()).isEqualTo(3);
    }

    @Test
    void singleArgExplainUsesDefaultMaxResultsWhenNoBoundFlags() {
        CapturingFacade facade = new CapturingFacade();
        invoke(facade, "explain", "action:A");
        // Neither --max-results nor --max-paths → the default result bound applies.
        assertThat(facade.flowQuery.controls().maxResults())
                .isEqualTo(RetrievalControls.defaults().maxResults());
    }

    @Test
    void singleArgExplainExplicitZeroMaxPathsIsUsageError() {
        // Deviation from tasks.md/spec.md's stated premise (verified against
        // Options.positiveInt, JavaRetrievalCli.java:2141-2155): the fallback applies only
        // when the flag is ABSENT. An explicitly-provided non-positive value (e.g. "0")
        // throws IllegalArgumentException, which the top-level dispatcher (line ~221) maps
        // to a USAGE exit — it never silently substitutes the default. This is pre-existing,
        // repo-wide `positiveInt` behavior (same as `--max-results 0` today), unrelated to
        // and unchanged by the G5.2 alias; no `flowQuery` is captured because explainFlow is
        // never reached.
        CapturingFacade facade = new CapturingFacade();
        Invocation inv = invoke(facade, "explain", "action:A", "--max-paths", "0");
        assertThat(inv.exitCode).isEqualTo(2);
        assertThat(facade.flowQuery).as("no flow query when --max-paths is rejected").isNull();
    }

    @Test
    void explainWithoutAnyArgumentIsUsageError() {
        CapturingFacade facade = new CapturingFacade();
        Invocation inv = invoke(facade, "explain");
        assertThat(inv.exitCode).isEqualTo(2);
    }

    @Test
    void explainBlankFromIsUsageErrorWithoutStackTrace() {
        // Consistent with the MCP path: a blank `from` is a clean usage/invalid_parameters error
        // (non-zero exit), not a raw stack trace.
        CapturingFacade facade = new CapturingFacade();
        Invocation inv = invoke(facade, "explain", "   ", "db.table:T");
        assertThat(inv.exitCode).isEqualTo(2);
        assertThat(facade.request).as("no proof-trace request for a blank from").isNull();
    }

    @Test
    void explainUnknownStyleIsUsageError() {
        // data-model.md: a `style` outside {proof, summary} is an invalid-parameters error.
        CapturingFacade facade = new CapturingFacade();
        Invocation inv = invoke(facade, "explain", "action:A", "db.table:T", "--style", "foo");
        assertThat(inv.exitCode).isEqualTo(2);
        assertThat(facade.request).as("no proof-trace request for an unknown style").isNull();
    }

    // -------- harness --------

    private static final class CapturingFacade extends RetrievalCliFacade {
        ExplainRelatedRequest request;
        String flowEntry;
        FlowExplanationQuery flowQuery;

        CapturingFacade() {
            super(new RetrievalService());
        }

        @Override
        public ProofTrace explainRelated(ExplainRelatedRequest request) {
            this.request = request;
            Map<String, Integer> mix = new LinkedHashMap<>();
            mix.put("EXACT", 1);
            ProofHop hop = new ProofHop(request.from(), "calls", request.to(), "EXACT", "desc", "EXACT", false,
                    List.of("ev-1"));
            ProofPath path = new ProofPath(List.of(hop), 1, "EXACT", mix, 1.0);
            var ev = new io.effective.retrieval.core.runtime.context.EvidenceRecord("ev-1", request.from(),
                    "src/A.java", 1, 2, "calls", "EXACT", "java-source", null, null);
            return new ProofTrace(request.from(), request.to(), "gen-1", "FRESH", request.style(),
                    List.of(path), null, List.of(ev), false, List.of());
        }

        @Override
        public FlowExplanationResult explainFlow(FlowExplanationQuery query) {
            this.flowEntry = query.entryArtifactId();
            this.flowQuery = query;
            return new FlowExplanationResult(query.entryArtifactId(), "gen-1",
                    GenerationFreshnessState.CURRENT, "0 flow step(s)", List.of(), null, List.of());
        }
    }

    @Test
    void explicitEmptyCsvIsTheDefaultWalk() throws Exception {
        CapturingFacade facade = new CapturingFacade();
        Invocation plain = invoke(facade, "explain", "from", "to");
        Invocation empty = invoke(facade, "explain", "from", "to", "--link-types", "");
        assertThat(empty.exitCode()).isZero();
        assertThat(empty.stdout()).isEqualTo(plain.stdout());
        assertThat(facade.request).isEqualTo(ExplainRelatedRequest.of("from", "to"));
    }

    @Test
    void malformedOrRepeatedCsvNeverExecutesOrWidens() {
        for (String csv : List.of(" ", ",", "calls,", ",calls", "calls,,other", "one, ,two")) {
            CapturingFacade facade = new CapturingFacade();
            Invocation invalid = invoke(facade, "explain", "from", "to", "--link-types", csv);
            assertThat(invalid.exitCode()).as(csv).isEqualTo(2);
            assertThat(invalid.stdout()).isEmpty();
            assertThat(facade.request).isNull();
        }
        CapturingFacade facade = new CapturingFacade();
        assertThat(invoke(facade, "explain", "from", "to", "--link-types", "calls",
                "--link-types", "other").exitCode()).isEqualTo(2);
        assertThat(facade.request).isNull();
        assertThat(invoke(facade, "explain", "from", "--link-types", "calls").exitCode()).isEqualTo(2);
        assertThat(facade.flowQuery).isNull();
    }

    @Test
    void csvIsTrimmedDeduplicatedAndPreservesTypeCase() {
        CapturingFacade facade = new CapturingFacade();
        Invocation inv = invoke(facade, "explain", "from", "to", "--link-types", " calls ,other,calls,Other");
        assertThat(inv.exitCode()).isZero();
        assertThat(facade.request.allowedLinkTypes()).containsExactlyInAnyOrder("calls", "other", "Other");
        assertThat(facade.flowQuery).isNull();
    }

    private record Invocation(int exitCode, String stdout) {}

    private static Invocation invoke(RetrievalCliFacade facade, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exit = JavaRetrievalCli.execute(args, facade,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Invocation(exit, out.toString(StandardCharsets.UTF_8));
    }
}
