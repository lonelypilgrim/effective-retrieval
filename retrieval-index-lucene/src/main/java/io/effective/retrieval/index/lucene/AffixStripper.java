package io.effective.retrieval.index.lucene;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Feature 066 — domain-core extraction. Computes the interior "domain" tokens of an identifier by
 * splitting it via {@link CamelCaseTokenExpander#constituents} and dropping configured leading
 * prefix tokens and trailing suffix tokens. The search structural probe uses this to recognize a
 * framework-affixed type (e.g. {@code IbatisOrganizationDao}) as a strong match for a plain domain
 * query ({@code organization}).
 *
 * <p>WARNING: uses {@link CamelCaseTokenExpander#constituents} (ordered split tokens), NOT
 * {@code split()} which prepends the whole-lowercased original — that token would never match a
 * positional prefix/suffix and would silently defeat stripping.
 *
 * <p>Pure, deterministic, no shared state. Affix membership is matched case-insensitively via a
 * {@link Set} for O(1) lookup; output order follows the constituents.
 */
public final class AffixStripper {

    private AffixStripper() {}

    /**
     * The ordered lowercase domain-core tokens of {@code identifier} after dropping leading
     * {@code prefixes} and trailing {@code suffixes}. Would-empty guard: if stripping would empty
     * the list (the identifier is entirely affixes), the full ordered constituents are returned
     * unchanged. A null/blank identifier yields an empty list.
     */
    public static List<String> domainCore(String identifier, List<String> prefixes, List<String> suffixes) {
        List<String> tokens = CamelCaseTokenExpander.constituents(identifier);
        if (tokens.isEmpty()) {
            return List.of();
        }
        Set<String> prefixSet = lowerSet(prefixes);
        Set<String> suffixSet = lowerSet(suffixes);
        int start = 0;
        int end = tokens.size(); // exclusive
        while (start < end && prefixSet.contains(tokens.get(start))) {
            start++;
        }
        while (end > start && suffixSet.contains(tokens.get(end - 1))) {
            end--;
        }
        if (start >= end) {
            // Would-empty guard: keep the identifier findable by its literal tokens.
            return List.copyOf(tokens);
        }
        return List.copyOf(tokens.subList(start, end));
    }

    private static Set<String> lowerSet(List<String> values) {
        if (values == null || values.isEmpty()) {
            return Set.of();
        }
        Set<String> set = new HashSet<>();
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                set.add(value.toLowerCase(Locale.ROOT));
            }
        }
        return set;
    }
}
