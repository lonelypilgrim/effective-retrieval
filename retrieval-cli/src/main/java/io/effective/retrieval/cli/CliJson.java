package io.effective.retrieval.cli;

import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.io.PrintStream;

/**
 * 126: the single strict-JSON serialization path for the CLI.
 *
 * <p>130: delegates to the shared {@link ResponseJson} choke point so the CLI emits the same
 * compact, losslessly de-duped JSON as the MCP tool payloads (FR-008/FR-009). {@code ResponseJson}
 * applies Rule 3 (large-array constant hoist) then Rule 1 (null/empty omission) to the payload tree
 * before serializing with one compact, insertion-order {@code ObjectMapper} — keeping CLI and MCP
 * JSON byte-for-byte identical for equivalent payloads (the 126 D2 guarantee).
 *
 * <p>Contract:
 * <ul>
 *   <li>{@link #writeStrict} writes {@code ResponseJson.toJson(payload) + "\n"} to {@code out}.
 *       Never writes to {@code System.out} or {@code System.err} directly.</li>
 *   <li>Never emits pretty-printed or BOM-prefixed output.</li>
 *   <li>Deterministic for equal input.</li>
 *   <li>Wraps serialization failure as an unchecked operational-failure signal
 *       (raised by {@code ResponseJson}).</li>
 * </ul>
 */
public final class CliJson {

    private CliJson() {
    }

    /**
     * Compacts {@code payload} via {@link ResponseJson} and writes the resulting JSON followed by
     * exactly one {@code '\n'} to {@code out}.
     *
     * @param out     the stdout PrintStream to write to (never System.out)
     * @param payload any Jackson-serializable object
     * @throws IllegalStateException if serialization fails (operational failure signal)
     */
    public static void writeStrict(PrintStream out, Object payload) {
        out.print(ResponseJson.toJson(payload));
        out.print('\n');
    }
}
