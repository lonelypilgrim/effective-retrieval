package io.effective.retrieval.core.runtime.service.resolve;

import io.effective.retrieval.index.lucene.ResolveCandidate;
import java.util.List;

/** Feature 292 (FR-003a, FR-006, FR-008) — TYPE-branch post-filters. */
final class TypeBranch {

    private TypeBranch() {
    }

    static List<ResolveCandidate> apply(List<ResolveCandidate> subset, String kindHint, boolean kindRecognized) {
        return apply(subset, kindHint, kindRecognized, null);
    }

    /**
     * @param qualifiedName feature 514 (FR-001): the dotted form of the written name, or null for an undotted one.
     *                      When present, a candidate competes only when its stored qualified name equals it or ends
     *                      with it on a segment boundary ({@link SymbolNameForm#qualifiedNameMatches}). Retrieval
     *                      ORs the simple name with the qualified name, so without this a same-simple-name type in
     *                      another package answered for a qualified name nothing has.
     */
    static List<ResolveCandidate> apply(List<ResolveCandidate> subset, String kindHint, boolean kindRecognized,
            String qualifiedName) {
        List<ResolveCandidate> step = subset;
        if (qualifiedName != null && !qualifiedName.isBlank()) {
            step = step.stream().filter(c -> SymbolNameForm.qualifiedNameMatches(c.qualifiedName(), qualifiedName))
                    .toList();
        }
        if (kindRecognized && kindHint != null && !kindHint.isBlank()) {
            step = step.stream().filter(c -> kindHint.equals(c.kind())).toList();
        }
        // 4b: type-representing removal — KEEP candidates lacking containingType; DROP those with one.
        // FR-006 twin-collapse is subsumed here: members (including constructor twins) carry containingType
        // and are removed before uniqueness / candidate listing.
        return step.stream().filter(TypeBranch::lacksContainingType).toList();
    }

    private static boolean lacksContainingType(ResolveCandidate candidate) {
        String ct = firstContainingType(candidate);
        return ct == null || ct.isBlank();
    }

    static String firstContainingType(ResolveCandidate candidate) {
        List<String> values = candidate.attrValues().get("containingType");
        if (values == null || values.isEmpty()) {
            return null;
        }
        return values.get(0);
    }
}
