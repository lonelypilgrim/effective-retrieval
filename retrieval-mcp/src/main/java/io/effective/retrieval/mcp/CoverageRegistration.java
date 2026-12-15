package io.effective.retrieval.mcp;

import io.effective.retrieval.mcp.madd.CacheEntry;
import io.effective.retrieval.mcp.madd.MaddDeliveryDecision;
import io.effective.retrieval.mcp.tools.GetTestCoverageTool;

/** Only a verified active-project read can produce a coverage cache entry. */
final class CoverageRegistration {
    private CoverageRegistration() {}

    static void register(McpToolGateway gateway, GetTestCoverageTool tool) {
        gateway.register(tool.descriptor(), input -> {
            if (input.containsKey("deliveryPolicy")
                    && !java.util.List.of("direct", "auto", "defer").contains(String.valueOf(input.get("deliveryPolicy")))) {
                throw new IllegalArgumentException("deliveryPolicy must be direct, auto or defer.");
            }
            var page = tool.serve(input);
            var read = page.read();
            var stamp = !read.view().indexed() || page.binding() == null || read.epoch() == null
                    || read.generation() == null || input.containsKey("projectRoot") ? null
                    : new MaddDeliveryDecision.Stamp(page.binding(), read.generation(), read.generation(),
                            new CacheEntry.EpochGuard(read.epoch()));
            return new StampedPayload(GetTestCoverageTool.toPayload(read.view()), stamp);
        });
    }
}
