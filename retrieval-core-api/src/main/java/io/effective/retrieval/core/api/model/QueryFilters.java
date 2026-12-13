package io.effective.retrieval.core.api.model;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TreeSet;

/**
 * Feature 091a/091b: the six structured FILTER controls applied on the shared search path.
 *
 * <p>{@code kindFilter}/{@code producerFilter} are OR-of-values exact-equality set filters on the
 * indexed {@code kind}/{@code producer} keyword fields; {@code requiredTokens} is an AND presence
 * gate and {@code prohibitedTokens} an AND-NOT gate over the analyzer-tokenized {@code searchableText}
 * field; {@code testScope} narrows to production-only or test-only artifacts; {@code pathFilter} is an
 * OR-of-Ant-globs gate over the stored project-root-relative {@code sourceLocation} keyword field
 * (feature 091b). Each is implemented as a non-scoring Lucene {@code FILTER}/{@code MUST_NOT} clause,
 * so survivors keep their relative order (Gate-1 C1: BM25 absolute normalized scores may rescale, but
 * order/set are invariant).
 *
 * <p>The compact constructor NORMALIZES every set: nulls become empty, blank/whitespace-only entries
 * are dropped, duplicates are removed, and insertion order is preserved (a {@link LinkedHashSet}).
 * {@link #fingerprintComponent()} provides an order-INDEPENDENT, dedup-stable serialization for the
 * search cursor parameter fingerprint (Gate-1 C2). The {@code pathFilter} is always serialized as a
 * UNIFORM 6th {@code pa=} group (even when empty — D-3: not special-cased to be omitted) so a
 * pre-091b 5-component cursor replayed post-091b fails fingerprint equality and degrades gracefully.
 */
public record QueryFilters(
        Set<String> kindFilter,
        Set<String> producerFilter,
        Set<String> requiredTokens,
        Set<String> prohibitedTokens,
        TestScope testScope,
        Set<String> pathFilter
) {
    public QueryFilters {
        kindFilter = normalize(kindFilter);
        producerFilter = normalize(producerFilter);
        requiredTokens = normalize(requiredTokens);
        prohibitedTokens = normalize(prohibitedTokens);
        testScope = testScope == null ? TestScope.ANY : testScope;
        pathFilter = normalize(pathFilter);
    }

    /** The no-op filter set: every set empty, scope ANY, no path filter. */
    public static QueryFilters empty() {
        return new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of());
    }

    /** True when every filter is a no-op (no clause would be added to the query). */
    public boolean isEmpty() {
        return kindFilter.isEmpty()
                && producerFilter.isEmpty()
                && requiredTokens.isEmpty()
                && prohibitedTokens.isEmpty()
                && testScope == TestScope.ANY
                && pathFilter.isEmpty();
    }

    /**
     * Order-INDEPENDENT, dedup-stable serialization folded into the search cursor parameter
     * fingerprint (C2). Two {@code QueryFilters} built from the same value sets in any element
     * order yield the SAME component; a different value set or scope yields a DIFFERENT component.
     * Each set is sorted; the scope name is appended; field separators disambiguate all sets.
     *
     * <p>The serialization is INJECTIVE over the (kind, producer, required, prohibited, scope, path)
     * 6-tuple: each set element is length-prefixed ({@code <len>:<value>}) before joining, so a value
     * that itself contains the {@code ,}/{@code |} delimiters (e.g. {@code "a,b"}) cannot collide
     * with a different element decomposition (e.g. {@code "a"} + {@code "b"}). Reordering the SAME
     * set still yields the SAME component because each set is sorted before serialization.
     *
     * <p>Feature 091b (D-3): the {@code pa=} group is ALWAYS included, even for an empty
     * {@code pathFilter}, so the fingerprint is a uniform 6-component string. A pre-091b cursor
     * (5 components) replayed post-091b fails fingerprint equality and degrades to the first page
     * with {@code search.cursor_parameter_mismatch} — the safe degradation under the pre-public waiver.
     */
    public String fingerprintComponent() {
        return String.join("|",
                "k=" + sortedJoin(kindFilter),
                "p=" + sortedJoin(producerFilter),
                "r=" + sortedJoin(requiredTokens),
                "x=" + sortedJoin(prohibitedTokens),
                "s=" + testScope.name(),
                "pa=" + sortedJoin(pathFilter));
    }

    /**
     * Length-prefix each (sorted) value as {@code <utf16-length>:<value>} so that values containing
     * the {@code ,} join delimiter cannot collide with a different element decomposition. The
     * decoder is unambiguous: read the length, the colon, then exactly that many characters.
     */
    private static String sortedJoin(Set<String> values) {
        StringBuilder builder = new StringBuilder();
        boolean first = true;
        for (String value : new TreeSet<>(values)) {
            if (!first) {
                builder.append(',');
            }
            builder.append(value.length()).append(':').append(value);
            first = false;
        }
        return builder.toString();
    }

    private static Set<String> normalize(Set<String> values) {
        if (values == null || values.isEmpty()) {
            return Set.of();
        }
        LinkedHashSet<String> cleaned = new LinkedHashSet<>();
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                cleaned.add(value.trim());
            }
        }
        return Collections.unmodifiableSet(cleaned);
    }
}
