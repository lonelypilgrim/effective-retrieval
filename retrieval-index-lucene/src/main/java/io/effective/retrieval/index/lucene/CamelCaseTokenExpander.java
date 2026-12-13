package io.effective.retrieval.index.lucene;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * CamelCase + snake_case + kebab-case identifier splitting, shipped for feature 052.
 *
 * <p><b>Correction (feature 351).</b> This class's original javadoc claimed it made a query like
 * {@code "container search"} match an artifact named {@code ContainerSearchService}. It never did,
 * and could not: the expansion ran at QUERY time only, while the index stored
 * {@code containersearchservice} as a single term under the stock analyzer. An inverted index
 * matches only where both sides agree on the token boundary, so splitting one side produced two
 * vocabularies that never meet, and every constituent issued here was a term the index had not
 * written.
 *
 * <p>Feature 351 fixed that by splitting the INDEX side, and the deferral this javadoc recorded —
 * <i>"the optional follow-up gated on the large enterprise corpus index-size measurement"</i> — is
 * discharged: that measurement was finally run on liferay-portal and is published under
 * {@code specs/351-identifier-aware-tokenization/evidence/}.
 *
 * <p><b>Where splitting happens now, per mode</b> ({@link TokenizationMode}):
 * <ul>
 *   <li>{@code legacy} — index side NOT split; this class still supplies the query-time union in
 *       {@code LuceneArtifactSearch.issuedBm25Tokens}, exactly as 052 shipped it, so the mode is
 *       byte-identical to the pre-351 build. The constituents still reach terms the index does not
 *       hold; that is the defect, preserved deliberately so the default path did not move.</li>
 *   <li>{@code identifier-aware} — the index side splits, via {@link IdentifierAnalyzers}, and this
 *       class is NOT consulted by BM25. Running both would double-expand and inflate
 *       {@code matchedTokens} with a vocabulary only one of them produced.</li>
 * </ul>
 *
 * <p>The class is not deprecated and is not going away: three call sites unrelated to BM25 use
 * {@link #split} and {@link #constituents} — the 052 leading-word probe variants, feature 119's
 * member ladder, and feature 066's affix/domain-core strip. Those operate on artifact NAMES through
 * a keyword field and never touch an analyzer, so they are correct under either mode.
 *
 * <p>Supported splits:
 * <ul>
 *   <li>CamelCase / PascalCase: {@code ContainerSearch → [container, search]}
 *   <li>snake_case: {@code container_search → [container, search]}
 *   <li>kebab-case: {@code container-search → [container, search]}
 *   <li>Acronym handling: {@code XMLParser → [xml, parser]}
 *   <li>Digits: {@code Apg42Result → [apg, 42, result]}
 * </ul>
 *
 * <p>Returns the constituent tokens plus the original lowercase form,
 * deduplicated. Idempotent for already-split inputs.
 */
public final class CamelCaseTokenExpander {

    private CamelCaseTokenExpander() {}

    /**
     * Split a single identifier into its constituent lowercase tokens.
     * Returns at least one entry (the lowercase original) even for
     * identifiers that don't split.
     */
    public static List<String> split(String identifier) {
        if (identifier == null || identifier.isBlank()) return List.of();
        Set<String> out = new LinkedHashSet<>();
        // The whole lowercased original first (existing contract), then the ordered constituents,
        // deduplicated by the LinkedHashSet.
        out.add(identifier.toLowerCase(Locale.ROOT));
        out.addAll(constituents(identifier));
        return new ArrayList<>(out);
    }

    /**
     * Feature 066: the ORDERED constituent tokens of an identifier (separator pieces × CamelCase
     * boundaries), lowercase, WITHOUT the whole-lowercased original that {@link #split} prepends.
     *
     * <p>WARNING: this is NOT {@link #split}. Affix/domain-core logic MUST use this accessor — the
     * whole-original token {@code split()} prepends is neither a prefix nor a suffix and would defeat
     * positional affix stripping. Duplicates are preserved (positional, not a set) so callers can
     * reason about leading/trailing positions; ordering is deterministic (split order).
     */
    static List<String> constituents(String identifier) {
        if (identifier == null || identifier.isBlank()) return List.of();
        List<String> out = new ArrayList<>();
        // Step 1: split on non-alphanumeric separators (snake/kebab/dots/slashes).
        String[] pieces = identifier.split("[^A-Za-z0-9]+");
        for (String piece : pieces) {
            if (piece.isEmpty()) continue;
            // Step 2: split each piece on CamelCase boundaries.
            for (String token : splitCamel(piece)) {
                if (!token.isEmpty()) out.add(token.toLowerCase(Locale.ROOT));
            }
        }
        return out;
    }

    /**
     * Expand a whitespace-separated query into constituent tokens.
     * Each whitespace-separated word is also CamelCase-expanded so a query
     * like {@code "ContainerSearchService"} produces
     * {@code [containersearchservice, container, search, service]}.
     */
    public static List<String> expandQuery(String query) {
        if (query == null || query.isBlank()) return List.of();
        Set<String> out = new LinkedHashSet<>();
        for (String word : query.trim().split("\\s+")) {
            out.addAll(split(word));
        }
        return new ArrayList<>(out);
    }

    private static List<String> splitCamel(String input) {
        // Insert spaces at CamelCase boundaries:
        //   ContainerSearch → "Container Search"
        //   XMLParser       → "XML Parser"
        //   parseXML        → "parse XML"
        //   Apg42Result     → "Apg 42 Result"
        // Boundaries: (1) lower→upper, (2) upper→upper-lower (acronym end), (3) letter↔digit.
        if (input.isEmpty()) return List.of();
        StringBuilder spaced = new StringBuilder();
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (i > 0) {
                char prev = input.charAt(i - 1);
                boolean prevLowerCurUpper = Character.isLowerCase(prev) && Character.isUpperCase(c);
                boolean prevUpperCurUpperLower = Character.isUpperCase(prev) && Character.isUpperCase(c)
                        && i + 1 < input.length() && Character.isLowerCase(input.charAt(i + 1));
                boolean letterDigitBoundary = (Character.isLetter(prev) && Character.isDigit(c))
                        || (Character.isDigit(prev) && Character.isLetter(c));
                if (prevLowerCurUpper || prevUpperCurUpperLower || letterDigitBoundary) {
                    spaced.append(' ');
                }
            }
            spaced.append(c);
        }
        List<String> tokens = new ArrayList<>();
        for (String t : spaced.toString().split("\\s+")) {
            if (!t.isEmpty()) tokens.add(t);
        }
        return tokens;
    }
}
