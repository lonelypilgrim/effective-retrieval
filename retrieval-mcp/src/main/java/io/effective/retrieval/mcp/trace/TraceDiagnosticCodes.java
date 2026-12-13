package io.effective.retrieval.mcp.trace;

/**
 * Closed diagnostic-code namespace for the MCP call trace (feature 370).
 *
 * <p>Follows the {@code *DiagnosticCodes} convention already used by
 * {@code ProfileDiagnosticCodes} and {@code SqlSchemaDiagnosticCodes}. Task T002 named
 * {@code McpGatewayDiagnostic} as the home; that type is a record whose {@code code} is a free-form
 * string, so the codes belong in a namespace class rather than in the record. Recorded as a
 * deliberate deviation rather than silently relocated.
 *
 * <p>A trace diagnostic NEVER reaches a tool result or the JSON-RPC stdout stream (FR-022a).
 */
public final class TraceDiagnosticCodes {

    /** The configured destination could not be written at server start; tracing stays off. */
    public static final String DEST_UNWRITABLE = "trace.dest_unwritable";

    /** A write failed after the header existed; emitted once per session, then silent. */
    public static final String WRITE_FAILED = "trace.write_failed";

    private TraceDiagnosticCodes() {
    }
}
