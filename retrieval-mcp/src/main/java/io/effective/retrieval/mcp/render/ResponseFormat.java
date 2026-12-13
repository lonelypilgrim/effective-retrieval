package io.effective.retrieval.mcp.render;

/**
 * Feature 053 D7: response format selector for MCP tools and CLI commands.
 *
 * <ul>
 *   <li>{@code JSON} — default; existing structured envelope (no breaking change).
 *   <li>{@code MARKDOWN} — confidence-band emojis (🟢/🟡/🟠/🔴) + inline
 *       follow-up hints + continuation cursors.
 *   <li>{@code PLAIN} — same structure as markdown but emoji replaced with
 *       ASCII labels (`[HIGH]` / `[MEDIUM]` / `[LOW]` / `[NONE]`) for
 *       terminals without emoji support.
 * </ul>
 */
public enum ResponseFormat {
    JSON,
    MARKDOWN,
    PLAIN;

    public static ResponseFormat parse(String raw, ResponseFormat fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            return ResponseFormat.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }
}
