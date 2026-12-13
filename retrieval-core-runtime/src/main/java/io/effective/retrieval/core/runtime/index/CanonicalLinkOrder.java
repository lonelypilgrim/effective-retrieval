package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Features 173 and 462 (ROADMAP #68): the snapshot's canonical link order, TOTAL over every link-record
 * component.
 *
 * <p>{@link Link#merge} is not commutative: on a confidence tie it keeps the earlier link, and it
 * concatenates evidence in list order. The snapshot builder folds links that share
 * {@code sourceId|type|targetId} pairwise in arrival order, so a merged survivor is a pure function of
 * the union only if this order leaves no two unequal records tied. The six leading keys (feature 173)
 * were not enough: one property key in several locale files yields links equal on all six that carry
 * different evidence, and a full and an incremental run then merged them in different orders (feature
 * 462). After the six keys this order compares confidence (enum declaration order), a canonical
 * rendering of the fields, the evidence list element by element, and only then generationId, so
 * {@code compare == 0} only for equal records, for the JSON-shaped values link fields carry (String,
 * Number, Boolean, enum, List, Set, Map, null). It is not claimed for arrays, which {@code equals}
 * compares by identity, or for values whose {@code toString} is identity- or iteration-order-based.
 * Field values are compared by their RUNTIME type, so a value that changes type through the fact-cache
 * JSON round trip (a Long that comes back as an Integer, a Set as a List) is a different record from
 * its fresh twin, and their relative order in a mixed-generation tie then follows the type tag. GenerationId is LAST on purpose: an incremental union
 * mixes cached links of the prior generation with freshly extracted ones, and generation ids are random,
 * so ranking on them before content would let a UUID, not the record, decide a merged evidence order
 * that a full run (one generation) decides by content. Links whose six keys differ keep their
 * feature-173 relative order.
 */
public final class CanonicalLinkOrder {

    private static final Comparator<String> NULLS_FIRST = Comparator.nullsFirst(Comparator.naturalOrder());

    private static final Comparator<Evidence> EVIDENCE = Comparator
            .comparing(Evidence::producer, NULLS_FIRST)
            .thenComparing(Evidence::sourcePath, NULLS_FIRST)
            .thenComparing(Evidence::lineStart, Comparator.nullsFirst(Comparator.<Integer>naturalOrder()))
            .thenComparing(Evidence::lineEnd, Comparator.nullsFirst(Comparator.<Integer>naturalOrder()))
            .thenComparing(Evidence::snippet, NULLS_FIRST)
            .thenComparing(Evidence::reason, NULLS_FIRST)
            .thenComparing(Evidence::confidence, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(Evidence::precision, Comparator.nullsFirst(Comparator.naturalOrder()));

    /** The total order; see the class javadoc. */
    public static final Comparator<Link> ORDER = Comparator
            .comparing(Link::sourceId, NULLS_FIRST)
            .thenComparing(Link::type, NULLS_FIRST)
            .thenComparing(Link::targetId, NULLS_FIRST)
            .thenComparing(Link::id, NULLS_FIRST)
            .thenComparing(Link::producer, NULLS_FIRST)
            .thenComparing(Link::reason, NULLS_FIRST)
            .thenComparing(Link::confidence)
            .thenComparing(link -> canonical(link.fields()))
            .thenComparing(Link::evidence, CanonicalLinkOrder::compareEvidence)
            .thenComparing(Link::generationId, NULLS_FIRST);

    private CanonicalLinkOrder() {
    }

    /** Returns a fresh list in {@link #ORDER}; the input is left untouched. */
    public static List<Link> sort(Collection<Link> links) {
        List<Link> ordered = new ArrayList<>(links);
        ordered.sort(ORDER);
        return ordered;
    }

    private static int compareEvidence(List<Evidence> left, List<Evidence> right) {
        int shared = Math.min(left.size(), right.size());
        for (int i = 0; i < shared; i++) {
            int c = EVIDENCE.compare(left.get(i), right.get(i));
            if (c != 0) {
                return c;
            }
        }
        return Integer.compare(left.size(), right.size());
    }

    /**
     * A type-tagged, unambiguous rendering of a field value. Map entries and set elements are sorted by
     * their own rendering, so iteration order (salted per JVM for {@code Map.of}/{@code Set.of}) never
     * reaches the result; lists and arrays keep their order. Strings are length-prefixed, so embedded
     * delimiters cannot make two different values render alike.
     */
    static String canonical(Object value) {
        StringBuilder out = new StringBuilder();
        render(value, out);
        return out.toString();
    }

    private static void render(Object value, StringBuilder out) {
        if (value == null) {
            out.append('N');
        } else if (value instanceof CharSequence text) {
            out.append('S').append(text.length()).append(':').append(text);
        } else if (value instanceof Map<?, ?> map) {
            List<String> entries = new ArrayList<>(map.size());
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                entries.add(canonical(entry.getKey()) + '=' + canonical(entry.getValue()));
            }
            entries.sort(Comparator.naturalOrder());
            out.append("M{").append(String.join(",", entries)).append('}');
        } else if (value instanceof Set<?> set) {
            List<String> elements = new ArrayList<>(set.size());
            for (Object element : set) {
                elements.add(canonical(element));
            }
            elements.sort(Comparator.naturalOrder());
            out.append("E[").append(String.join(",", elements)).append(']');
        } else if (value instanceof Collection<?> list) {
            out.append("L[");
            appendAll(list, out);
            out.append(']');
        } else if (value.getClass().isArray()) {
            List<Object> elements = new ArrayList<>();
            for (int i = 0, n = Array.getLength(value); i < n; i++) {
                elements.add(Array.get(value, i));
            }
            out.append('A').append(value.getClass().getComponentType().getName()).append('[');
            appendAll(elements, out);
            out.append(']');
        } else {
            String text = value instanceof Enum<?> e ? e.name() : value.toString();
            out.append('O').append(value.getClass().getName()).append(':')
                    .append(text.length()).append(':').append(text);
        }
    }

    private static void appendAll(Collection<?> values, StringBuilder out) {
        boolean first = true;
        for (Object element : values) {
            if (!first) {
                out.append(',');
            }
            first = false;
            render(element, out);
        }
    }
}
