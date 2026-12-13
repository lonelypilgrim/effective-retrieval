package io.effective.retrieval.cli;

import io.effective.retrieval.cli.commands.SearchCommand;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SearchCommandTest {

    private static AgentNavigationResponse<RankedResult> oneResultResponse() {
        RankedResult result = new RankedResult("java.class:OrderService", "java.class:OrderService",
                "OrderService", "com.example.OrderService", MatchPhase.EXACT, 1, 1.0,
                List.of("id"), "src/OrderService.java:L1-L5", true, "fixture", Confidence.EXACT);
        return new AgentNavigationResponse<>("generation-1",
                List.of(result), "1 ranked result(s)", List.of(result.artifactId()), false, 256,
                null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(result)));
    }

    /**
     * Feature 351 (FR-016 / RC-003): the CLI is a declared surface for the served tokenization mode,
     * and this asserts it through the CLI's own renderer.
     *
     * <p>The diff gate caught that the feature's original proof was tautological: the contract test
     * called {@code SearchArtifactsTool.toPayload} twice and asserted the two agreed, which shows
     * only that one method is deterministic. It never executed CLI rendering at all — and
     * {@code SearchCommand} did not in fact emit the field, so RC-003's "MCP and CLI both" was false
     * while a test named for the contract passed.
     */
    @Test
    void rendersTheServedTokenizationModeInTextOutput() {
        String output = new SearchCommand("order", null, null, 0.0, 10, 4096)
                .render(oneResultResponse().withTokenizationMode("identifier-aware"));

        assertThat(output).contains("Tokenization: identifier-aware");
    }

    /** The other mode, so the assertion above cannot pass on a hard-coded string. */
    @Test
    void rendersTheLegacyTokenizationModeVerbatim() {
        String output = new SearchCommand("order", null, null, 0.0, 10, 4096)
                .render(oneResultResponse().withTokenizationMode("legacy"));

        assertThat(output).contains("Tokenization: legacy");
    }

    /**
     * A null mode — a MADD-deferral / error envelope, or any pre-351 response — is SUPPRESSED, not
     * rendered as the four characters {@code null}. Same discipline the neighbouring
     * {@code matchedTokens} render already follows for its empty case.
     */
    @Test
    void suppressesTheTokenizationLineWhenNoModeIsCarried() {
        String output = new SearchCommand("order", null, null, 0.0, 10, 4096)
                .render(oneResultResponse());

        assertThat(output).doesNotContain("Tokenization:");
        assertThat(output).doesNotContain("null");
    }

    @Test
    void rendersResponseConfidenceInTextOutput() {
        RankedResult result = new RankedResult("java.class:OrderService", "java.class:OrderService",
                "OrderService", "com.example.OrderService", MatchPhase.EXACT, 1, 1.0,
                List.of("id"), "src/OrderService.java:L1-L5", true, "fixture", Confidence.EXACT);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(result), "1 ranked result(s)", List.of(result.artifactId()), false, 256,
                null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(result)));

        String output = new SearchCommand("order", null, null, 0.0, 10, 4096).render(response);

        assertThat(output).contains("highest=EXACT");
        assertThat(output).contains("counts={EXACT=1}");
        assertThat(output).contains("confidence=EXACT");
    }

    @Test
    void constructsCursorRequestAndRendersContinuationGuidance() {
        RankedResult result = new RankedResult("java.class:OrderService", "java.class:OrderService",
                "OrderService", "com.example.OrderService", MatchPhase.EXACT, 1, 1.0,
                List.of("id"), "src/OrderService.java:L1-L5", true, "fixture", Confidence.EXACT);
        ContinuationMetadata continuation = new ContinuationMetadata("next-cursor", 1,
                "search order --cursor next-cursor", List.of("filter artifact kind"), true,
                List.of("RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY"));
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(result), "1 ranked result(s)", List.of(result.artifactId()), true, 256,
                continuation, List.of("RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY"),
                ResponseConfidenceCalculator.fromRankedResults(List.of(result)));

        SearchCommand command = new SearchCommand("order", "java.class", "orders",
                "input-cursor", 0.0, 1, 4096);
        String output = command.render(response);

        assertThat(command.cursor()).isEqualTo("input-cursor");
        // Feature 131 (FR-008): the rendered continuation names the canonical pageInfo.cursor field.
        assertThat(output).contains("Continuation: pageInfo.cursor=next-cursor");
        assertThat(output).contains("offset=1");
        assertThat(output).contains("hasMore=true");
        assertThat(output).contains("search order --cursor next-cursor");
        assertThat(output).contains("filter artifact kind");
    }

    @Test
    void rendersRefinementHintsConcisisely() {
        RefinementHint hint = new RefinementHint(SearchDiagnosticCodes.MIN_SCORE_SUGGESTED,
                Map.of("minScore", 0.25), "Raise the relevance threshold.");
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(), "0 ranked result(s)", List.of(), false, 2, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of()), List.of(hint));

        String output = new SearchCommand("order", null, null, 0.0, 10, 4096).render(response);

        assertThat(output).contains("Refinement hints:");
        assertThat(output).contains("search.min_score_suggested");
        assertThat(output).contains("minScore=0.25");
        assertThat(output).contains("Raise the relevance threshold.");
    }

    @Test
    void rendersCursorDiagnostics() {
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(), "0 ranked result(s)", List.of(), false, 2, null,
                List.of(SearchDiagnosticCodes.INVALID_CURSOR),
                ResponseConfidenceCalculator.fromRankedResults(List.of()));

        String output = new SearchCommand("order", null, null, "broken", 0.0, 10, 4096).render(response);

        assertThat(output).contains("Diagnostics:");
        assertThat(output).contains("search.invalid_cursor");
    }

    @Test
    void rendersMatchedTokensWhenNonEmptyAndSuppressesWhenEmpty() {
        // 052 FR-008: matchedTokens lines surface in CLI output only when the
        // expansion produced something to report. Empty matchedTokens (the
        // pre-052 / no-expansion case) MUST NOT pollute the operator's terminal.
        RankedResult expanded = new RankedResult("java.class:Container", "java.class:Container",
                "Container", "com.example.Container", MatchPhase.BM25, 1, 0.6,
                List.of("searchableText"), "src/Container.java:L1-L5", true, "expansion match",
                Confidence.INFERRED, List.of("container", "search"));
        RankedResult exact = new RankedResult("java.class:Other", "java.class:Other",
                "Other", "com.example.Other", MatchPhase.EXACT, 2, 1.0,
                List.of("id"), "src/Other.java:L1-L5", true, "fixture", Confidence.EXACT);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(expanded, exact), "2 ranked result(s)",
                List.of(expanded.artifactId(), exact.artifactId()), false, 256,
                null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(expanded, exact)));

        String output = new SearchCommand("ContainerSearch", null, null, 0.0, 10, 4096).render(response);

        assertThat(output).contains("matchedTokens=[container, search]");
        // Empty-tokens entry must NOT add a noisy line for the exact result.
        long matchedLines = output.lines().filter(line -> line.contains("matchedTokens=")).count();
        assertThat(matchedLines).isEqualTo(1);
    }

    // ------------------------------------------------------------ feature 390 (FR-013 / T023)

    private static AgentNavigationResponse<RankedResult> withQueryHints(java.util.List<String> issued) {
        java.util.function.ToIntFunction<String> cost =
                s -> s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 3;
        java.util.List<io.effective.retrieval.core.api.model.RefinementHint> hints = new java.util.ArrayList<>();
        for (String code : java.util.List.of(
                io.effective.retrieval.core.api.model.SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED,
                io.effective.retrieval.core.api.model.SearchDiagnosticCodes.SUBJECT_SEED_APPLIED,
                io.effective.retrieval.core.api.model.SearchDiagnosticCodes.SUBJECT_SEED_NO_SUBJECT,
                io.effective.retrieval.core.api.model.SearchDiagnosticCodes.MEMBER_SEED_APPLIED,
                io.effective.retrieval.core.api.model.SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED)) {
            java.util.Map<String, Object> patch = new java.util.LinkedHashMap<>(
                    io.effective.retrieval.core.runtime.shaping.HintQueryTerms.reference(issued, cost,
                            io.effective.retrieval.core.runtime.shaping.HintQueryTerms.HINT_TERM_BUDGET));
            patch.put("keptCount", 1);
            hints.add(new io.effective.retrieval.core.api.model.RefinementHint(code, patch, "effect"));
        }
        RankedResult result = new RankedResult("java.class:OrderService", "java.class:OrderService",
                "OrderService", "com.example.OrderService", MatchPhase.EXACT, 1, 1.0,
                List.of("id"), "src/OrderService.java:L1-L5", true, "fixture", Confidence.EXACT);
        return new AgentNavigationResponse<>("generation-1", List.of(result), "1 ranked result(s)",
                List.of(result.artifactId()), false, 256, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of(result)), hints, null, null, null);
    }

    @Test
    void printedHintLinesCarryTheBoundedReferenceNeverTheQueryText() {
        // SearchCommand.render prints every hint payload verbatim (Map.toString). It is the test-facing
        // renderer; the SERVED `er search` text path (SearchResultsRenderer) prints only reason and
        // effect, so the CLI's real exposure to the raw query was `--format json`, covered by the
        // retrieval-tests identity control. This test pins what this renderer prints now.
        String longQuery = "Orchestrator " + "pasted bug report text ".repeat(9_000);
        String output = new SearchCommand(longQuery, null, null, 0.0, 10, 4096)
                .render(withQueryHints(List.of("orchestrator", "pasted", "bug", "report", "text")));

        assertThat(output).contains("Refinement hints:");
        // Unsorted: queryTerms precedes its sibling on the wire (insertion order is the contract since 390).
        assertThat(output).contains("patch={queryTerms=[orchestrator, pasted, bug, report, text], keptCount=1}");
        assertThat(output).doesNotContain("pasted bug report text pasted");
        assertThat(output).doesNotContain("queryTermsOmitted");
    }

    @Test
    void omittedCountsPrintBesideTheBoundedListWhenTermsAreWithheld() {
        // Diff-gate optional: the omitted-present render path. 30 distinct 10-char terms cost 13 B each,
        // so 19 fit the 256 B budget and 11 are withheld.
        java.util.List<String> thirty = java.util.stream.IntStream.range(0, 30)
                .mapToObj(i -> "term" + String.format("%06d", i)).toList();
        String output = new SearchCommand("order", null, null, 0.0, 10, 4096).render(withQueryHints(thirty));

        assertThat(output).contains("queryTermsOmitted=11");
        assertThat(output).contains("queryTerms=[term000000, term000001");
        assertThat(output).doesNotContain("term000019");
    }

    @Test
    void thePlaceholderPrintsWhenNoTermWasRetained() {
        String output = new SearchCommand("order", null, null, 0.0, 10, 4096).render(withQueryHints(List.of()));

        assertThat(output).contains("query=<your original query>");
        assertThat(output).doesNotContain("queryTerms=");
    }
}
