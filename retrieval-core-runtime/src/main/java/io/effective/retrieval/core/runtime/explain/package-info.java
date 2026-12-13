/**
 * Feature 182 — the plugin-agnostic any→any proof-trace formatter package for {@code explain_related}.
 *
 * <p>This package is a PURE FORMATTER over existing machinery — it adds NO new BFS, path-finding, or
 * graph-walk logic. It maps the 176 {@code traverse} target-mode {@code TraversePath} output (and, for
 * the no-{@code to} case, the {@code FlowExplanationResult}) into a {@code ProofTrace} presentation,
 * re-deriving each hop's merged {@link io.effective.retrieval.core.api.model.Link} from the ONE
 * generation-pinned {@link io.effective.retrieval.core.api.model.GraphSnapshot} the BFS walked
 * (R1 must-fix #1), attaching the 178 {@code EdgeTypeRegistry} annotation, and building the deduped
 * {@code ev-<n>} evidence packet via the 180
 * {@link io.effective.retrieval.core.runtime.context.EvidenceRefTable}. No framework-specific knowledge
 * lives here; it reads only generic {@code Link}/{@code Evidence}/{@code Artifact}/snapshot APIs.
 */
package io.effective.retrieval.core.runtime.explain;
