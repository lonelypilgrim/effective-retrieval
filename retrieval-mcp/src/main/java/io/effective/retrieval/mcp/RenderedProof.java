package io.effective.retrieval.mcp;

import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.mcp.render.ExplainRelatedRenderer;
import io.effective.retrieval.mcp.render.RenderDispatch;
import io.effective.retrieval.mcp.render.ResponseFormat;
import java.util.LinkedHashMap;

/**
 * The original rendered envelope for tracing, plus the typed source for size negotiation.
 * Only map entries reach JSON. No parsing of user-controlled text to reconstruct a cut.
 */
final class RenderedProof extends LinkedHashMap<String, Object> {
    final transient ProofTrace trace;
    final transient ResponseFormat format;

    RenderedProof(ProofTrace trace, ResponseFormat format) {
        super(RenderDispatch.envelope(new ExplainRelatedRenderer(format).render(trace), format));
        this.trace = trace;
        this.format = format;
    }
}
