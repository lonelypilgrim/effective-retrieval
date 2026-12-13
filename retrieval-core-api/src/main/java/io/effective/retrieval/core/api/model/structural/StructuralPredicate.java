package io.effective.retrieval.core.api.model.structural;

import java.util.List;
import java.util.Objects;

/**
 * Feature 272 (E5) — the structural-search query tree. A sealed hierarchy of {@code And}, {@code Or},
 * and {@code Leaf} nodes, kept in core-api so both the runtime validator and the index-lucene compiler
 * consume the same shape (Lucene types never leak into this module).
 *
 * <p>The records model SHAPE only. JSON can express an empty {@code And}/{@code Or} or a missing root,
 * which are <em>malformed</em> (FR-010) but are NOT exceptions at construction — the validator emits
 * the stable {@code malformed_predicate} diagnostic. The shared {@link #isStructurallyMalformed()}
 * predicate gives the validator and its tests one definition of structural malformedness. The only
 * construction-time rejections are the structurally impossible: a blank {@code Leaf} key and a null
 * clause list.
 */
public sealed interface StructuralPredicate permits StructuralPredicate.And, StructuralPredicate.Or,
        StructuralPredicate.Leaf {

    /**
     * Whether this node (locally) is malformed: an empty {@code And}/{@code Or} clause list (FR-010).
     * A {@code Leaf} is never structurally malformed (its key is non-blank by construction). This is a
     * LOCAL check — the validator walks the whole tree to detect malformedness anywhere.
     */
    boolean isStructurallyMalformed();

    /** All clauses must match (Lucene {@code MUST}). An empty clause list is malformed (FR-010). */
    record And(List<StructuralPredicate> clauses) implements StructuralPredicate {
        public And {
            Objects.requireNonNull(clauses, "And clauses");
            clauses = List.copyOf(clauses);
        }

        @Override
        public boolean isStructurallyMalformed() {
            return clauses.isEmpty();
        }
    }

    /** At least one clause must match (Lucene {@code SHOULD} min-1). An empty list is malformed. */
    record Or(List<StructuralPredicate> clauses) implements StructuralPredicate {
        public Or {
            Objects.requireNonNull(clauses, "Or clauses");
            clauses = List.copyOf(clauses);
        }

        @Override
        public boolean isStructurallyMalformed() {
            return clauses.isEmpty();
        }
    }

    /**
     * A key/value leaf. {@code key} is the reserved {@code kind} OR a declared structural attribute;
     * {@code glob} is the value to match ({@code *}/{@code ?} metacharacters; case-sensitive). A null
     * glob (a missing JSON value) is normalized to {@code ""}; a blank key is rejected.
     */
    record Leaf(String key, String glob) implements StructuralPredicate {
        public Leaf {
            if (key == null || key.isBlank()) {
                throw new IllegalArgumentException("structural leaf key must be non-blank");
            }
            key = key.trim();
            glob = glob == null ? "" : glob;
        }

        @Override
        public boolean isStructurallyMalformed() {
            return false;
        }
    }
}
