package io.effective.retrieval.core.runtime.service;

/**
 * Feature 357 — a TEST-SOURCE bridge to {@link RetrievalService}'s package-private test seams.
 *
 * <p>The seams these tests need are package-private in {@code …runtime.service}, and the resolve
 * tests live in {@code …runtime.service.resolve}. The alternative was widening
 * {@code RetrievalService}'s public API, which is pinned at 58 public methods precisely so that a
 * widening is a deliberate, justified act — and widening production API to reach a test seam is the
 * opposite of what feature 357 is doing. A bridge in TEST sources costs nothing at runtime and keeps
 * the production surface exactly where it was.
 */
public final class ResolveTestSeams {

    private ResolveTestSeams() {
    }

    /**
     * Lowers the resolve post-order candidate scan cap on {@code service}'s OWN resolve service.
     * Per-instance: two concurrent tests hold two services and neither observes the other's cap.
     */
    public static RetrievalService withCandidateScanCap(RetrievalService service, int cap) {
        return service.withResolveCandidateScanCapForTest(cap);
    }
}
