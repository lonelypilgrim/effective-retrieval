package io.effective.retrieval.core.runtime.index.receipts;

import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.skip.SkipCategory;
import io.effective.retrieval.core.runtime.index.CoverageCensus;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Feature 533 (US3, FR-014, FR-014a, contracts/receipts.md): the one implementation behind
 * {@code manage_project_index action=receipts} and {@code index receipts}.
 *
 * <p>A lookup answers from the generation's persisted set only: the project root is used lexically to normalise the
 * path, and the only files read are the manifest and the sidecar in the workspace (through {@link #query}'s reader).
 * Whether a file exists on disk now never changes an answer.
 *
 * <p>Every refusal is a payload {@code {"error": "<code>", "message": "…"}}, so the MCP tool and the CLI return the
 * same body.
 */
public final class SkipReceiptQuery {

    public static final int DEFAULT_LIMIT = 50;
    public static final int MAX_LIMIT = 500;

    /** The four wire spellings of {@code RECEIPTS_UNAVAILABLE.reason}, plus a project that was never indexed. */
    public static final String NOT_INDEXED = "not_indexed";
    public static final String PRE_FEATURE = "pre_feature";
    public static final String SIDECAR_MISSING = "sidecar_missing";
    public static final String DIGEST_MISMATCH = "digest_mismatch";

    /** The arguments; every one optional. */
    public record Request(String path, String reason, String plugin, String cursor, Integer limit) {
        public static Request listing() {
            return new Request(null, null, null, null, null);
        }

        public static Request lookup(String path) {
            return new Request(path, null, null, null, null);
        }
    }

    /** The served generation as the manifest records it; {@code summary} is null before this feature. */
    public record Generation(String generationId, ReceiptSummary summary) {
    }

    /** What a query may read: the manifest's generation and receipt summary, and the sidecar by digest. */
    public interface Reader {
        Optional<Generation> generation();

        boolean sidecarExists();

        Optional<ReceiptSet> sidecar(String sha256);
    }

    private SkipReceiptQuery() {
    }

    /** Runs {@code request} against the project's persisted workspace. */
    public static Map<String, Object> run(Path projectRoot, Request request) {
        Path workspace = IndexingCoordinator.workspacePath(projectRoot);
        return query(projectRoot, request, new Reader() {
            @Override
            public Optional<Generation> generation() {
                Path file = IndexingCoordinator.manifestPath(projectRoot);
                Optional<IndexingManifest> manifest = Files.isRegularFile(file)
                        ? new IndexingManifestStore().load(file) : Optional.empty();
                return manifest.map(m -> {
                    CoverageCensus census = m.coverageCensus();
                    return new Generation(m.generationId(), census == null ? null : census.receiptSummary());
                });
            }

            @Override
            public boolean sidecarExists() {
                return Files.isRegularFile(SkipReceiptSidecar.path(workspace));
            }

            @Override
            public Optional<ReceiptSet> sidecar(String sha256) {
                return SkipReceiptSidecar.read(workspace, sha256);
            }
        });
    }

    /** The query over {@code reader}; {@code projectRoot} is only normalised against, never read. */
    public static Map<String, Object> query(Path projectRoot, Request request, Reader reader) {
        Request r = request == null ? Request.listing() : request;
        boolean lookup = r.path() != null;
        if (lookup && (r.reason() != null || r.plugin() != null || r.cursor() != null || r.limit() != null)) {
            return refusal(IndexDiagnosticCodes.RECEIPT_ARGUMENTS_CONFLICT,
                    "path selects a lookup; reason, plugin, cursor and limit belong to the listing.");
        }
        String relative = null;
        if (lookup) {
            relative = normalise(projectRoot, r.path());
            if (relative == null) {
                return refusal(IndexDiagnosticCodes.RECEIPT_PATH_OUTSIDE_ROOT,
                        "The path is outside the project root.");
            }
        } else {
            if (r.reason() != null && SkipCategory.fromWire(r.reason()).isEmpty()) {
                return refusal(IndexDiagnosticCodes.RECEIPT_ARGUMENTS_CONFLICT,
                        "reason must be one of too_large, parse_failed, unreadable, other.");
            }
            if (r.limit() != null && (r.limit() < 1 || r.limit() > MAX_LIMIT)) {
                return refusal(IndexDiagnosticCodes.RECEIPT_ARGUMENTS_CONFLICT,
                        "limit must be between 1 and " + MAX_LIMIT + ".");
            }
        }

        Optional<Generation> generation = reader.generation();
        if (generation.isEmpty()) {
            return unavailable(NOT_INDEXED);
        }
        ReceiptSummary summary = generation.get().summary();
        if (summary == null) {
            return unavailable(PRE_FEATURE);
        }
        if (!summary.available()) {
            return unavailable(summary.unavailableReason());
        }
        Optional<ReceiptSet> set = reader.sidecar(summary.sidecarSha256());
        if (set.isEmpty()) {
            return unavailable(reader.sidecarExists() ? DIGEST_MISMATCH : SIDECAR_MISSING);
        }
        return lookup ? lookup(set.get(), relative)
                : listing(set.get(), summary, r, generation.get().generationId());
    }

    /**
     * FR-014a: strip a leading {@code ./}, resolve {@code .} and {@code ..} lexically, use {@code /}. Null when the
     * path is absolute outside the root, escapes it, or is not a path at all.
     */
    static String normalise(Path projectRoot, String path) {
        try {
            Path root = projectRoot.toAbsolutePath().normalize();
            String slashed = path.replace('\\', '/');
            Path candidate = Path.of(slashed);
            Path resolved = (candidate.isAbsolute() ? candidate : root.resolve(candidate)).normalize();
            if (!resolved.startsWith(root) || resolved.equals(root)) {
                return null;
            }
            return root.relativize(resolved).toString().replace('\\', '/');
        } catch (InvalidPathException ex) {
            return null;
        }
    }

    private static Map<String, Object> lookup(ReceiptSet set, String path) {
        ReceiptSet.InventoryRow row = set.inventory().get(path);
        if (row == null) {
            return Map.of("status", "NOT_IN_SCOPE");
        }
        Map<String, List<SkipReceipt>> receiptsByPlugin = new LinkedHashMap<>();
        for (SkipReceipt receipt : set.receipts()) {
            if (receipt.path().equals(path)) {
                receiptsByPlugin.computeIfAbsent(receipt.pluginId(), id -> new ArrayList<>()).add(receipt);
            }
        }
        List<Map<String, Object>> outcomes = new ArrayList<>();
        for (String plugin : set.plugins()) {
            List<SkipReceipt> receipts = receiptsByPlugin.getOrDefault(plugin, List.of());
            String outcome;
            if (row.producedBy().contains(plugin)) {
                outcome = "PRODUCED";
            } else if (!receipts.isEmpty()) {
                outcome = "SKIPPED";
            } else if (row.matchedBy().contains(plugin)) {
                outcome = "PROCESSED_EMPTY";
            } else if (set.undeterminedDomainPlugins().contains(plugin)) {
                outcome = "MATCH_UNKNOWN";
            } else {
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("plugin", plugin);
            entry.put("outcome", outcome);
            if (!receipts.isEmpty()) {
                entry.put("receipts", receipts.stream().map(receipt -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("code", receipt.code());
                    item.put("category", receipt.category().wire());
                    item.put("details", receipt.details());
                    return item;
                }).toList());
            }
            outcomes.add(entry);
        }
        if (outcomes.isEmpty()) {
            return Map.of("status", "NOT_IN_SCOPE");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", "IN_SCOPE");
        payload.put("path", path);
        payload.put("outcomes", outcomes);
        return payload;
    }

    private static Map<String, Object> listing(ReceiptSet set, ReceiptSummary summary, Request request,
            String generationId) {
        Optional<SkipCategory> reason = request.reason() == null ? Optional.empty()
                : SkipCategory.fromWire(request.reason());
        List<SkipReceipt> filtered = set.receipts().stream()
                .filter(receipt -> reason.isEmpty() || receipt.category() == reason.get())
                .filter(receipt -> request.plugin() == null || receipt.pluginId().equals(request.plugin()))
                .toList();
        int offset = 0;
        if (request.cursor() != null) {
            Optional<Integer> decoded = decodeCursor(request.cursor(), summary.sidecarSha256());
            if (decoded.isEmpty() || decoded.get() > filtered.size()) {
                return refusal(IndexDiagnosticCodes.RECEIPT_CURSOR_STALE,
                        "The cursor belongs to another receipt set; restart the listing without a cursor.");
            }
            offset = decoded.get();
        }
        int limit = request.limit() == null ? DEFAULT_LIMIT : request.limit();
        int end = Math.min(filtered.size(), offset + limit);

        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("rowCount", summary.rowCount());
        totals.put("distinctFileCount", summary.distinctFileCount());
        totals.put("rowsByCategory", summary.rowsByCategory());
        totals.put("rowsByPlugin", summary.rowsByPlugin());
        totals.put("unattributedByCategory", summary.unattributedByCategory());

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", "OK");
        payload.put("generationId", generationId);
        payload.put("totals", totals);
        payload.put("filteredCount", filtered.size());
        payload.put("receipts", filtered.subList(offset, end).stream().map(receipt -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("path", receipt.path());
            item.put("plugin", receipt.pluginId());
            item.put("code", receipt.code());
            item.put("category", receipt.category().wire());
            item.put("details", receipt.details());
            return item;
        }).toList());
        if (end < filtered.size()) {
            payload.put("nextCursor", encodeCursor(end, summary.sidecarSha256()));
        }
        return payload;
    }

    static String encodeCursor(int offset, String sha256) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString((offset + ":" + sha256).getBytes(StandardCharsets.UTF_8));
    }

    private static Optional<Integer> decodeCursor(String cursor, String sha256) {
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            int colon = raw.indexOf(':');
            if (colon < 1 || !raw.substring(colon + 1).equals(sha256)) {
                return Optional.empty();
            }
            int offset = Integer.parseInt(raw.substring(0, colon));
            return offset < 0 ? Optional.empty() : Optional.of(offset);
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private static Map<String, Object> unavailable(String reason) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", "RECEIPTS_UNAVAILABLE");
        payload.put("reason", reason);
        return payload;
    }

    private static Map<String, Object> refusal(String code, String message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("error", code);
        payload.put("message", message);
        return payload;
    }
}
