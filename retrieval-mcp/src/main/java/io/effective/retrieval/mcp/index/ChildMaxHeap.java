package io.effective.retrieval.mcp.index;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Feature 532 (plan D10): the maximum heap the launcher gave the child, computed from the arguments it built.
 *
 * @param bytes  the operator's {@code -Xmx}, or the percentage of physical memory
 * @param origin {@code operator} or {@code percentage:50}
 */
public record ChildMaxHeap(long bytes, String origin) {
    public static final String OPERATOR = "operator";
    public static final String PERCENTAGE = "percentage:50";

    /** The {@code details.childMaxHeap} form. */
    public Map<String, Object> toDetails() {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("bytes", bytes);
        details.put("origin", origin);
        return details;
    }
}
