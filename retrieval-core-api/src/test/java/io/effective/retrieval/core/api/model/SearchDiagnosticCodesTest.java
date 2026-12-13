package io.effective.retrieval.core.api.model;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class SearchDiagnosticCodesTest {
    @Test
    void constantsUseClosedNamespaceAndValidNamespacedValues() {
        assertThat(SearchDiagnosticCodes.INVALID_CURSOR).isEqualTo("search.invalid_cursor");
        assertThat(SearchDiagnosticCodes.STALE_CURSOR).isEqualTo("search.stale_cursor");
        assertThat(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH)
                .isEqualTo("search.cursor_parameter_mismatch");
        assertThat(SearchDiagnosticCodes.TOO_MANY_RESULTS).isEqualTo("search.too_many_results");
        assertThat(SearchDiagnosticCodes.KIND_FILTER_SUGGESTED).isEqualTo("search.kind_filter_suggested");
        assertThat(SearchDiagnosticCodes.MIN_SCORE_SUGGESTED).isEqualTo("search.min_score_suggested");
        assertThat(SearchDiagnosticCodes.QUERY_EXPANDED).isEqualTo("search.query_expanded");
        assertThat(SearchDiagnosticCodes.INVALID_TEST_SCOPE).isEqualTo("search.invalid_test_scope");
        // Feature 091b (I1): 9th code for malformed/leading-slash pathFilter globs.
        assertThat(SearchDiagnosticCodes.INVALID_PATH_FILTER).isEqualTo("search.invalid_path_filter");
        assertThat(SearchDiagnosticCodes.FILTER_TOO_COMPLEX).isEqualTo("search.filter_too_complex");
        // Feature 226 (D-REV2): 10th code — pathFilter excluded all matches; new filter.* namespace.
        assertThat(SearchDiagnosticCodes.PATH_EXCLUDED_ALL).isEqualTo("filter.path_excluded_all");
        // Feature 257 (FR-003): 11th code — empty/blank query enumerates nothing (honest navigation).
        assertThat(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION)
                .isEqualTo("search.empty_query_no_enumeration");
        // Feature 280 (FR-013): 12th/13th codes — graph-expansion skipped vs ran-but-empty.
        assertThat(SearchDiagnosticCodes.GRAPH_EXPANSION_SKIPPED)
                .isEqualTo("search.graph_expansion_skipped");
        assertThat(SearchDiagnosticCodes.GRAPH_EXPANSION_EMPTY)
                .isEqualTo("search.graph_expansion_empty");
        // Feature 289 (FR-016): 14th/15th codes — unrecognized minConfidence/phaseFilter values.
        assertThat(SearchDiagnosticCodes.INVALID_MIN_CONFIDENCE)
                .isEqualTo("search.invalid_min_confidence");
        assertThat(SearchDiagnosticCodes.INVALID_PHASE)
                .isEqualTo("search.invalid_phase");
        // Feature 295 (FR-008): 16th code — recall floor re-banded lexical hits.
        assertThat(SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED)
                .isEqualTo("bm25.recall_floor_applied");
        // Feature 299 (FR-011): 17th/18th codes — subject seeding applied vs no distinctive subject.
        assertThat(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED).isEqualTo("subject_seed.applied");
        assertThat(SearchDiagnosticCodes.SUBJECT_SEED_NO_SUBJECT).isEqualTo("subject_seed.no_subject");
        // Feature 309 (FR-014): 19th/20th codes — member seeding applied vs not, the latter carrying the
        // single highest-precedence reason from a CLOSED set.
        assertThat(SearchDiagnosticCodes.MEMBER_SEED_APPLIED).isEqualTo("member_seed.applied");
        assertThat(SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED).isEqualTo("member_seed.not_applied");
        // Feature 402 (FR-013): subject-anchor promotion applied (the served order changed) vs not, the
        // latter carrying exactly one reason from a CLOSED, ORDERED set.
        assertThat(SearchDiagnosticCodes.SUBJECT_ANCHOR_APPLIED).isEqualTo("subject_anchor.applied");
        assertThat(SearchDiagnosticCodes.SUBJECT_ANCHOR_NOT_APPLIED).isEqualTo("subject_anchor.not_applied");
        // Feature 483 (FR-004): `unnamed_subject` sits directly after `no_subject`.
        assertThat(SearchDiagnosticCodes.SUBJECT_ANCHOR_REASON_UNNAMED_SUBJECT).isEqualTo("unnamed_subject");
        assertThat(SearchDiagnosticCodes.SUBJECT_ANCHOR_NOT_APPLIED_REASONS).containsExactly(
                "subject_seed_off", "no_subject", "unnamed_subject", "no_anchor_row", "anchor_cap_exceeded",
                "already_leading", "no_served_change");
        // Feature 506 (FR-006): the doc sink applied vs not, the latter with one reason from a CLOSED, ORDERED set.
        assertThat(SearchDiagnosticCodes.DOC_SINK_APPLIED).isEqualTo("doc_sink.applied");
        assertThat(SearchDiagnosticCodes.DOC_SINK_NOT_APPLIED).isEqualTo("doc_sink.not_applied");
        assertThat(SearchDiagnosticCodes.DOC_SINK_NOT_APPLIED_REASONS)
                .containsExactly("no_doc_row", "no_code_row", "already_below");
        // Feature 508 (FR-003): the BM25 tail applied vs not, the latter with one reason from a CLOSED, ORDERED set.
        assertThat(SearchDiagnosticCodes.BM25_TAIL_APPLIED).isEqualTo("bm25_tail.applied");
        assertThat(SearchDiagnosticCodes.BM25_TAIL_NOT_APPLIED).isEqualTo("bm25_tail.not_applied");
        assertThat(SearchDiagnosticCodes.BM25_TAIL_NOT_APPLIED_REASONS)
                .containsExactly("single_token", "probe_not_eligible", "no_new_row");
        // Feature 507 (FR-006): the resolve pointer on a page that carries noExactMatch.
        assertThat(SearchDiagnosticCodes.NO_EXACT_MATCH).isEqualTo("search.no_exact_match");
        // Feature 310 (FR-015d): 21st code — the GRAPH appendix placement that actually ran.
        assertThat(SearchDiagnosticCodes.APPENDIX_PLACEMENT_APPLIED)
                .isEqualTo("appendix_placement.applied");

        // Feature 311 (FR-021): 22nd code — the tie-break rule that actually ordered the appendix,
        // with the considered/returned pair that tells a reader the appendix IS a bounded sample.
        assertThat(SearchDiagnosticCodes.TIE_BREAK_APPLIED).isEqualTo("tie_break.applied");

        // Feature 317 (FR-007): 23rd entry — `retrieval.not_indexed`, REUSED from tracePath/traverse
        // rather than minted, and registered here only so a RefinementHint may carry its remediation
        // (RefinementHint validates reason ∈ all()). Distinct from IndexDiagnosticCodes' index.* family.
        assertThat(SearchDiagnosticCodes.NOT_INDEXED).isEqualTo("retrieval.not_indexed");

        // Feature 364 (FR-004): 24th code — the appendix WINDOW that actually ran. Its gate is wider
        // than the placement and tie-break codes above: those fire only when a non-empty appendix was
        // produced, this one on every expansion-on request, because the cut runs on all of them.
        assertThat(SearchDiagnosticCodes.APPENDIX_WINDOW_APPLIED)
                .isEqualTo("appendix_window.applied");

        // Feature 385 (FR-004): 25th-31st entries — the closed query_bound.* family, one code per
        // bounded query-shape expansion. A FAMILY rather than one code plus a reason field, because
        // the agent search envelope's diagnostics channel is a List<String> of codes: a reason held
        // anywhere else would tell an agent that A bound fired without telling it WHICH.
        assertThat(SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED)
                .isEqualTo("query_bound.contains_tier_skipped");
        assertThat(SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_TOKENS_CAPPED)
                .isEqualTo("query_bound.domain_core_tokens_capped");
        assertThat(SearchDiagnosticCodes.QUERY_BOUND_CONTENT_TOKENS_CAPPED)
                .isEqualTo("query_bound.content_tokens_capped");
        assertThat(SearchDiagnosticCodes.QUERY_BOUND_PRESENCE_GATE_SKIPPED)
                .isEqualTo("query_bound.presence_gate_skipped");
        assertThat(SearchDiagnosticCodes.QUERY_BOUND_JOIN_SKIPPED)
                .isEqualTo("query_bound.join_skipped");
        assertThat(SearchDiagnosticCodes.QUERY_BOUND_PROBE_TERMS_SKIPPED)
                .isEqualTo("query_bound.probe_terms_skipped");
        assertThat(SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED)
                .isEqualTo("query_bound.text_scoring_tokens_capped");
        // Feature 388 (FR-004/C12): 32nd-34th entries — the rewrite-time re-caps, one per site the
        // parent's filter clauses can push over the ceiling, in the order those sites run
        // (probe, content, text scoring). Appended, so every position 385 pinned is unchanged.
        assertThat(SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_FILTERED_CAPPED)
                .isEqualTo("query_bound.domain_core_filtered_capped");
        assertThat(SearchDiagnosticCodes.QUERY_BOUND_CONTENT_FILTERED_CAPPED)
                .isEqualTo("query_bound.content_filtered_capped");
        assertThat(SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_FILTERED_CAPPED)
                .isEqualTo("query_bound.text_scoring_filtered_capped");
        assertThat(SearchDiagnosticCodes.QUERY_BOUND_CODES)
                .as("the family is closed and its order is the order the sites run")
                .containsExactly(
                        SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED,
                        SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_TOKENS_CAPPED,
                        SearchDiagnosticCodes.QUERY_BOUND_CONTENT_TOKENS_CAPPED,
                        SearchDiagnosticCodes.QUERY_BOUND_PRESENCE_GATE_SKIPPED,
                        SearchDiagnosticCodes.QUERY_BOUND_PROBE_TERMS_SKIPPED,
                        SearchDiagnosticCodes.QUERY_BOUND_JOIN_SKIPPED,
                        SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED,
                        SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_FILTERED_CAPPED,
                        SearchDiagnosticCodes.QUERY_BOUND_CONTENT_FILTERED_CAPPED,
                        SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_FILTERED_CAPPED);

        assertThat(SearchDiagnosticCodes.all())
                .containsExactlyElementsOf(codes())
                .hasSize(43) // feature 506 added doc_sink.applied / doc_sink.not_applied; 507 search.no_exact_match;
                // 508 bm25_tail.applied / bm25_tail.not_applied
                .allSatisfy(code -> assertThat(NamespacedName.requireValid(code, "code")).isEqualTo(code));
    }

    @Test
    void queryCeilingExceededIsRegisteredInAllowlistAndConstructsAHint() {
        // Feature 392 (FR-004): RefinementHint validates reason ∈ all(); the ceiling hint needs it.
        assertThat(SearchDiagnosticCodes.all()).contains(SearchDiagnosticCodes.QUERY_CEILING_EXCEEDED);
        assertThat(SearchDiagnosticCodes.QUERY_CEILING_EXCEEDED).isEqualTo("search.query_ceiling_exceeded");
        assertThatCode(() -> new RefinementHint(
                SearchDiagnosticCodes.QUERY_CEILING_EXCEEDED,
                Map.of("queryCeilingCodePoints", 25_000, "queryCodePoints", 208_007),
                "Query of 208007 code points exceeds the 25000 code-point ceiling and was not executed."))
                .doesNotThrowAnyException();
    }

    @Test
    void pathExcludedAllIsRegisteredInAllowlist() {
        // Feature 226 (D-REV2): RefinementHint validates reason ∈ all(); membership is MANDATORY.
        assertThat(SearchDiagnosticCodes.all()).contains(SearchDiagnosticCodes.PATH_EXCLUDED_ALL);
    }

    @Test
    void refinementHintConstructsForPathExcludedAllReason() {
        // Feature 226 (D-REV2): proves all() membership unblocks the RefinementHint constructor.
        assertThatCode(() -> new RefinementHint(
                SearchDiagnosticCodes.PATH_EXCLUDED_ALL,
                Map.of("pathFilter", List.of()),
                "pathFilter removed all matches; remove or widen pathFilter to recover them."))
                .doesNotThrowAnyException();
    }

    @Test
    void emptyQueryNoEnumerationIsRegisteredInAllowlist() {
        // Feature 257 (FR-003): RefinementHint validates reason ∈ all(); membership is MANDATORY.
        assertThat(SearchDiagnosticCodes.all()).contains(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);
    }

    @Test
    void refinementHintConstructsForEmptyQueryNoEnumerationReason() {
        // Feature 257 (FR-003/FR-004): proves all() membership unblocks the get_architecture hint.
        assertThatCode(() -> new RefinementHint(
                SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION,
                Map.of("tool", "get_architecture"),
                "An empty or blank query does not enumerate a kind or the corpus; "
                        + "use get_architecture to list artifacts by kind."))
                .doesNotThrowAnyException();
    }

    @Test
    void graphExpansionCodesAreNamespacedAndRegisteredInAllowlist() {
        // Feature 280 (FR-013): both graph-expansion envelope codes MUST be namespaced (search.*)
        // and present in all() so any future envelope-diagnostic validation against all() accepts them.
        assertThat(SearchDiagnosticCodes.all())
                .contains(SearchDiagnosticCodes.GRAPH_EXPANSION_SKIPPED,
                        SearchDiagnosticCodes.GRAPH_EXPANSION_EMPTY);
        assertThat(SearchDiagnosticCodes.GRAPH_EXPANSION_SKIPPED).startsWith("search.");
        assertThat(SearchDiagnosticCodes.GRAPH_EXPANSION_EMPTY).startsWith("search.");
    }

    private List<String> codes() {
        return List.of(
                SearchDiagnosticCodes.INVALID_CURSOR,
                SearchDiagnosticCodes.STALE_CURSOR,
                SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH,
                SearchDiagnosticCodes.TOO_MANY_RESULTS,
                SearchDiagnosticCodes.KIND_FILTER_SUGGESTED,
                SearchDiagnosticCodes.MIN_SCORE_SUGGESTED,
                SearchDiagnosticCodes.QUERY_EXPANDED,
                SearchDiagnosticCodes.INVALID_TEST_SCOPE,
                SearchDiagnosticCodes.INVALID_PATH_FILTER,
                SearchDiagnosticCodes.PATH_EXCLUDED_ALL,
                SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION,
                // Feature 392 (FR-004): the caller-query ceiling refusal; a RefinementHint reason.
                SearchDiagnosticCodes.QUERY_CEILING_EXCEEDED,
                SearchDiagnosticCodes.GRAPH_EXPANSION_SKIPPED,
                SearchDiagnosticCodes.GRAPH_EXPANSION_EMPTY,
                SearchDiagnosticCodes.INVALID_MIN_CONFIDENCE,
                SearchDiagnosticCodes.INVALID_PHASE,
                SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED,
                SearchDiagnosticCodes.SUBJECT_SEED_APPLIED,
                SearchDiagnosticCodes.SUBJECT_SEED_NO_SUBJECT,
                SearchDiagnosticCodes.MEMBER_SEED_APPLIED,
                SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED,
                SearchDiagnosticCodes.SUBJECT_ANCHOR_APPLIED,
                SearchDiagnosticCodes.SUBJECT_ANCHOR_NOT_APPLIED,
                SearchDiagnosticCodes.DOC_SINK_APPLIED,
                SearchDiagnosticCodes.DOC_SINK_NOT_APPLIED,
                SearchDiagnosticCodes.BM25_TAIL_APPLIED,
                SearchDiagnosticCodes.BM25_TAIL_NOT_APPLIED,
                SearchDiagnosticCodes.NO_EXACT_MATCH,
                SearchDiagnosticCodes.APPENDIX_PLACEMENT_APPLIED,
                SearchDiagnosticCodes.TIE_BREAK_APPLIED,
                SearchDiagnosticCodes.APPENDIX_WINDOW_APPLIED,
                SearchDiagnosticCodes.NOT_INDEXED,
                SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED,
                SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_TOKENS_CAPPED,
                SearchDiagnosticCodes.QUERY_BOUND_CONTENT_TOKENS_CAPPED,
                SearchDiagnosticCodes.QUERY_BOUND_PRESENCE_GATE_SKIPPED,
                SearchDiagnosticCodes.QUERY_BOUND_PROBE_TERMS_SKIPPED,
                SearchDiagnosticCodes.QUERY_BOUND_JOIN_SKIPPED,
                SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED,
                SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_FILTERED_CAPPED,
                SearchDiagnosticCodes.QUERY_BOUND_CONTENT_FILTERED_CAPPED,
                SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_FILTERED_CAPPED,
                SearchDiagnosticCodes.FILTER_TOO_COMPLEX
        );
    }
}
