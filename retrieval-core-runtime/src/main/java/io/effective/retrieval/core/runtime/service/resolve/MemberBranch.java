package io.effective.retrieval.core.runtime.service.resolve;

import io.effective.retrieval.index.lucene.ResolveCandidate;
import java.util.List;

/** Feature 292 (FR-004) — MEMBER-branch containment filter (sub-case a + b). */
final class MemberBranch {

    private MemberBranch() {
    }

    static List<ResolveCandidate> apply(List<ResolveCandidate> subset, String typePart, String kindHint,
            boolean kindRecognized) {
        return apply(subset, typePart, kindHint, kindRecognized, null);
    }

    /**
     * @param signature feature 456: the {@code name(params)} of a signature form, or null. When present, only
     *                  candidates whose stored {@code qualifiedName} ends with {@code #} plus that spelling
     *                  (whitespace removed on both sides) survive. There is no name-only fallback, so a spelling
     *                  that matches nothing yields no_match rather than an overload picked by name.
     */
    static List<ResolveCandidate> apply(List<ResolveCandidate> subset, String typePart, String kindHint,
            boolean kindRecognized, String signature) {
        List<ResolveCandidate> step = subset;
        if (kindRecognized && kindHint != null && !kindHint.isBlank()) {
            step = step.stream().filter(c -> kindHint.equals(c.kind())).toList();
        }
        if (typePart != null && !typePart.isBlank()) {
            step = step.stream().filter(c -> matchesContainment(c, typePart)).toList();
        }
        if (signature == null) {
            return step;
        }
        return step.stream().filter(c -> SymbolNameForm.signatureMatches(c.qualifiedName(), signature)).toList();
    }

    private static boolean matchesContainment(ResolveCandidate candidate, String typePart) {
        String containing = TypeBranch.firstContainingType(candidate);
        if (containing == null || containing.isBlank()) {
            return false;
        }
        if (containing.equals(typePart)) {
            return true;
        }
        return containing.endsWith("." + typePart);
    }
}
