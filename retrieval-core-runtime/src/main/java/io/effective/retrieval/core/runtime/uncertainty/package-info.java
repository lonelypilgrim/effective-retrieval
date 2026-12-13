/**
 * Feature 167 — the shared {@code uncertainty} block aggregating per-subject doubt (HEURISTIC/INFERRED
 * link bands + {@code declaring-class-fallback}/{@code candidateCount} link fields) for the three
 * change-safety surfaces ({@code assemble_fix_context}, {@code impact},
 * {@code describe_artifact_structure}).
 *
 * <p><b>Plugin-first boundary</b>: this package imports NO {@code io.effective.retrieval.plugin.*}
 * package and reads typed facts by NAMESPACED STRING only ({@code calls}, {@code resolutionStrategy},
 * {@code candidateCount}). Mirrors the 166 {@code negative} layout.
 *
 * <p><b>Snapshot-only reads</b>: a PURE projection over already-persisted facts. It mints no
 * artifacts/links, persists nothing, re-runs no extractor/resolver, calls no model, and reads ONLY via
 * the BOUNDED {@code GraphSnapshot.artifact}/{@code linksFrom}/{@code linksTo} accessors — never
 * {@code linksUnboundedScan()}.
 */
package io.effective.retrieval.core.runtime.uncertainty;
