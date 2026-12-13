package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.review.FragmentsSection;
import io.effective.retrieval.core.api.model.review.ReviewDiagnostic;
import io.effective.retrieval.core.api.model.review.ReviewFragment;
import io.effective.retrieval.core.runtime.source.FragmentResult;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Feature 218 (RC3.1): the PURE selection + byte-budgeting of the advisory {@code fragments} section. It
 * takes ordered anchor artifact IDs, the caller-supplied fragments, a byte budget, and a body-RESOLVER
 * function — so the whole policy is unit-testable offline with a stub resolver (no disk, no projectRoot).
 * The service binds the real resolver (the core {@code SourceFragmentService}) only when a projectRoot is
 * available; the snapshot-only path passes a resolver that returns nothing (auto-retrieval skipped).
 *
 * <p>Feature 232 (RC3.2): selection is now bounded by {@code min(byteBudget, tokenBudget)} — a fragment is
 * admitted only if adding it keeps BOTH a running UTF-8 byte total AND a running estimated-token total within
 * their respective budgets (the token budget being derived from the model's context window). Caller fragments
 * keep their FIRST-in-order precedence but are now SUBJECT to the budget (an over-budget caller fragment is
 * omitted by the SAME rule as an auto-anchor and counted in {@code omittedCount}) — a deliberate behavior
 * change from the pre-feature force-include, which was exactly the prompt-overflow this feature fixes.
 *
 * <p>Contract (all deterministic):
 * <ul>
 *   <li>Caller fragments come FIRST in caller order (precedence) and are subject to BOTH budgets; their
 *       non-blank {@code mapsTo} de-duplicates the matching anchor. An over-budget caller fragment is omitted
 *       (counted in {@code omittedCount}, recorded as {@code firstOmitted} for the handle).</li>
 *   <li>Auto anchors are packed by SKIP-AND-CONTINUE: include an anchor whose body keeps BOTH the byte and
 *       token totals within budget, else skip it and keep going. {@code omittedCount} = fragments skipped for
 *       budget (incl. oversized / reader-truncated bodies — never partially included).
 *       {@code truncated} = omittedCount &gt; 0.</li>
 *   <li>An anchor whose body cannot be resolved/read is skipped with a diagnostic and is NOT counted in
 *       {@code omittedCount} (which is budget-only).</li>
 * </ul>
 */
public final class ReviewFragmentSelector {

    private ReviewFragmentSelector() {
    }

    /**
     * Build the {@code fragments} section. {@code resolver} maps an artifact ID to its source body (the
     * {@link FragmentResult} from the core reader), or empty when unresolvable.
     */
    public static FragmentsSection select(List<String> anchorIdsInOrder,
                                          List<ReviewFragment> callerFragments,
                                          int byteBudget,
                                          int tokenBudget,
                                          Function<String, Optional<FragmentResult>> resolver,
                                          Consumer<ReviewDiagnostic> diagnostics) {
        List<ReviewFragment> out = new ArrayList<>();
        Set<String> covered = new HashSet<>();
        long remainingBytes = byteBudget;
        long remainingTokens = tokenBudget;
        int omittedForBudget = 0;
        String firstOmitted = null;

        // 1) Caller fragments take precedence (FIRST in order), but are now SUBJECT to BOTH budgets (Feature
        //    232 deliberate behavior change): an over-budget caller fragment is omitted by the same rule.
        if (callerFragments != null) {
            for (ReviewFragment caller : callerFragments) {
                if (caller == null) {
                    continue;
                }
                int bytes = utf8Length(caller.text());
                int tokens = PromptTokenEstimator.estimateTokens(caller.text())
                        + PromptTokenEstimator.PER_FRAGMENT_OVERHEAD_TOKENS;
                if (bytes <= remainingBytes && tokens <= remainingTokens) {
                    out.add(caller);
                    remainingBytes -= bytes;
                    remainingTokens -= tokens;
                    if (caller.mapsTo() != null && !caller.mapsTo().isBlank()) {
                        covered.add(caller.mapsTo());
                    }
                } else {
                    omittedForBudget++;
                    if (firstOmitted == null) {
                        // A caller fragment has no anchor ID; use its mapsTo when present, else its fragmentId.
                        firstOmitted = caller.mapsTo() != null && !caller.mapsTo().isBlank()
                                ? caller.mapsTo() : caller.fragmentId();
                    }
                }
            }
        }

        // 2) Auto anchors: skip-and-continue against BOTH remaining budgets.
        if (anchorIdsInOrder != null) {
            for (String anchorId : anchorIdsInOrder) {
                if (anchorId == null || anchorId.isBlank() || !covered.add(anchorId)) {
                    continue; // blank, or already covered by a caller fragment / an earlier anchor category
                }
                Optional<FragmentResult> resolved = resolver.apply(anchorId);
                if (resolved.isEmpty() || resolved.get().content() == null) {
                    // Resolve/read failure (no location, missing/unreadable file, etc.) — surfaced as a
                    // diagnostic, NOT a budget omission (FR-007). The real resolver maps such failures to
                    // Optional.empty; the content==null guard is defensive.
                    diagnostics.accept(ReviewDiagnostic.info("fragments.unresolved",
                            "no source body resolved for " + anchorId + "; skipped (not a budget omission)."));
                    continue;
                }
                FragmentResult body = resolved.get();
                // NOTE: body.truncated() (a >200-char line elided to "…" by the reader) is NOT a skip reason —
                // the body is still the method's code and is included if it fits the budget. The resolver
                // requests no byte cap, so bodies are whole (never byte-cut/partial); only the aggregate
                // byte+token budgets govern inclusion (skip-and-continue).
                int bytes = utf8Length(body.content());
                int tokens = PromptTokenEstimator.estimateTokens(body.content())
                        + PromptTokenEstimator.PER_FRAGMENT_OVERHEAD_TOKENS;
                if (bytes <= remainingBytes && tokens <= remainingTokens) {
                    out.add(toFragment(anchorId, body));
                    remainingBytes -= bytes;
                    remainingTokens -= tokens;
                } else {
                    omittedForBudget++;
                    if (firstOmitted == null) {
                        firstOmitted = anchorId;
                    }
                }
            }
        }

        boolean truncated = omittedForBudget > 0;
        String handle = truncated ? "get_code_fragment@artifactId=" + firstOmitted : "";
        return new FragmentsSection(out, truncated, omittedForBudget, handle);
    }

    private static ReviewFragment toFragment(String artifactId, FragmentResult body) {
        String lines = lineRange(body);
        return new ReviewFragment("frag:" + artifactId + ":" + lines, "source", artifactId,
                body.path() == null ? "" : body.path(), lines, languageOf(body.path()), body.content());
    }

    private static String lineRange(FragmentResult body) {
        String start = body.lineStart() == null ? "" : Integer.toString(body.lineStart());
        String end = body.lineEnd() == null ? "" : Integer.toString(body.lineEnd());
        return start + "-" + end;
    }

    /** Derive a coarse language hint from the file extension; empty when unknown. */
    private static String languageOf(String path) {
        if (path == null) {
            return "";
        }
        int dot = path.lastIndexOf('.');
        if (dot < 0 || dot == path.length() - 1) {
            return "";
        }
        String ext = path.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
        return switch (ext) {
            case "java" -> "java";
            case "kt", "kts" -> "kotlin";
            case "js", "mjs", "cjs" -> "javascript";
            case "ts" -> "typescript";
            case "py" -> "python";
            case "xml" -> "xml";
            case "sql" -> "sql";
            default -> "";
        };
    }

    private static int utf8Length(String text) {
        return text == null ? 0 : text.getBytes(StandardCharsets.UTF_8).length;
    }
}
