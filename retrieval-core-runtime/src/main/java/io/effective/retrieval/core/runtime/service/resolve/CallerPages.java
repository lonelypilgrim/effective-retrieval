package io.effective.retrieval.core.runtime.service.resolve;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.index.lucene.ResolveCandidate;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

/** Stateless positions over an already ordered, complete resolver inventory. */
final class CallerPages {
    private static final Pattern POSITION = Pattern.compile("p1\\.([1-9][0-9]{0,9})\\.[0-9a-f]{64}");

    private CallerPages() {}

    static boolean validSelector(String value) {
        return "first".equals(value) || (value != null && value.length() <= 128 && POSITION.matcher(value).matches());
    }

    static boolean accepts(ResolveSymbolRequest request, String generation,
            GenerationFreshnessState freshness, boolean recognized, int limit, boolean noForm) {
        return recognized && "java.method".equals(request.kind())
                && generation != null && !generation.isBlank() && freshness == GenerationFreshnessState.CURRENT
                && (request.limit() == null || limit == request.limit())
                && validSelector(request.callerPage()) && (!noForm || "first".equals(request.callerPage()));
    }

    static ResolveSymbolOutcome reject(String generation, GenerationFreshnessState freshness,
            List<Diagnostic> diagnostics) {
        return new ResolveSymbolOutcome(ResolveSymbolOutcome.Variant.NONE, null, List.of(), 0, false,
                generation, freshness, diagnostics, List.of(), List.of(), null, true);
    }

    static ResolveSymbolOutcome window(List<ResolveCandidate> ordered, ResolveSymbolRequest request,
            String generation, GenerationFreshnessState freshness, int size) {
        int start = 0;
        var match = POSITION.matcher(request.callerPage());
        if (match.matches()) {
            long offset = Long.parseLong(match.group(1));
            if (offset >= ordered.size() || offset % size != 0) {
                return reject(generation, freshness, List.of());
            }
            start = (int) offset;
        }
        int end = start + Math.min(size, ordered.size() - start);
        int remaining = ordered.size() - end;
        var rows = new ArrayList<ResolvedRef>(end - start);
        var digest = sha256();
        // Canonical JSON lines. The mapped records contain ordered fields and lists only.
        update(digest, List.of("p1", generation, request.name().trim(), request.kind(), size));
        for (int i = 0; i < ordered.size(); i++) {
            var row = ResolveSymbolService.toRef(ordered.get(i), i + 1);
            update(digest, row);
            if (i >= start && i < end) rows.add(row);
        }
        byte[] inventory = digest.digest();
        if (start > 0 && !position(inventory, start).equals(request.callerPage())) {
            return reject(generation, freshness, List.of());
        }
        return new ResolveSymbolOutcome(ResolveSymbolOutcome.Variant.CANDIDATES, null, rows, remaining,
                remaining > 0, generation, freshness, List.of(), List.of(), List.of(),
                remaining > 0 ? position(inventory, end) : null, false);
    }

    private static String position(byte[] inventory, int offset) {
        MessageDigest digest = sha256();
        digest.update(inventory);
        update(digest, offset);
        return "p1." + offset + "." + HexFormat.of().formatHex(digest.digest());
    }

    private static void update(MessageDigest digest, Object value) {
        digest.update(ResponseJson.toJsonRaw(value).getBytes(StandardCharsets.UTF_8));
        digest.update((byte) '\n');
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
