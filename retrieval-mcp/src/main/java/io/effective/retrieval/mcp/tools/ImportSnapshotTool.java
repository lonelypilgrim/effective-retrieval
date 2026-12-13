package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Feature 094 T035 (D-3/D-4): MCP tool {@code import_snapshot}.
 *
 * <p>Imports a committable snapshot bundle into the current project workspace, enabling
 * instant retrieval without running a full index. Delegates to the shared
 * {@link McpRetrievalFacade} → {@code RetrievalService} path (constitution V — no logic in the
 * tool layer). Bounded: {@code maxResponseSize = 262_144} (D-3). Coded-diagnostic failure
 * envelopes (FR-010; never raw exceptions).
 */
public final class ImportSnapshotTool {

    /** Feature 094 D-3: same maxResponseSize as index_status (262,144 bytes). */
    public static final int MAX_RESPONSE_SIZE = 262_144;

    private final McpRetrievalFacade facade;

    public ImportSnapshotTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor(
                "import_snapshot",
                "Feature 094: Import a committed graph-snapshot.v1 bundle into the current project " +
                        "workspace, providing instant retrieval without a full index run. Requires --overwrite " +
                        "to replace an existing coherent workspace.",
                "mcp/tools/manage_snapshot.schema.json",
                "mcp/tools/manage_snapshot.schema.json",
                MAX_RESPONSE_SIZE,
                "FAST",
                List.of(),
                List.of("mcp-entrypoint", "mcp-snapshot"),
                "SUPPORTED",
                "");
    }

    /**
     * Handles the {@code import_snapshot} tool invocation.
     *
     * <p>Accepts:
     * <ul>
     *   <li>{@code bundlePath} (required) — absolute path to the source bundle file.</li>
     *   <li>{@code overwrite} (optional, default {@code false}) — must be {@code true} to
     *       replace an existing coherent workspace.</li>
     * </ul>
     *
     * <p>Returns a bounded payload with {@code ok}, {@code freshness}, {@code generationId},
     * {@code bundlePath}, {@code diagnosticCodes}, and {@code diagnostics}. Never throws.
     */
    public Map<String, Object> handle(Map<String, Object> input) {
        String bundlePathStr = string(input, "bundlePath", string(input, "bundle_path", ""));
        if (bundlePathStr.isBlank()) {
            return errorPayload("Missing required argument: bundlePath", "snapshot.missing_bundle_path");
        }
        boolean overwrite = bool(input, "overwrite", false);

        try {
            Path bundleSource = Path.of(bundlePathStr);
            // Delegate entirely to the facade → shared RetrievalService (no logic here).
            RetrievalStatus status = facade.importSnapshot(bundleSource, overwrite);
            return statusPayload(status, bundleSource.toString());
        } catch (RuntimeException ex) {
            return errorPayload("import_snapshot failed: " + ex.getMessage(), "snapshot.import_error");
        }
    }

    // -----------------------------------------------------------------------
    // Payload builders
    // -----------------------------------------------------------------------

    private static Map<String, Object> statusPayload(RetrievalStatus status, String bundlePath) {
        boolean ok = !"FAILED".equalsIgnoreCase(status.freshness());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", ok);
        payload.put("bundlePath", bundlePath);
        payload.put("freshness", status.freshness());
        payload.put("generationId", status.artifactGenerationId());
        payload.put("diagnosticCodes", status.diagnostics().stream()
                .map(Diagnostic::code)
                .toList());
        payload.put("diagnostics", status.diagnostics().stream()
                .map(ImportSnapshotTool::diagnosticPayload)
                .toList());
        return payload;
    }

    private static Map<String, Object> errorPayload(String message, String code) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", false);
        payload.put("diagnosticCodes", List.of(code));
        payload.put("diagnostics", List.of(Map.of(
                "code", code,
                "severity", "ERROR",
                "message", message)));
        return payload;
    }

    private static Map<String, Object> diagnosticPayload(Diagnostic d) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", d.code());
        payload.put("severity", String.valueOf(d.severity()));
        payload.put("message", d.message());
        return payload;
    }

    // -----------------------------------------------------------------------
    // Utility
    // -----------------------------------------------------------------------

    private static String string(Map<String, Object> input, String key, String fallback) {
        Object value = input == null ? null : input.get(key);
        return value == null || String.valueOf(value).isBlank() ? fallback : String.valueOf(value);
    }

    private static boolean bool(Map<String, Object> input, String key, boolean fallback) {
        Object value = input == null ? null : input.get(key);
        if (value == null) return fallback;
        if (value instanceof Boolean b) return b;
        return Boolean.parseBoolean(String.valueOf(value));
    }
}
