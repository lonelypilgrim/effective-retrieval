package io.effective.retrieval.core.runtime.recommendtests;

/**
 * Feature 152 — one change-set artifact a recommended test covers, with its OWN per-entry {@link Tier}
 * (gate-2 I2). Honesty over flattening: a {@code class-naming}-covered artifact B must NOT visually inherit a
 * {@code call-evidence}-covered artifact A's banner tier — the per-entry tier records HOW each specific
 * artifact is covered, distinct from the test's banner tier (the strongest it holds across the change-set).
 *
 * @param artifactId the change-set member id this test covers
 * @param tier       the evidence-kind tier by which THIS artifact is covered
 */
public record CoversEntry(String artifactId, Tier tier) {
}
