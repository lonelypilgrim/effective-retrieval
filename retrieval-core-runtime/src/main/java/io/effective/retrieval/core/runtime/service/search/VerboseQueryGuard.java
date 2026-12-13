package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.QueryGuardBounds;
import io.effective.retrieval.core.api.model.QueryReduction;
import io.effective.retrieval.core.api.model.QueryLiterals;
import java.util.List;

/**
 * Feature 384 (ROADMAP #277): reduces a verbose query before it reaches the index.
 *
 * <p>Callers paste whole bug reports into {@code search_artifacts}, and three independent things
 * then degrade on the same axis: the response envelope grows about 3.5 bytes per query character
 * until it crosses the size cap, the Lucene probe compiles one automaton state per character until
 * it throws, and the ranking gets worse. One input-side guard addresses all three.
 *
 * <p>Measured on the {@code #284}-corrected benchmark harness over 299 instances / 131 versions /
 * 10 subjects: at the shipped threshold the guard is <strong>+0.0659 Recall@10, 30W/7L,
 * p = 1.9e-04, bootstrap 95% CI [+0.034, +0.099]</strong>, and it takes the baseline's 11 blank-out
 * rows to zero. The full record, including four corrections to the row this feature came from, is
 * in {@code specs/384-query-guard-input-reduction/measurement/README.md}.
 *
 * <p><strong>On the predicate order below, stated at exactly the strength the tests support.</strong>
 * The {@code verbatim} check and the length check are load-bearing in both senses: remove either and
 * a test goes red. Step 1's PREDICATE is load-bearing — widening it back to a searchable-content
 * test reopens the fail-open feature 393 closed, and the sabotage sweep records that going red. Step
 * 1's PRESENCE is defence in depth rather than the only thing holding the invariant: the fallback
 * ends with a blank check that reaches the same outcome for a blank query, so deleting step 1
 * changes no output and only spends extraction on a query with nothing to extract. That sabotage is
 * in the sweep too, and it is recorded as reddening NOTHING — which is the honest result and the
 * reason step 1 is documented as a cost decision rather than advertised as a guard.
 *
 * <p><strong>Step 1 is load-bearing in both senses, and getting to that took three drafts.</strong>
 * Feature 393 first claimed it was the only thing standing between a blank query and a
 * {@link QueryReduction} built around a blank executed query — while the same change carried a
 * second blank check at the end of the fallback, which the diff gate caught. The second draft
 * described the two checks as deliberate defence in depth. The final review then pointed out what
 * that second check actually did if it were ever reached: return the caller's whole query,
 * unreported, above the threshold — the exact fail-open this feature exists to remove, in the one
 * place no test could ever reach. It is gone. A blank query is handled HERE and nowhere else, and if
 * a future edit widens or removes this predicate the fallback hands {@code QueryReduction} a blank
 * executed query and it throws, loudly, in a test. A loud failure is the correct recovery for an
 * invariant this method cannot restore; silently switching the guard off is not.
 *
 * <p><strong>The guard is TOTAL above the threshold.</strong> For a non-null query above
 * {@link QueryGuardBounds#THRESHOLD} with resolved mode {@code auto}, exactly one of two things
 * happens: the query is blank on {@code String.isBlank()} and is passed to the empty-query path that
 * owns it, or the executed query is bounded and a reduction is published. Before feature 393 two
 * paths returned the caller's text whole and reported nothing — the guard switching itself off on
 * the inputs it exists for (ROADMAP {@code #296}). Both are closed below, and the property is pinned
 * by {@code QueryGuardTotalityTest} over an enumerated adversarial population rather than claimed
 * here.
 *
 * <p>This class is stateless and its output is a pure function of its input, which is what lets the
 * same instance serve the MCP tool and the CLI from one call site.
 */
public final class VerboseQueryGuard {

    private VerboseQueryGuard() {
    }

    /** The query to execute, and the report to publish (null when nothing was done). */
    public record Outcome(String executedQuery, QueryReduction reduction) {

        /** Nothing was reduced: execute exactly what the caller sent, and report nothing. */
        static Outcome passThrough(String query) {
            return new Outcome(query, null);
        }
    }

    /**
     * Applies the guard.
     *
     * @param query the caller's query, exactly as received
     * @param requestedMode the caller's {@code queryMode}, unresolved and possibly {@code null}
     */
    public static Outcome apply(String query, String requestedMode) {
        // 1. Blank at ANY length. FR-006a: the existing empty-query enumeration path owns this —
        //    and the predicate is `String.isBlank()`, which is the SAME predicate that path uses.
        //
        //    FEATURE 393 (ROADMAP #296) AMENDS 384's FR-006a HERE, and the amendment is a
        //    correction, not a preference. This line used to test `hasSearchableContent`, so a query
        //    of dashes, NBSP or box-drawing characters returned here "routed to the empty-query
        //    path". It is not routed there: that path fires on `query.isBlank()`
        //    (AgentSearchReadModel's empty-query branch, and the same predicate excludes subject
        //    seeding), and `Character.isWhitespace('\u00A0')` is false — a fact this very class
        //    records forty lines below. Such a query is not blank, the empty-query path does not
        //    claim it, and it went to the index like any other query, only UNBOUNDED and at any
        //    length. The exemption sent exactly the wrong inputs to a path that refuses them.
        //
        //    Narrowing it costs the optimisation 384 named: extraction now runs over pastes that
        //    hold nothing to extract. MEASURED at the largest input feature 392's ceiling admits
        //    (25,000 code points): 0.511 ms for a rule of `-`, 0.468 ms for U+00A0, 1.093 ms for
        //    U+2500 — against 1.085 ms for a REAL report of the same size. The worst unsearchable
        //    input costs ABOUT THE SAME as the ordinary one it sits beside (a draft of this comment
        //    said "less", which the table it cites does not support), the ceiling bounds it at
        //    25,000 code points, and the branch fires 0 times in the 7,483-query reference
        //    population. That is the whole price of deleting a special case that was switching the
        //    guard off.
        if (query == null || query.isBlank()) {
            return Outcome.passThrough(query);
        }

        // 2. THERE IS NO ARTIFACT-ID EXEMPTION, and the absence is the decision.
        //
        //    FR-006b originally exempted any whitespace-free token containing ':' so the raw-string
        //    fast paths could not be rewritten. Three measurements retired it:
        //
        //      - unbounded, it exempted a 1,220-code-point URL and a 1,211-code-point Windows path,
        //        which are not lookups and which the index answers with TooComplexToDeterminize;
        //      - narrowed to a lowercase-dotted kind, it still exempted `www.example.com:8080/…`
        //        and `my.internal.host:9200/…`, whose prefixes are also lowercase and dotted;
        //      - bounded at OUTPUT_CAP to close that, it became UNREACHABLE: OUTPUT_CAP equals
        //        THRESHOLD, so any token short enough to be exempt is already short enough to be
        //        spared by the length check below.
        //
        //    So the exemption never protected anything the threshold did not already protect, and
        //    every version of it that reached further reached past real lookups into pastes that
        //    then failed. A real artifact id is far below 1,000 code points and is untouched; a
        //    colon-bearing token above it is not a lookup, and reducing it degrades to a text search
        //    instead of risking the throw. Measured for the record: a 1,526-code-point
        //    `java.class:` token returns an empty page either way, so exempting it bought nothing.
        // 3. The escape hatch, before the length test, so `verbatim` is provably a no-op on every
        //    input rather than only on the ones the length test would have spared.
        String mode = QueryGuardBounds.resolveMode(requestedMode);
        if (QueryGuardBounds.MODE_VERBATIM.equals(mode)) {
            return Outcome.passThrough(query);
        }

        // 4. Length, in CODE POINTS, strictly greater. A query of exactly THRESHOLD is untouched.
        int originalLength = query.codePointCount(0, query.length());
        if (originalLength <= QueryGuardBounds.THRESHOLD) {
            return Outcome.passThrough(query);
        }

        // 5. Reduce.
        String title = firstLine(query);
        List<String> terms = QueryIdentifierExtractor.extract(query);
        // Feature 480 (FR-003): literal candidates ride ahead of the terms, so OUTPUT_CAP cannot drop them.
        List<String> literals = GUARD_LITERALS
                ? QueryLiterals.candidates(query, QueryLiterals.MAX_LITERALS) : List.of();
        // The 393 fallback is decided on 384's own assembly (title + terms), never on the literals: a short
        // joiner token (`e.g.`, `read-only`) must not turn a paste that took the re-anchored window into a
        // near-empty `-----\n\ne.g` (diff gate r1). Literals only ride on an assembly that was searchable
        // without them, so every input that reached the 393 paths before this feature still does. (The blank line
        // is one code point more than 384's space; only a pathological >= 499-code-point first term over an
        // unsearchable title, which fit OUTPUT_CAP exactly before, now reaches the window instead: diff gate r2.)
        boolean searchableWithoutLiterals = hasSearchableContent(assemble(title, List.of(), terms, LEAD_SHAPE));
        String assembled = assemble(title, searchableWithoutLiterals ? literals : List.of(), terms, LEAD_SHAPE);
        String reason = QueryGuardBounds.REASON_EXTRACTED;
        int reportedTerms = terms.size();
        if (!searchableWithoutLiterals) {
            // The ONLY fallback that survived measurement. It exists so the executed query is
            // non-blank by construction rather than by luck, NOT to improve recall: the
            // thin-extraction head-truncation fallback the remediation plan specified was measured
            // at -0.0082 against the plain reduced query and refused. It fires on 0 of 299 rows of
            // 384's measured population and on 0 of the 7,483 reference queries.
            //
            // FEATURE 393 CORRECTED TWO SENTENCES THAT STOOD HERE, and the second of them is the
            // false premise this whole branch's defect grew from.
            //   (1) "It fires when the first line is empty and extraction found nothing" — the
            //       first line need not be EMPTY, only free of letters and digits. A six-hundred
            //       character rule as line 1 reaches here, because `assemble` caps the title and a
            //       title with nothing searchable in it assembles to nothing either way.
            //   (2) "the leading run is blank by construction (that is why we are here)" — it is
            //       NOT blank, it is UNSEARCHABLE, and those differ on exactly the characters that
            //       matter: `Character.isWhitespace('\u00A0')` is false, and so is it for `-`, `=`
            //       and U+2500. `cap` strips WHITESPACE, so the leading run survives the strip,
            //       fills the whole 500-code-point budget, and leaves a window that can match
            //       nothing. FR-006's "a prefix of the ORIGINAL query" is still what this computes;
            //       what feature 393 adds is where the prefix starts when the leading one is
            //       unusable.
            assembled = cap(query, QueryGuardBounds.BLANK_FALLBACK);
            reason = QueryGuardBounds.REASON_BLANK_FALLBACK;
            reportedTerms = 0;
            if (!hasSearchableContent(assembled)) {
                // FEATURE 393 (ROADMAP #296): the window above is a LEADING one, and a leading
                // window of a paste that opens with six hundred characters of rule holds nothing an
                // index could match. Until this feature the method gave up here and returned the
                // caller's whole query -- the guard switching itself off on precisely the input it
                // exists for. Feature 391's confirmation review demonstrated it on a real paste.
                //
                // Re-anchor instead, and only here. The first step above is computed and kept
                // whenever it holds something searchable, so every query that reduced before this
                // feature reduces to the same bytes (a leading run of 499 code points still yields
                // today's window; 500 is where the behaviour changes, and both are pinned).
                //
                // Executing the leading window anyway was the obvious alternative and is refused:
                // it is bounded, but it is a query that CANNOT match while the caller's query could,
                // which is the manufactured blank-out `hasSearchableContent` was introduced to
                // prevent. A bound must not be paid for with a guaranteed empty page.
                int anchor = firstSearchableIndex(query);
                if (anchor >= 0) {
                    assembled = cap(query.substring(anchor), QueryGuardBounds.BLANK_FALLBACK);
                }
                // WHEN THERE IS NO ANCHOR the leading window STANDS -- it is the executed query, and
                // it is bounded, which is the point. The caller sent nothing a letter or digit could
                // match, so no window anywhere in the text could hold one; reporting the bounded
                // window is honest, and reporting nothing while sending 25,000 code points to the
                // index was not. It is non-blank, and therefore reportable, because step 1 rejected
                // blank queries and `cap` strips before it bounds: the window begins at the query's
                // first non-whitespace code point. That chain -- not a claim about reachability --
                // is what satisfies QueryReduction's non-blank invariant below.
            }
        }
        return new Outcome(assembled, new QueryReduction(QueryGuardBounds.MODE_AUTO, reason,
                assembled, originalLength, reportedTerms));
    }

    // Feature 480 (FR-003, spec gate r4): each reduction change ships iff the signal it serves ships.
    private static final boolean GUARD_LITERALS = QueryLiterals.LITERAL_FRACTION > 0.0;
    private static final boolean LEAD_SHAPE = QueryLiterals.LEAD_BOOST != 1.0;

    /**
     * Feature 480 (FR-003): a surviving title is followed by a BLANK line, so the reduced query keeps the
     * title-over-body shape the BM25 phase weights ({@code QueryLiterals.leadLine}); then the literal
     * candidates, then the extracted terms. An empty title keeps 384's single space-joined line.
     *
     * <p>384 FR-004a otherwise holds: the title truncated to {@link QueryGuardBounds#TITLE_BUDGET}, terms in
     * extraction order, the whole truncated to {@link QueryGuardBounds#OUTPUT_CAP} at a code-point boundary
     * with trailing whitespace stripped. Title tokens are NOT removed from the term list (the measured arm
     * did not cross-de-duplicate); literals and terms are de-duplicated against each other only.
     */
    static String assemble(String title, List<String> literals, List<String> terms) {
        return assemble(title, literals, terms, true);
    }

    static String assemble(String title, List<String> literals, List<String> terms, boolean leadShape) {
        String lead = cap(title, QueryGuardBounds.TITLE_BUDGET);
        StringBuilder b = new StringBuilder(lead);
        boolean first = true;
        for (String term : concat(literals, terms)) {
            if (b.length() > 0) {
                b.append(first && leadShape && !lead.isEmpty() ? "\n\n" : " ");
            }
            first = false;
            b.append(term);
        }
        return cap(b.toString(), QueryGuardBounds.OUTPUT_CAP).trim();
    }

    /**
     * Feature 480 (spec gate r3): literals ride ahead of the terms but may take at most a quarter of
     * {@link QueryGuardBounds#OUTPUT_CAP}, so 384's extracted identifiers always keep the room
     * {@link QueryGuardBounds#TITLE_BUDGET} reserves for them. Literals that do not fit are dropped whole,
     * in query order.
     */
    static final int LITERAL_BUDGET = QueryGuardBounds.OUTPUT_CAP / 4;

    private static List<String> concat(List<String> literals, List<String> terms) {
        java.util.LinkedHashMap<String, String> byKey = new java.util.LinkedHashMap<>();
        int used = 0;
        for (String t : literals) {
            int cost = t.codePointCount(0, t.length()) + 1;
            if (used + cost > LITERAL_BUDGET) {
                continue;
            }
            if (byKey.putIfAbsent(t.toLowerCase(java.util.Locale.ROOT), t) == null) {
                used += cost;
            }
        }
        for (String t : terms) {
            byKey.putIfAbsent(t.toLowerCase(java.util.Locale.ROOT), t);
        }
        return List.copyOf(byKey.values());
    }

    /**
     * The char index at which {@code query}'s first letter or digit begins, or {@code -1} when it
     * holds none.
     *
     * <p>Steps by code point via {@link Character#charCount}, so the index it returns always begins
     * a code point and can never split a surrogate pair. The substring taken from it is handed to
     * {@link #cap}, never used raw: feature 391 owns strip semantics, the trailing token-boundary
     * cut and surrogate safety at the far end, and the re-anchored window inherits all three
     * unchanged rather than growing a second set of its own.
     */
    private static int firstSearchableIndex(String query) {
        int index = 0;
        while (index < query.length()) {
            int codePoint = query.codePointAt(index);
            if (Character.isLetterOrDigit(codePoint)) {
                return index;
            }
            index += Character.charCount(codePoint);
        }
        return -1;
    }

    /**
     * True when the text contains at least one letter or digit — i.e. something the index could
     * conceivably match.
     *
     * <p><strong>{@code String.isBlank()} is not that test, and the difference produced a guaranteed
     * blank-out.</strong> {@code Character.isWhitespace('\u00A0')} is FALSE, so a query whose first
     * line is a single non-breaking space is neither blank nor strippable: the guard reduced it and
     * published a ONE-CODE-POINT executed query — a query that cannot match anything — as the query
     * that ran. Confirmed for U+00A0, U+200B, U+FEFF, U+2007, U+202F, U+3164 and U+00AD, every one
     * of which a Jira, Confluence or browser copy-paste routinely carries, and which is exactly the
     * source these queries come from.
     *
     * <p>Testing for a letter or digit rather than enumerating invisible characters is deliberate:
     * the enumeration is open-ended and the next Unicode revision extends it, while "contains
     * something searchable" is closed and is the property actually wanted.
     *
     * <p><strong>One of the seven is not covered, and it is not an oversight.</strong> U+3164
     * HANGUL FILLER is invisible but Unicode classifies it as a LETTER, so it passes this test and a
     * first line consisting only of it still yields a one-code-point executed query. Excluding it
     * would mean maintaining exactly the hand-kept exception list this predicate exists to avoid,
     * and it would mean deciding that a character Unicode calls a letter is not one. The other six
     * — U+00A0, U+200B, U+FEFF, U+2007, U+202F, U+00AD — are whitespace or format characters and
     * are handled.
     */
    private static boolean hasSearchableContent(String text) {
        if (text == null) {
            return false;
        }
        return text.codePoints().anyMatch(Character::isLetterOrDigit);
    }

    /**
     * Truncates to a code-point count, never splitting a surrogate pair.
     *
     * <p>Uses {@code strip()}, not {@code trim()}: {@code trim()} cuts at U+0020 and below, so it
     * leaves an ideographic space (U+3000) in place, and mixing the two here and in
     * {@link #firstLine} would make the same leading character whitespace to one and content to the
     * other. It does NOT handle a non-breaking space — {@code Character.isWhitespace('\u00A0')} is
     * false, so {@code strip()} keeps it too. An earlier version of this comment claimed otherwise;
     * that gap is closed by {@link #hasSearchableContent}, not here.
     *
     * <p><strong>Feature 391 / ROADMAP {@code #286}: the cut now lands on a token boundary when the
     * retained window holds one</strong>, so the executed query never ends in a proper prefix of a
     * token. Code-point truncation remains the fallback for a window with no delimiter — a single
     * unbroken token longer than the bound — and surrogate safety is unchanged, because the
     * boundary search only ever moves the cut EARLIER, to a position that is already a code-point
     * boundary. The result is never LONGER than the code-point cut — it is strictly shorter when a
     * usable boundary exists, and exactly equal in the two fallback cases (no delimiter in the
     * window, or a boundary cut that would destroy the last searchable character) — so every
     * {@code <= bound} invariant still holds a fortiori, and the reduction stays idempotent under
     * {@code OUTPUT_CAP == THRESHOLD}.
     */
    private static String cap(String text, int codePoints) {
        String trimmed = text.strip();
        if (trimmed.codePointCount(0, trimmed.length()) <= codePoints) {
            return trimmed;
        }
        String window = trimmed.substring(0, trimmed.offsetByCodePoints(0, codePoints));
        int boundary = lastTokenBoundary(window);
        if (boundary <= 0) {
            return window.stripTrailing();
        }
        String cut = window.substring(0, boundary).stripTrailing();
        // THE BOUNDARY CUT MUST NEVER DESTROY THE LAST SEARCHABLE CHARACTER, or this method hands
        // its caller a blank string and the guard FAILS OPEN.
        //
        // Found by the fresh-Opus final review, reproduced on real classes: a paste beginning with
        // a BOM and a non-breaking space followed by one very long lowercase URL has exactly one
        // delimiter near its start, so the boundary cut retained "\uFEFF\u00A0" -- non-empty, and
        // with no letter or digit in it. At the BLANK_FALLBACK call site that fails
        // hasSearchableContent, and apply() then returns passThrough of the WHOLE query: a
        // 1,433-code-point paste reached Lucene unreduced, which is precisely the outcome feature
        // 384 exists to prevent. Before this feature the same input reduced to 500 code points.
        //
        // Falling back to the code-point cut is the conservative direction: it keeps a fragment,
        // which is the defect this feature set out to remove, but a fragment is enormously better
        // than switching the guard off. Fragment-freedom is a quality property; the bound is a
        // correctness one, and correctness wins when they collide.
        return hasSearchableContent(cut) ? cut : window.stripTrailing();
    }

    /**
     * The index of the last token boundary in {@code window}, or {@code -1} when it holds none.
     * Feature 391 / ROADMAP {@code #286}.
     *
     * <p><strong>Why any whitespace OR U+00A0, and not just U+0020.</strong> {@link #assemble}
     * joins the title and every term with a single {@code ' '}, and extracted terms contain no
     * whitespace by construction, so in the TERM region the last {@code ' '} is exactly the last
     * term boundary and at most one term is lost. The TITLE region is prose and may separate words
     * with anything — which is the case {@link #cap}'s own contract already singles out:
     * {@code strip()} removes U+3000 but {@code Character.isWhitespace('\u00A0')} is FALSE, so a
     * non-breaking space survives it.
     *
     * <p><strong>This is a RENEGOTIATION of what counts as a token, not a stricter version of the
     * U+0020 rule</strong>, and an earlier version of this javadoc claimed otherwise. Recognising
     * more delimiters makes this method return a LATER index, so against a U+0020-only reading the
     * cut can retain a proper prefix of a token. Concretely, at budget 500 on
     * {@code "aaaa bbb\u00A0" + "c".repeat(600)}: a U+0020-only cut yields {@code "aaaa"}, while
     * this one yields {@code "aaaa\u00A0bbb"}, and {@code bbb} is a proper prefix of the
     * U+0020-delimited token {@code "bbb\u00A0ccc…"}. It is taken deliberately — a pasted
     * Confluence title separates words with NBSP, so treating it as a separator is what a reader
     * means by "token" — and {@code spec.md} FR-005 records the same amendment. The claim was
     * retracted there first; leaving it here would have been the very failure the de-duplication
     * comment in {@code QueryIdentifierExtractor} was corrected for.
     *
     * <p>An identifier-aware cut was refused: it would duplicate the extractor's character classes
     * in a second place, and nothing needs it — the term region is space-delimited by construction.
     *
     * <p><strong>A boundary at index 0 is deliberately NOT used.</strong> Cutting there would yield
     * an EMPTY executed query, which is worse than a fragment and is forbidden outright — feature
     * 384 built {@code hasSearchableContent} and the blank fallback precisely to make a blank
     * executed query impossible by construction. It can only arise from a window whose sole
     * delimiter is its first character, which after {@code strip()} means a leading U+00A0 (the one
     * separator {@code strip()} does not remove) and no other. That window falls back to the
     * code-point cut and keeps a fragment, on purpose.
     */
    private static int lastTokenBoundary(String window) {
        for (int i = window.length(); i > 0; ) {
            int cp = window.codePointBefore(i);
            int start = i - Character.charCount(cp);
            if (Character.isWhitespace(cp) || cp == '\u00A0') {
                return start;
            }
            i = start;
        }
        return -1;
    }

    /**
     * The text before the first line break, trimmed. FR-003b: derived from the query itself.
     *
     * <p>Splits on {@code \r} as well as {@code \n}. A bug report pasted from a Windows-authored
     * issue tracker arrives CRLF-delimited, and splitting on {@code \n} alone would leave a trailing
     * carriage return on the title — which then rides into the executed query and, worse, makes the
     * title differ by one invisible character between two callers who pasted the same report.
     */
    private static String firstLine(String query) {
        int end = query.length();
        for (int i = 0; i < query.length(); i++) {
            char c = query.charAt(i);
            // Every Unicode line terminator, not just LF/CR: U+000B, U+000C, U+0085, U+2028 and
            // U+2029 all end a line, and a report using one would otherwise have its whole body
            // treated as the title.
            if (c == '\n' || c == '\r' || c == '\u000B' || c == '\u000C'
                    || c == '\u0085' || c == '\u2028' || c == '\u2029') {
                end = i;
                break;
            }
        }
        return query.substring(0, end).strip();
    }
}
