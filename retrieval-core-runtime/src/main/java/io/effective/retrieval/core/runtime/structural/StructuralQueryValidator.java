package io.effective.retrieval.core.runtime.structural;

import io.effective.retrieval.core.api.model.structural.KindGlobs;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate;
import io.effective.retrieval.core.api.model.structural.StructuralSearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.schema.StructuralAttributeRegistry;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 272 (E6, T027/T035, US1) — validates a {@link StructuralPredicate} tree against the
 * {@link StructuralAttributeRegistry} and the FULL registered artifact-kind universe
 * ({@code SchemaRegistry.artifactKinds()}), emitting the stable rejection codes in
 * {@link StructuralSearchDiagnosticCodes}. Pure (no I/O); the compiler (index-lucene) and this
 * validator agree on the kind-universe/intersection semantics via the shared {@link KindGlobs} helper
 * — neither can drift.
 *
 * <p>Rules:
 * <ul>
 *   <li><b>malformed_predicate</b> — missing root, or any empty {@code And}/{@code Or} anywhere.</li>
 *   <li><b>predicate_too_large</b> — depth &gt; {@value #MAX_DEPTH} or node count &gt; {@value #MAX_NODES}.</li>
 *   <li><b>contradictory_kind</b> — the conjunctive {@code kind} globs at an {@code And} have an EMPTY
 *       intersection over the registered-kind universe (FR-010a).</li>
 *   <li><b>attribute_kind_mismatch</b> — an attribute leaf whose conjunctive kind-context is non-empty
 *       but for none of whose kinds the attribute is declared (FR-008).</li>
 *   <li><b>unknown_attribute</b> — an attribute leaf with an EMPTY conjunctive kind-context that is not
 *       declared for any registered kind (FR-007); carries near-name suggestions.</li>
 *   <li><b>glob_on_exact_attribute</b> — a {@code *}/{@code ?} value on an {@code EXACT} attribute (FR-004a).</li>
 *   <li><b>unbounded_predicate</b> — a branch (the root, or any {@code Or} disjunct) with neither a
 *       {@code kind} leaf nor a literal-bearing (≥3 non-metachar run) leaf (FR-009).</li>
 * </ul>
 */
public final class StructuralQueryValidator {

    /** FR-010c: maximum predicate-tree depth (mirrors the query_graph depth clamp). */
    public static final int MAX_DEPTH = 8;
    /** FR-010c: maximum node count (leaves + operators). */
    public static final int MAX_NODES = 64;
    /** FR-009: minimum contiguous non-metacharacter run for a glob to be "literal-bearing". */
    public static final int MIN_LITERAL_RUN = 3;

    private static final String KIND_KEY = "kind";

    private final StructuralAttributeRegistry registry;
    private final Set<String> registeredKinds;

    public StructuralQueryValidator(StructuralAttributeRegistry registry, Set<String> registeredKinds) {
        this.registry = registry;
        this.registeredKinds = registeredKinds == null ? Set.of() : Set.copyOf(registeredKinds);
    }

    /**
     * Validate {@code predicate}, returning the ordered list of rejections (empty = well-formed). The
     * traversal short-circuits on a malformed/oversized tree (those make per-leaf checks meaningless).
     */
    public List<Rejection> validate(StructuralPredicate predicate) {
        List<Rejection> rejections = new ArrayList<>();
        if (predicate == null) {
            rejections.add(Rejection.of(StructuralSearchDiagnosticCodes.MALFORMED_PREDICATE,
                    "structural predicate root is missing"));
            return rejections;
        }
        if (hasMalformedNode(predicate)) {
            rejections.add(Rejection.of(StructuralSearchDiagnosticCodes.MALFORMED_PREDICATE,
                    "structural predicate contains an empty AND/OR node"));
            return rejections;
        }
        int depth = depth(predicate);
        int nodes = nodeCount(predicate);
        if (depth > MAX_DEPTH || nodes > MAX_NODES) {
            rejections.add(Rejection.of(StructuralSearchDiagnosticCodes.PREDICATE_TOO_LARGE,
                    "structural predicate exceeds bounds (depth=" + depth + " > " + MAX_DEPTH
                            + " or nodes=" + nodes + " > " + MAX_NODES + ")"));
            return rejections;
        }
        // FR-009: bound the root branch and every OR disjunct independently.
        collectUnbounded(predicate, true, rejections);
        // Walk for kind-contradiction + attribute checks, carrying the conjunctive kind-context.
        walk(predicate, List.of(), rejections);
        return rejections;
    }

    // --- structural checks ---------------------------------------------------------------------

    private static boolean hasMalformedNode(StructuralPredicate predicate) {
        if (predicate.isStructurallyMalformed()) {
            return true;
        }
        return switch (predicate) {
            case StructuralPredicate.And and -> and.clauses().stream().anyMatch(StructuralQueryValidator::hasMalformedNode);
            case StructuralPredicate.Or or -> or.clauses().stream().anyMatch(StructuralQueryValidator::hasMalformedNode);
            case StructuralPredicate.Leaf ignored -> false;
        };
    }

    private static int depth(StructuralPredicate predicate) {
        return switch (predicate) {
            case StructuralPredicate.Leaf ignored -> 1;
            case StructuralPredicate.And and -> 1 + and.clauses().stream().mapToInt(StructuralQueryValidator::depth).max().orElse(0);
            case StructuralPredicate.Or or -> 1 + or.clauses().stream().mapToInt(StructuralQueryValidator::depth).max().orElse(0);
        };
    }

    private static int nodeCount(StructuralPredicate predicate) {
        return switch (predicate) {
            case StructuralPredicate.Leaf ignored -> 1;
            case StructuralPredicate.And and -> 1 + and.clauses().stream().mapToInt(StructuralQueryValidator::nodeCount).sum();
            case StructuralPredicate.Or or -> 1 + or.clauses().stream().mapToInt(StructuralQueryValidator::nodeCount).sum();
        };
    }

    // --- FR-009 unboundedness ------------------------------------------------------------------

    private void collectUnbounded(StructuralPredicate predicate, boolean isBranchRoot, List<Rejection> rejections) {
        // An OR node is never itself a branch — its disjuncts are the branches (FR-009 per-OR-branch).
        // Flagging the OR AND its unbounded disjunct would double-report. Only And/Leaf branch-roots
        // are checked; every OR disjunct becomes a fresh branch-root.
        boolean isOr = predicate instanceof StructuralPredicate.Or;
        if (isBranchRoot && !isOr && !branchBounded(predicate)) {
            rejections.add(Rejection.of(StructuralSearchDiagnosticCodes.UNBOUNDED_PREDICATE,
                    "branch has neither a kind leaf nor a literal-bearing leaf (>= " + MIN_LITERAL_RUN
                            + " non-metacharacter characters)"));
        }
        switch (predicate) {
            case StructuralPredicate.And and -> and.clauses().forEach(c -> collectUnbounded(c, false, rejections));
            case StructuralPredicate.Or or -> or.clauses().forEach(c -> collectUnbounded(c, true, rejections));
            case StructuralPredicate.Leaf ignored -> { }
        }
    }

    private static boolean branchBounded(StructuralPredicate predicate) {
        return switch (predicate) {
            case StructuralPredicate.Leaf leaf -> isKind(leaf) || isLiteralBearing(leaf.glob());
            case StructuralPredicate.And and -> and.clauses().stream().anyMatch(StructuralQueryValidator::branchBounded);
            case StructuralPredicate.Or or -> or.clauses().stream().allMatch(StructuralQueryValidator::branchBounded);
        };
    }

    private static boolean isLiteralBearing(String glob) {
        int run = 0;
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (c == '*' || c == '?') {
                run = 0;
            } else {
                run++;
                if (run >= MIN_LITERAL_RUN) {
                    return true;
                }
            }
        }
        return false;
    }

    // --- kind-context walk (contradiction + attribute validation) ------------------------------

    private void walk(StructuralPredicate predicate, List<String> inheritedKindGlobs, List<Rejection> rejections) {
        switch (predicate) {
            case StructuralPredicate.And and -> {
                List<String> conjunctive = new ArrayList<>(inheritedKindGlobs);
                for (StructuralPredicate clause : and.clauses()) {
                    if (clause instanceof StructuralPredicate.Leaf leaf && isKind(leaf)) {
                        conjunctive.add(leaf.glob());
                    }
                }
                // FR-010a: a non-empty conjunctive kind-glob list with an empty intersection is contradictory.
                if (!conjunctive.isEmpty() && KindGlobs.intersect(conjunctive, registeredKinds).isEmpty()) {
                    rejections.add(Rejection.of(StructuralSearchDiagnosticCodes.CONTRADICTORY_KIND,
                            "conjunctive kind globs " + conjunctive + " have no common registered kind"));
                }
                for (StructuralPredicate clause : and.clauses()) {
                    if (clause instanceof StructuralPredicate.Leaf leaf && !isKind(leaf)) {
                        validateAttributeLeaf(leaf, conjunctive, rejections);
                    } else if (!(clause instanceof StructuralPredicate.Leaf)) {
                        walk(clause, conjunctive, rejections);
                    }
                }
            }
            case StructuralPredicate.Or or -> {
                // FR-008: a kind inside one disjunct does NOT bind a sibling disjunct — each disjunct
                // inherits only the conjunctive context from ABOVE the OR, not from peer disjuncts.
                for (StructuralPredicate clause : or.clauses()) {
                    walk(clause, inheritedKindGlobs, rejections);
                }
            }
            case StructuralPredicate.Leaf leaf -> {
                if (!isKind(leaf)) {
                    validateAttributeLeaf(leaf, inheritedKindGlobs, rejections);
                }
            }
        }
    }

    private void validateAttributeLeaf(StructuralPredicate.Leaf leaf, List<String> conjunctiveKindGlobs,
            List<Rejection> rejections) {
        String attribute = leaf.key();
        Set<String> kindContext = KindGlobs.intersect(conjunctiveKindGlobs, registeredKinds);
        boolean contextNonEmpty = !conjunctiveKindGlobs.isEmpty() && !kindContext.isEmpty();
        if (contextNonEmpty) {
            // FR-008: attribute must be declared for at least one kind in the conjunctive context.
            boolean declaredInContext = kindContext.stream()
                    .anyMatch(kind -> registry != null && registry.lookup(kind, attribute).isPresent());
            if (!declaredInContext) {
                rejections.add(Rejection.of(StructuralSearchDiagnosticCodes.ATTRIBUTE_KIND_MISMATCH,
                        "attribute '" + attribute + "' is not declared for any of the conjunctive kinds " + kindContext));
                return;
            }
        } else {
            // FR-007: empty conjunctive context — must be declared for SOME registered kind.
            if (registry == null || !registry.isDeclaredForSomeKind(attribute)) {
                rejections.add(Rejection.unknownAttribute(attribute, nearNames(attribute)));
                return;
            }
        }
        // FR-004a: a metacharacter value on an EXACT-declared attribute is rejected. Resolve the
        // declaration's match-style from any kind that declares it (context-narrowed if available).
        Optional<StructuralAttribute> declaration = resolveDeclaration(attribute, kindContext);
        if (declaration.isPresent() && declaration.get().matchStyle() == MatchStyle.EXACT
                && KindGlobs.hasMetacharacter(leaf.glob())) {
            rejections.add(Rejection.of(StructuralSearchDiagnosticCodes.GLOB_ON_EXACT_ATTRIBUTE,
                    "attribute '" + attribute + "' is EXACT match-style; a '*'/'?' value is not allowed"));
        }
    }

    private Optional<StructuralAttribute> resolveDeclaration(String attribute, Set<String> kindContext) {
        if (registry == null) {
            return Optional.empty();
        }
        for (String kind : kindContext) {
            Optional<StructuralAttribute> declaration = registry.lookup(kind, attribute);
            if (declaration.isPresent()) {
                return declaration;
            }
        }
        // Empty context: scan all registered kinds for the first declaration of this attribute.
        for (String kind : registeredKinds) {
            Optional<StructuralAttribute> declaration = registry.lookup(kind, attribute);
            if (declaration.isPresent()) {
                return declaration;
            }
        }
        return Optional.empty();
    }

    /** FR-007: near-name suggestions — declared attributes within edit-distance 2 of {@code attribute}. */
    private List<String> nearNames(String attribute) {
        Set<String> declared = new LinkedHashSet<>();
        for (String kind : registeredKinds) {
            if (registry != null) {
                for (StructuralAttribute sa : registry.attributesFor(kind)) {
                    declared.add(sa.attribute());
                }
            }
        }
        List<String> suggestions = new ArrayList<>();
        for (String candidate : declared) {
            if (editDistance(attribute, candidate) <= 2) {
                suggestions.add(candidate);
            }
        }
        suggestions.sort((a, b) -> {
            int da = editDistance(attribute, a);
            int db = editDistance(attribute, b);
            return da != db ? Integer.compare(da, db) : a.compareTo(b);
        });
        return suggestions;
    }

    private static int editDistance(String a, String b) {
        int[] prev = new int[b.length() + 1];
        int[] curr = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            curr[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                curr[j] = Math.min(Math.min(prev[j] + 1, curr[j - 1] + 1), prev[j - 1] + cost);
            }
            int[] swap = prev;
            prev = curr;
            curr = swap;
        }
        return prev[b.length()];
    }

    private static boolean isKind(StructuralPredicate.Leaf leaf) {
        return KIND_KEY.equals(leaf.key());
    }

    /** A single validation rejection: a stable code, a message, and (for FR-007) near-name suggestions. */
    public record Rejection(String code, String message, List<String> suggestions) {
        public Rejection {
            suggestions = List.copyOf(suggestions == null ? List.of() : suggestions);
        }

        static Rejection of(String code, String message) {
            return new Rejection(code, message, List.of());
        }

        static Rejection unknownAttribute(String attribute, List<String> suggestions) {
            String hint = suggestions.isEmpty() ? "" : " (did you mean " + suggestions + "?)";
            return new Rejection(StructuralSearchDiagnosticCodes.UNKNOWN_ATTRIBUTE,
                    "'" + attribute + "' is not a declared structural attribute" + hint, suggestions);
        }
    }
}
