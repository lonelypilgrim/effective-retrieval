package io.effective.retrieval.core.api.model;

import java.util.Objects;

/**
 * Feature 384 (ROADMAP #277, FR-008): what the verbose-query guard did to one request.
 *
 * <p>Present on the search envelope ONLY when a reduction actually happened, and absent — not null,
 * not an empty object — otherwise. That is what lets a below-threshold or {@code verbatim} response
 * add zero bytes and stay byte-identical to the pre-feature build.
 *
 * <p>The point of publishing this at all: {@code search_artifacts} already reports
 * {@code queryGrounding}, and a guard that silently searched for something other than what it was
 * handed would make that field a lie. {@link #executedQuery} is reported verbatim and is directly
 * re-issuable under {@code queryMode: verbatim}, so the claim is checkable rather than decorative.
 *
 * @param mode the mode that actually ran, always {@code auto} — a reduction cannot occur under
 *             {@code verbatim}
 * @param reason {@code extracted} or {@code blank_fallback}
 * @param executedQuery the exact text handed to the index
 * @param originalLength the caller's query length in Unicode CODE POINTS, not UTF-16 units
 * @param extractedTermCount terms surviving the stoplist, de-duplication and the term cap. Terms
 *                           that {@link QueryGuardBounds#OUTPUT_CAP} truncation removed from
 *                           {@code executedQuery} still count here, and the executed text is
 *                           reported beside it, so the discrepancy is visible rather than hidden
 *                           inside a recomputed number
 */
public record QueryReduction(
        String mode,
        String reason,
        String executedQuery,
        int originalLength,
        int extractedTermCount
) {
    public QueryReduction {
        mode = Objects.requireNonNull(mode, "mode");
        reason = Objects.requireNonNull(reason, "reason");
        executedQuery = Objects.requireNonNull(executedQuery, "executedQuery");
        if (executedQuery.isBlank()) {
            throw new IllegalArgumentException("executedQuery must not be blank");
        }
        int executedCodePoints = executedQuery.codePointCount(0, executedQuery.length());
        if (executedCodePoints > QueryGuardBounds.OUTPUT_CAP) {
            throw new IllegalArgumentException("executedQuery exceeds OUTPUT_CAP: "
                    + executedCodePoints + " > " + QueryGuardBounds.OUTPUT_CAP);
        }
        if (originalLength <= QueryGuardBounds.THRESHOLD) {
            throw new IllegalArgumentException("a reduction cannot exist at or below THRESHOLD: "
                    + originalLength);
        }
        if (extractedTermCount < 0) {
            throw new IllegalArgumentException("extractedTermCount must not be negative");
        }
        if (!QueryGuardBounds.REASON_EXTRACTED.equals(reason)
                && !QueryGuardBounds.REASON_BLANK_FALLBACK.equals(reason)) {
            throw new IllegalArgumentException("unknown reason: " + reason);
        }
        // The javadoc says "always auto"; without this it was only a comment, and
        // new QueryReduction("banana", ...) serialized happily onto a public envelope.
        if (!QueryGuardBounds.MODE_AUTO.equals(mode)) {
            throw new IllegalArgumentException(
                    "a reduction can only occur under mode auto, got: " + mode);
        }
        // ONE-WAY ONLY, and deliberately so. The blank fallback runs when extraction yielded no
        // terms AND the first line was empty; this record has no first-line component, so it cannot
        // evaluate that conjunction. Asserting the biconditional here would REJECT the legitimate
        // state `reason=extracted, extractedTermCount=0` — a titled prose-only report, which is
        // exactly the negative half of the fallback's own acceptance criterion. The guard enforces
        // the conjunction; this record enforces what its own fields can prove.
        if (QueryGuardBounds.REASON_BLANK_FALLBACK.equals(reason) && extractedTermCount != 0) {
            throw new IllegalArgumentException(
                    "blank_fallback implies zero extracted terms, got " + extractedTermCount);
        }
    }
}
