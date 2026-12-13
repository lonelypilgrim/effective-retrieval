package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.FlowExplanationResult;

/**
 * Feature 169 — runs the forward {@code calls}* walk for a handler with {@code allowedLinkTypes = {calls}} ONLY, so
 * the package-private {@code FlowExplanationEngine} is never referenced cross-module (FR-005). Feature 524: the
 * service backs it with {@code explainFlow}'s preflight in complete mode, which returns the whole walk unpaged (every
 * accepted link as a step); the trace read model pages it.
 */
@FunctionalInterface
public interface FlowRunner {
    FlowExplanationResult run(String handlerId, int maxDepth);
}
