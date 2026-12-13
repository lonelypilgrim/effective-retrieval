/**
 * Feature 169 — boundary-anchored navigation composition layer.
 *
 * <p>This package holds the in-memory read-models and the net-new glue that compose the two
 * {@code trace_from_entrypoint} / {@code trace_from_table} capabilities over the existing engine
 * seams ({@code RetrievalService.resolve}/{@code explainFlow}/
 * {@code getTestCoverage}/{@code resolveTableReference}). It introduces no new persisted artifact
 * kinds or link types — every fact it emits is read from the graph snapshot and carries the
 * producing link's evidence and confidence verbatim (never upgraded).
 *
 * <p>Net-new glue: {@link io.effective.retrieval.core.runtime.trace.UrlSpecificityMatcher} (URL
 * pattern match + specificity rank), {@link io.effective.retrieval.core.runtime.trace.TraceSegmentCursorCodec}
 * (segment-aware base64 offset cursor with generationId stale validation, modeled on
 * {@code SearchCursorCodec}), and {@link io.effective.retrieval.core.runtime.trace.TableSectionWalker}
 * (forward {@code linksFrom} MyBatis section + bounded fixed depth-2 reverse {@code linksTo} JPA section).
 */
package io.effective.retrieval.core.runtime.trace;
