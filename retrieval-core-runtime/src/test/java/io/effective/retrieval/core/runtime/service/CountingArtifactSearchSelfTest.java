package io.effective.retrieval.core.runtime.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 314 T012 — the counting harness counts.
 *
 * <p>This is deliberately a SELF-test of the instrument and nothing more. It asserts no mechanism
 * about the expansion path, because at the point it was written the attribution had not yet been
 * taken (spec FR-004) — a count test authored against the stage one expects to find is
 * indistinguishable from one authored against the stage one found.
 *
 * <p>What it does exclude is the failure mode that would make every later count meaningless: a
 * counter that returns a constant, never increments, or is not on the path at all. That test has to
 * exist before the counts it underwrites are believed.
 */
class CountingArtifactSearchSelfTest {

    private static Artifact artifact(String id, String kind) {
        return new Artifact(id, kind, "module", id, id, "summary " + id, "search " + id,
                "src/" + id + ".java", Map.of(), "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/" + id + ".java", 1, 1, "", "fixture",
                        Confidence.EXACT)));
    }

    private static CountingArtifactSearchTestSupport indexed() {
        CountingArtifactSearchTestSupport search = new CountingArtifactSearchTestSupport();
        search.index(List.of(artifact("java.class:Alpha", "java.class"),
                artifact("java.method:Alpha#beta()", "java.method")), "gen-1");
        return search;
    }

    @Test
    void a_fresh_counter_starts_at_zero() {
        assertEquals(0, new CountingArtifactSearchTestSupport().count());
        assertEquals(List.of(), new CountingArtifactSearchTestSupport().invocations());
    }

    @Test
    void each_candidate_search_increments_the_count_by_exactly_one() {
        CountingArtifactSearchTestSupport search = indexed();
        search.searchCandidates("Alpha", null, null, RetrievalControls.defaults());
        assertEquals(1, search.count());
        search.searchCandidates("Alpha", null, null, RetrievalControls.defaults());
        assertEquals(2, search.count());
    }

    @Test
    void the_delegate_still_returns_results_so_counting_does_not_replace_searching() {
        // A counter that swallowed the call would count perfectly and measure nothing.
        CountingArtifactSearchTestSupport search = indexed();
        assertTrue(search.searchCandidates("Alpha", null, null, RetrievalControls.defaults())
                .stream().anyMatch(r -> r.artifactId().equals("java.class:Alpha")));
    }

    @Test
    void the_positional_kind_filter_is_recorded_on_the_invocation() {
        CountingArtifactSearchTestSupport search = indexed();
        search.searchCandidates("Alpha", "java.class", null, RetrievalControls.defaults());
        assertEquals(List.of(new CountingArtifactSearchTestSupport.Invocation(
                "Alpha", "java.class", null, java.util.Set.of())), search.invocations());
        assertEquals(1L, search.narrowedCount());
    }

    @Test
    void a_structured_kind_narrowing_counts_as_narrowed_even_with_no_positional_filter() {
        // Both spellings reach the same merged kind set in production; a harness that saw only the
        // positional one would report an un-narrowed request where a narrowing was in force.
        CountingArtifactSearchTestSupport search = indexed();
        RetrievalControls controls = RetrievalControls.defaults().withQueryFilters(
                new QueryFilters(java.util.Set.of("java.method"), java.util.Set.of(),
                        java.util.Set.of(), java.util.Set.of(), null, java.util.Set.of()));
        search.searchCandidates("Alpha", null, null, controls);
        assertEquals(1L, search.narrowedCount());
        assertEquals(java.util.Set.of("java.method"), search.invocations().getFirst().structuredKinds());
    }

    @Test
    void an_unnarrowed_search_is_not_counted_as_narrowed() {
        CountingArtifactSearchTestSupport search = indexed();
        search.searchCandidates("Alpha", null, null, RetrievalControls.defaults());
        search.searchCandidates("Alpha", "  ", null, RetrievalControls.defaults());
        assertEquals(2, search.count());
        assertEquals(0L, search.narrowedCount());
    }

    @Test
    void reset_clears_both_the_count_and_the_recorded_invocations() {
        CountingArtifactSearchTestSupport search = indexed();
        search.searchCandidates("Alpha", "java.class", null, RetrievalControls.defaults());
        search.reset();
        assertEquals(0, search.count());
        assertEquals(List.of(), search.invocations());
        assertEquals(0L, search.narrowedCount());
    }

    @Test
    void a_null_controls_argument_records_an_empty_structured_kind_set_rather_than_throwing() {
        CountingArtifactSearchTestSupport search = indexed();
        search.searchCandidates("Alpha", null, null, null);
        assertEquals(java.util.Set.of(), search.invocations().getFirst().structuredKinds());
    }
}
