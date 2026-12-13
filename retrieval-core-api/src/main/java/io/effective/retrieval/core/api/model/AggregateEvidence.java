package io.effective.retrieval.core.api.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Feature 499: the one evidence rule shared by the platform's duplicate merge and by producers of
 * cross-file aggregate records (see {@code RetrievalPlugin.crossFileAggregateKinds()}).
 *
 * <p>Two operations, deliberately different:
 * <ul>
 *   <li>{@link #sortAndCap} is the ordinary duplicate merge's rule, moved here verbatim from the
 *       coordinator: sort by {@link #CANONICAL_ORDER}, then cap at {@link #CAP}. It collapses nothing,
 *       so an ordinary merge is byte-identical to what it was before this class existed.</li>
 *   <li>{@link #assemble} is the rule for an aggregate record and for each of its per-file
 *       contributions: collapse equal entries, sort by a <b>total</b> order, then cap. An equal entry
 *       carries no information beyond the first and would otherwise take a cap slot from a real site.</li>
 * </ul>
 *
 * <p>{@link #CANONICAL_ORDER} compares seven components and not {@code precision} (feature 338 added
 * that component after the order was fixed; adding it would reorder ordinary merges). Equality
 * ({@link Evidence#equals}) does compare {@code precision}, so {@link #assemble} keeps two entries that
 * differ only in precision, and orders them by precision last, which is what makes its order total and
 * therefore independent of the order the contributions arrived in.
 *
 * <p>Why the cap stays exact when each contribution is capped first: under one total order, an entry in
 * the first {@code CAP} of a union has fewer than {@code CAP} entries ahead of it in the union, hence
 * fewer than {@code CAP} ahead of it in its own contribution, so the contribution's own cap kept it.
 */
public final class AggregateEvidence {

    /** Evidence entries a merged or assembled record keeps. */
    public static final int CAP = 8;

    /**
     * The platform's evidence order: (sourcePath, lineStart, lineEnd, reason, snippet, producer,
     * confidence name), each nulls-first. Not total: it ignores {@code precision}.
     */
    public static final Comparator<Evidence> CANONICAL_ORDER = canonicalOrder();

    private static final Comparator<Evidence> TOTAL_ORDER = CANONICAL_ORDER.thenComparing(
            e -> e.precision() == null ? null : e.precision().name(),
            Comparator.nullsFirst(Comparator.naturalOrder()));

    private AggregateEvidence() {
    }

    /** The ordinary duplicate merge: sort by {@link #CANONICAL_ORDER}, cap at {@link #CAP}, collapse nothing. */
    public static List<Evidence> sortAndCap(Collection<Evidence> evidence) {
        if (evidence == null || evidence.isEmpty()) {
            return List.of();
        }
        List<Evidence> sorted = new ArrayList<>(evidence);
        sorted.sort(CANONICAL_ORDER);
        return List.copyOf(sorted.size() > CAP ? sorted.subList(0, CAP) : sorted);
    }

    /**
     * An aggregate record's (or contribution's) evidence: equal entries collapsed, then sorted by
     * {@link #CANONICAL_ORDER} with {@code precision} as the final key, then capped at {@link #CAP}.
     * The result depends only on the SET of entries given, never on their order.
     */
    public static List<Evidence> assemble(Collection<Evidence> evidence) {
        if (evidence == null || evidence.isEmpty()) {
            return List.of();
        }
        List<Evidence> distinct = new ArrayList<>(new LinkedHashSet<>(evidence));
        distinct.sort(TOTAL_ORDER);
        return List.copyOf(distinct.size() > CAP ? distinct.subList(0, CAP) : distinct);
    }

    private static Comparator<Evidence> canonicalOrder() {
        Comparator<String> nullsFirst = Comparator.nullsFirst(Comparator.naturalOrder());
        Comparator<Integer> nullsFirstInt = Comparator.nullsFirst(Comparator.naturalOrder());
        return Comparator
                .comparing(Evidence::sourcePath, nullsFirst)
                .thenComparing(Evidence::lineStart, nullsFirstInt)
                .thenComparing(Evidence::lineEnd, nullsFirstInt)
                .thenComparing(Evidence::reason, nullsFirst)
                .thenComparing(Evidence::snippet, nullsFirst)
                .thenComparing(Evidence::producer, nullsFirst)
                .thenComparing(e -> e.confidence() == null ? null : e.confidence().name(), nullsFirst);
    }
}
