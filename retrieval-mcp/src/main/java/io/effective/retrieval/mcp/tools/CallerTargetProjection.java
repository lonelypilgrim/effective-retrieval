package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.resolve.ResolveDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolvedRef;
import io.effective.retrieval.core.runtime.service.resolve.SymbolNameForm;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** An explicit selection recipe. Resolving a name never executes the traversal. */
final class CallerTargetProjection {
    private CallerTargetProjection() {}

    static Map<String, Object> refusal(ResolveSymbolOutcome outcome) {
        for (var diagnostic : outcome.diagnostics()) {
            switch (diagnostic.code()) {
                case ResolveDiagnosticCodes.INDEX_UNAVAILABLE, ResolveDiagnosticCodes.INVALID_KIND,
                        ResolveDiagnosticCodes.CANDIDATE_SCAN_TRUNCATED -> {
                    return unavailable(outcome, diagnostic.code(), "Check the index and narrow by owner and signature.");
                }
            }
        }
        if (outcome.freshness() != GenerationFreshnessState.CURRENT
                || outcome.generationId() == null || outcome.generationId().isBlank()) {
            return unavailable(outcome, "caller.not_current", "Resolve again on a current index.");
        }
        if (outcome.callerPageRejected()) {
            return unavailable(outcome, "caller.page_mismatch",
                    "Restart with callerPage=first on a current index and keep name, kind and limit unchanged.");
        }
        return null;
    }

    static Map<String, Object> bounded(ResolveSymbolOutcome outcome, Map<String, Object> payload) {
        if (ResponseJson.toJson(payload).getBytes(StandardCharsets.UTF_8).length > 65_536) {
            return unavailable(outcome, "caller.response_too_large", "Narrow by owner and signature or lower the limit.");
        }
        return payload;
    }

    private static Map<String, Object> unavailable(ResolveSymbolOutcome outcome, String code, String message) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("error", "caller_targets_unavailable");
        response.put("code", code);
        response.put("message", message);
        response.put("tool", "resolve_symbol");
        if (outcome.generationId() != null && !outcome.generationId().isBlank() && outcome.generationId().length() <= 256) {
            response.put("generationId", outcome.generationId());
        }
        response.put("freshness", outcome.freshness() == null ? "INVALID" : outcome.freshness().name());
        Map<String, Object> diagnostic = new LinkedHashMap<>();
        diagnostic.put("code", code);
        diagnostic.put("severity", "ERROR");
        diagnostic.put("message", message);
        response.put("diagnostics", List.of(diagnostic));
        return response;
    }

    static void extend(Map<String, Object> row, ResolvedRef ref) {
        String name = ref.qualifiedName();
        int split = name == null ? -1 : name.indexOf('#');
        if (!"java.method".equals(ref.kind()) || split < 1 || split != name.lastIndexOf('#')
                || !("java.method:" + name).equals(ref.artifactId()) || name.substring(0, split).isBlank()
                || ref.name() == null || !ref.name().equals(SymbolNameForm.signatureName(name.substring(split + 1)))) {
            row.put("callerTargetUnavailable", "unsupported_identity");
            return;
        }
        if (!supported(ref)) {
            row.put("callerTargetUnavailable", "incomplete_evidence");
            return;
        }
        Map<String, Object> traverse = new LinkedHashMap<>();
        traverse.put("fromArtifactId", ref.artifactId());
        traverse.put("direction", "reverse");
        traverse.put("linkTypeFilter", List.of("calls"));
        traverse.put("maxDepth", 1);
        traverse.put("maxPaths", 10);
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("owner", name.substring(0, split));
        choice.put("signature", name.substring(split + 1));
        choice.put("traverse", traverse);
        row.put("callerTarget", choice);
    }

    private static boolean supported(ResolvedRef ref) {
        var site = ref.location();
        if (site == null || site.startLine() == null || site.endLine() == null
                || site.startLine() < 1 || site.endLine() < site.startLine()) return false;
        String path = site.path();
        if (path == null || path.isBlank() || path.startsWith("/") || path.contains("\\")
                || path.contains(":") || List.of(path.split("/")).contains("..")) return false;
        return (ref.confidence() == Confidence.EXACT || ref.confidence() == Confidence.INFERRED)
                && ref.matchedAttributes().stream().anyMatch(attribute -> "qualifiedName".equals(attribute.key())
                && attribute.matchedValues().contains(ref.qualifiedName()));
    }
}
