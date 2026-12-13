package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Feature 314 (ROADMAP #105) — a test-only counting decorator over the candidate-search seam.
 *
 * <p><b>Why a count and not a timing.</b> Spec FR-007: a sampled profile establishes MAGNITUDE and
 * is machine-, load- and JIT-dependent, so no test can assert it. A count is an integer that is the
 * same on every host and fails a build when the mechanism it pins regresses. The profile says where
 * the time went; this says what the code does, and only one of those two is a guarantee.
 *
 * <p><b>Why a subclass rather than an interface decorator.</b> {@code RetrievalService} holds a
 * concrete {@link LuceneArtifactSearch}, so there is no port to wrap. Research D3 required this to
 * be <em>checked</em> rather than assumed: {@code searchCandidates} is public, non-final and
 * overridable, and {@link LuceneArtifactSearch} has an accessible no-arg constructor, so a counting
 * subclass needs <b>no production change at all</b> — which is what keeps FR-004's "the attribution
 * costs the served path nothing" literally true.
 *
 * <p>Every invocation is recorded with the arguments that produced it, because the interesting
 * question is not only "how many searches" but "how many, and were they the same search twice or
 * two different ones" — a distinction a bare counter would erase.
 */
public final class CountingArtifactSearchTestSupport extends LuceneArtifactSearch {

    /** One recorded call to the candidate-search seam. */
    public record Invocation(String query, String kindFilter, String moduleFilter,
                             java.util.Set<String> structuredKinds) {
    }

    private final List<Invocation> invocations = new ArrayList<>();
    private final AtomicInteger count = new AtomicInteger();

    @Override
    public synchronized List<RankedResult> searchCandidates(String query, String kindFilter,
            String moduleFilter, RetrievalControls controls) {
        count.incrementAndGet();
        invocations.add(new Invocation(query, kindFilter, moduleFilter,
                controls == null || controls.queryFilters() == null
                        ? java.util.Set.of() : controls.queryFilters().kindFilter()));
        return super.searchCandidates(query, kindFilter, moduleFilter, controls);
    }

    /** Total candidate searches since the last {@link #reset()}. */
    public int count() {
        return count.get();
    }

    /** The recorded calls, in invocation order. */
    public synchronized List<Invocation> invocations() {
        return List.copyOf(invocations);
    }

    /**
     * How many recorded calls carried a kind narrowing — positional or structured.
     *
     * <p>The distinction matters for feature 314 specifically: the pre-kind-filter seed re-search
     * exists precisely so that a kind-EXCLUDED named seed still drives expansion, so a request with
     * no kind narrowing and a request with one are different shapes and must be counted apart.
     */
    public synchronized long narrowedCount() {
        return invocations.stream()
                .filter(i -> (i.kindFilter() != null && !i.kindFilter().isBlank())
                        || !i.structuredKinds().isEmpty())
                .count();
    }

    public synchronized void reset() {
        count.set(0);
        invocations.clear();
    }
}
