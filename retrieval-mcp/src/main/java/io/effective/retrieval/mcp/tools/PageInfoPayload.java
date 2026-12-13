package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.PageInfo;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Feature 083 — the single shared {@link PageInfo} → JSON-payload mapping, used by every v1 tool's
 * {@code toPayload} so the MCP and CLI surfaces emit a byte-identical {@code pageInfo} block (parity).
 *
 * <p>A null cursor is emitted as a JSON {@code null} (the key is always present so agents can rely on
 * its presence); a null {@link PageInfo} (non-v1 caller) yields no block (caller decides whether to add).
 *
 * @since 083
 */
final class PageInfoPayload {

    private PageInfoPayload() {
    }

    static Map<String, Object> of(PageInfo info) {
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("total", info.total());
        block.put("returned", info.returned());
        block.put("hasMore", info.hasMore());
        block.put("omittedCount", info.omittedCount());
        block.put("cursor", info.cursor());
        block.put("byteEstimate", info.byteEstimate());
        block.put("tokenEstimate", info.tokenEstimate());
        return block;
    }
}
