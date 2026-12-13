package io.effective.retrieval.mcp.trace;

import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.api.model.RetrievalStatus;

/**
 * The census as it is MEASURED — the three-way map from one status-observation attempt's own
 * outcome onto {@code bound} / {@code unbound} / {@code unavailable} (feature 381, FR-003a).
 *
 * <p>It carries no clock and no sequence: those belong to the recorder, and this type is the part
 * that can be reasoned about without one. {@link #at(long, int)} stamps it into a
 * {@link TraceCensusLine}.
 *
 * <p><strong>The parameter is a VALUE, not a supplier, and that is guard C6.</strong>
 * {@link #fromAttempt(RetrievalStatus)} takes one {@link RetrievalStatus} obtained once, so a
 * census cannot publish counts belonging to a generation other than the one it names (FR-009). A
 * signature taking a {@code Supplier<RetrievalStatus>} would make that mixing expressible; this one
 * cannot express it at all.
 *
 * <p><strong>Zero probes.</strong> Nothing here reads a file, takes a lock, or invokes a supplier.
 * The status handed in is the object the server had ALREADY computed for {@code initialize}
 * (FR-011); feature 370's FR-010 and its {@code tracingPerformsZeroStatusProbes} guard are
 * untouched.
 *
 * @param state         one of {@link TraceCensusLine}'s three state literals
 * @param generationId  explicit {@code null} unless {@code state} is {@code "bound"}
 * @param artifactCount a MEASUREMENT, or {@code null} for "not measurable" — never a sentinel
 * @param linkCount     the NAVIGABLE link count, under the same rule, decided independently
 */
public record TraceCensus(String state, String generationId, Integer artifactCount, Integer linkCount) {

    /**
     * The attempt's outcome, mapped. The three rows are exhaustive and no fourth is permitted; the
     * FOURTH FACT — no attempt was made — is the absence of a line and is not expressible here.
     *
     * <table>
     *   <caption>FR-003a</caption>
     *   <tr><th>attempt outcome</th><th>census</th></tr>
     *   <tr><td>a status naming a bound generation</td><td>{@code bound}</td></tr>
     *   <tr><td>a status naming no bound generation</td><td>{@code unbound}</td></tr>
     *   <tr><td>the supplier was absent, threw, or returned {@code null}</td><td>{@code unavailable}</td></tr>
     * </table>
     *
     * <p>Callers pass {@code null} for the third row. That is why {@code null} means
     * {@code unavailable} here and NOT "no census": {@code McpToolGateway.statusOrNull()} returns
     * {@code null} both when the supplier is absent and when it throws, and updates
     * {@code lastObservedStatus} in neither case — so a failed attempt leaves the cache in exactly
     * the state an attempt that never happened leaves it. A census read from that cache could not
     * separate FR-007 from FR-012, which is why this is called at the attempt SITE.
     */
    public static TraceCensus fromAttempt(RetrievalStatus status) {
        if (status == null) {
            return new TraceCensus(TraceCensusLine.STATE_UNAVAILABLE, null, null, null);
        }
        String generationId = status.artifactGenerationId();
        if (generationId == null || generationId.isBlank()) {
            return new TraceCensus(TraceCensusLine.STATE_UNBOUND, null, null, null);
        }
        IndexingValidationSummary summary = status.validationSummary();
        if (summary == null) {
            // BOUND, and NOT COUNTABLE. `0` here is the AgentInstructions.artifactCount sentinel
            // reproduced -- it would say "the index is empty" about an index nobody counted. The
            // null-summary bound status is a LIVE case: status() omits the summary on routine polls
            // because building it loads the graph snapshot (RetrievalStatus javadoc), which is the
            // documented reason feature 316's ZERO_ARTIFACTS class never fires.
            return new TraceCensus(TraceCensusLine.STATE_BOUND, generationId, null, null);
        }
        // graphLinkCount is the NAVIGABLE count and is itself nullable ("a legacy manifest cannot
        // substantiate it"). It is passed THROUGH. A `?: 0` on this line is the defect: it would
        // turn "we could not count the relations" into "there were no relations", which is the one
        // distinction guard C11 and hole H2 rest on.
        return new TraceCensus(TraceCensusLine.STATE_BOUND, generationId,
                summary.artifactCount(), summary.graphLinkCount());
    }

    /** Stamps this measurement with the recorder's clock and sequence. */
    public TraceCensusLine at(long atEpochMs, int afterSeq) {
        return new TraceCensusLine(TraceCensusLine.KIND, atEpochMs, afterSeq,
                state, generationId, artifactCount, linkCount);
    }
}
