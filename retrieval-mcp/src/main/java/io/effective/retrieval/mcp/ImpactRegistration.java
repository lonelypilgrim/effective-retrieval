package io.effective.retrieval.mcp;

import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.mcp.madd.CacheEntry;
import io.effective.retrieval.mcp.madd.MaddDeliveryDecision;
import io.effective.retrieval.mcp.render.ImpactRenderer;
import io.effective.retrieval.mcp.render.RenderDispatch;
import io.effective.retrieval.mcp.tools.ImpactTool;
import java.util.Map;

/** Carry the selected project and the serving snapshot through rendering to deferred delivery. */
final class ImpactRegistration {
    private ImpactRegistration() {}

    static void register(McpToolGateway gateway, ImpactTool tool, McpRetrievalFacade facade, EdgeTypeRegistry registry) {
        gateway.register(tool.descriptor(), input -> {
            var query = ImpactTool.parse(input);
            var page = query.singleOrigin() ? new McpRetrievalFacade.ServedImpact(facade.impact(query), null)
                    : facade.servedImpact(query);
            @SuppressWarnings("unchecked")
            var body = (Map<String, Object>) RenderDispatch.wrap(ignored -> page.result(),
                    (result, format) -> new ImpactRenderer(format).render(result),
                    (result, json) -> json ? ImpactTool.toPayload(result, registry) : result).apply(input);
            if (query.singleOrigin()) return body;
            var origins = page.result().origins();
            var id = origins == null ? null : origins.identity();
            var stamp = id == null ? null : new MaddDeliveryDecision.Stamp(page.binding(),
                    id.artifactGeneration(), id.graphGeneration(), new CacheEntry.EpochGuard(id.servingEpoch()));
            return new StampedPayload(body, stamp);
        });
    }
}
