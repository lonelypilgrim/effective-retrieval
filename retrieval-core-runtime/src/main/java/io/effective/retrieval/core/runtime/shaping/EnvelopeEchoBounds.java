package io.effective.retrieval.core.runtime.shaping;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.ToIntFunction;

/**
 * Feature 386 (ROADMAP #279, FR-001/FR-002/FR-005): the rules that stop a search response's size
 * growing with the length of the caller's query.
 *
 * <h2>What is bounded, and why these two</h2>
 *
 * <p>A census of every top-level key of a search payload at 200 versus 4,000 query characters moves
 * exactly two of them: {@code continuation.followupQuery}, which echoed the executed query verbatim
 * at 1.00 byte per character, and the {@code refinementHints} query-expansion entry, which carries
 * the issued token list. Nine other keys are byte-identical and {@code data} actually SHRINKS. A
 * third query-text carrier, {@code queryReduction}, is deliberately left alone: it is feature 384's
 * factual report of what actually ran, already bounded at 1,000 code points, and truncating it would
 * make that report inaccurate.
 *
 * <h2>The follow-up echo is all-or-nothing, and that is a correctness rule</h2>
 *
 * <p>{@code followupQuery} is formatted as a command — {@code search '<query>' --cursor
 * <pageInfo.cursor>}. A TRUNCATED query inside that string is not a shorter command, it is a WRONG
 * one: {@code SearchCursorCodec.fingerprint} folds the query into the cursor fingerprint, and a
 * mismatch makes the read model silently return offset 0 with a warning. An agent that did what the
 * field says would get page one, forever.
 *
 * <p>So the echo is never partially clipped. Either the whole query fits the budget, or the field
 * falls back to a symbolic placeholder — which is exactly how it already treats the cursor, whose
 * value it names as {@code <pageInfo.cursor>} rather than embedding. The caller still has its own
 * query, and {@code pageInfo.cursor} still carries the real cursor, so paging is unaffected.
 *
 * <h2>Why the budget has two terms</h2>
 *
 * <p>{@link #effectiveBudget} is the smaller of a fixed cap and what is left of the page. A share of
 * the remaining budget bounds nothing when the caller passes a large {@code maxResponseSize} — the
 * fixtures pass 1,000,000 — while a fixed cap alone can still overrun a caller who passed a small
 * one. The remaining term is computed against the page's structural ROW estimate, which is blind to
 * the envelope ({@code ResponseEstimator.ENVELOPE_BASE} counts the whole envelope as two bytes).
 * That blindness is why the absolute cap is load-bearing, and why this class can only promise the
 * ECHO fits, never the whole serialized payload.
 *
 * <h2>Why the two carriers share one budget</h2>
 *
 * <p>{@link #allowance} decides on the aggregate before allocating anything. Giving each carrier
 * {@code min(cap, remaining)} independently would spend the remaining budget once per carrier and
 * let the combined echo cross the cap anyway.
 *
 * @since 386
 */
public final class EnvelopeEchoBounds {

    private EnvelopeEchoBounds() {
    }

    /** The aggregate cap on echoed query text, in serialized wire bytes. */
    public static final int ECHO_BUDGET = 1024;

    /**
     * Feature 386: the symbolic stand-in for a query too long to echo. Angle brackets match the
     * follow-up command's existing {@code <pageInfo.cursor>} convention, so a reader sees a slot to
     * fill rather than text to run. Feature 390 promoted it here from {@code AgentSearchReadModel}
     * because the hint-term reference ({@link HintQueryTerms}) shares it.
     */
    public static final String QUERY_PLACEHOLDER = "<your original query>";

    /**
     * Bytes held back for the omission records before entries are filled.
     *
     * <p>{@code "omittedCount":99999} is about 21 bytes with its separator and
     * {@code "omittedQueryCharacters":99999} about 31. Charged only on the CLIPPED path, because
     * that is the only path on which either key is emitted — charging it unconditionally would
     * shrink the budget for responses that were never going to be clipped, and could push one over
     * into being clipped for no reason.
     *
     * <p>It matters because {@code omittedCount} lives INSIDE the expansion entry the budget is
     * measured over. Fill the entries first and add the key afterwards, and the entry overshoots its
     * budget while the token arithmetic still reconciles perfectly — a green assertion over a broken
     * bound.
     */
    public static final int OMISSION_RESERVE = 56;

    /** Seam id: the {@code followupQuery} echo. */
    static final String FOLLOWUP_ECHO = "followup_echo";

    /** Seam id: the query-expansion entry drop. */
    static final String EXPANSION_ENTRIES = "expansion_entries";

    /** Seam id: the {@code min(..., remaining)} term of the budget. */
    static final String REMAINING_CLAMP = "remaining_clamp";

    private static final Set<String> BOUND_IDS =
            Set.of(FOLLOWUP_ECHO, EXPANSION_ENTRIES, REMAINING_CLAMP);

    /**
     * Bounds disabled on THIS thread, for negative controls only.
     *
     * <p>A {@code ThreadLocal} rather than a static field because JUnit runs test classes
     * concurrently inside one JVM here, and a shared mutable switch would make one class's negative
     * control flake another class's assertions. The set ACCUMULATES rather than replaces: with
     * replace semantics, a loop that disables each bound in turn ends with exactly one disabled, and
     * an anti-vacuity control built on that loop silently asserts something else entirely (feature
     * 385 shipped that bug and it cost a real defect).
     */
    private static final ThreadLocal<Set<String>> DISABLED = ThreadLocal.withInitial(Set::of);

    /**
     * What each carrier may spend.
     *
     * @param followupEchoFits    whether the follow-up may carry the whole query; when false it must
     *                            fall back to a symbolic placeholder, never a truncated query
     * @param expansionEntryBytes wire bytes the expansion entry's token list may occupy
     * @param clipped             whether anything was withheld at all
     */
    public record EchoAllowance(boolean followupEchoFits, int expansionEntryBytes, boolean clipped) {
    }

    /**
     * The page's ceiling for echoed text: the smaller of the fixed cap and what is left of the
     * caller's byte budget once the rows are accounted for. Never negative.
     */
    public static int effectiveBudget(int maxResponseSize, int rowEstimate) {
        if (!isEnabled(REMAINING_CLAMP)) {
            return ECHO_BUDGET;
        }
        return Math.min(ECHO_BUDGET, Math.max(0, maxResponseSize - rowEstimate));
    }

    /**
     * Decide on the aggregate, then allocate.
     *
     * @param followupOverhead  non-echo bytes the follow-up carrier costs regardless (its JSON key
     *                          and the {@code " --cursor <pageInfo.cursor>"} framing), or 0 when the
     *                          carrier is not emitted at all
     * @param followupNeed      wire bytes the whole echoed query would cost, or 0 when not emitted
     * @param placeholderCost   wire bytes of the symbolic fallback used when the echo does not fit
     * @param expansionOverhead non-echo bytes the expansion entry costs when NOTHING is withheld --
     *                          exact, no margin, and the shorter of the two possible messages. This
     *                          is what the identity decision is priced against, because it is what
     *                          an unclipped hint actually costs.
     * @param expansionClipSurcharge the extra bytes an entry costs once something IS withheld: the
     *                          longer message and the modelling margin. Charged only inside the clip
     *                          branch, so it cannot be the thing that causes a clip.
     * @param expansionNeed     wire bytes the unclipped token list would cost
     */
    public static EchoAllowance allowance(int maxResponseSize, int rowEstimate,
            int followupOverhead, int followupNeed, int placeholderCost,
            int expansionOverhead, int expansionClipSurcharge, int expansionNeed) {

        // The NO-CLIP decision is taken against the ABSOLUTE budget, never the page-relative one.
        // That makes the identity boundary a property of the response's own shape -- "is the
        // unclipped echo at or below 1,024 bytes" -- rather than of the caller's maxResponseSize.
        //
        // Getting this wrong is not theoretical: an earlier version tested against the effective
        // budget, so a page already over its byte cap had zero remaining and clipped a TWENTY-EIGHT
        // character query to the empty string. A pre-existing envelope golden caught it. Nothing was
        // gained by that clip either -- such a page is over its cap by a kilobyte of envelope the
        // estimator never counted, which thirty bytes of echo cannot fix.
        //
        // Only what will ACTUALLY be emitted is charged. Both carriers are conditional -- the
        // follow-up on `hasMore`, the hint on the expansion differing from the whitespace split --
        // and charging an absent field once clipped responses that were inside the boundary.
        //
        // Nothing that appears ONLY on the clipped path may be priced into this decision -- not the
        // omission reserve, and not the clip surcharge (the longer message plus the modelling
        // margin). Charging either would make it the thing that causes the clip, and the response
        // would then carry an omission record it needed only because it had reserved room for one.
        // The gate found the surcharge still leaking in here after the reserve had been fixed: it
        // over-priced the check by about 37 bytes, so a response whose real aggregate was inside
        // 1,024 could still be clipped -- an FR-006 hole in the 200-to-400-character band.
        if (followupOverhead + followupNeed + expansionOverhead + expansionNeed <= ECHO_BUDGET) {
            return new EchoAllowance(true, expansionNeed, false);
        }

        // Clipping. THE UN-SHORTENABLE CARRIER IS FUNDED FIRST, and that ordering is the whole point.
        //
        // The follow-up is all-or-nothing: it is either the exact query or a placeholder, because a
        // truncated query inside a command string is a wrong command. The token list, by contrast,
        // degrades gracefully -- drop entries from the tail and what remains is still usable.
        //
        // An earlier version had this backwards: it dropped the follow-up unconditionally and handed
        // the ENTIRE remainder to the token list. So a 400-character query whose expansion needed
        // only a few dozen bytes lost its whole command while the shortenable carrier kept every
        // byte it wanted -- discarding the thing that cannot be partially saved in order to spare the
        // thing that can. The final review found it. Now the echo is kept whenever it fits at all,
        // and the token list absorbs the clip, which is what it is able to do.
        int budget = effectiveBudget(maxResponseSize, rowEstimate);
        int fixedCost = followupOverhead + expansionOverhead + expansionClipSurcharge + OMISSION_RESERVE;
        boolean fits = fixedCost + followupNeed <= budget;
        int expansionBudget = Math.max(0, budget - fixedCost
                - (fits ? followupNeed : placeholderCost));

        if (!isEnabled(FOLLOWUP_ECHO)) {
            fits = true;
        }
        if (!isEnabled(EXPANSION_ENTRIES)) {
            expansionBudget = expansionNeed;
        }
        return new EchoAllowance(fits, expansionBudget, true);
    }

    /**
     * The serialized cost of {@code value} as a JSON string body: UTF-8 bytes after escaping, with
     * no surrounding quotes.
     *
     * <p>Measured rather than approximated by {@code length()} because the two disagree in both
     * directions on real input. A quote, backslash, newline or tab costs two bytes; a control
     * character with no short escape costs six; an accented character costs two where it occupies
     * one Java char; a supplementary-plane code point costs TWELVE where it occupies two, because the
     * served mapper writes bytes and Jackson's UTF-8 generator escapes each surrogate as its own
     * {@code \\uXXXX}, a lone surrogate included. In the pinned Jackson 2.17.2 that escaping is
     * unconditional; later versions add an opt-in {@code COMBINE_UNICODE_SURROGATES_IN_UTF8}, which would
     * make this charge an over-estimate, never an under-one. A pasted stack trace is full of the first kind, which is
     * precisely the input this bound exists for.
     */
    public static int wireBytes(String value) {
        if (value == null || value.isEmpty()) {
            return 0;
        }
        int bytes = 0;
        for (int i = 0; i < value.length(); i++) {
            bytes += charWireBytes(value.charAt(i));
        }
        return bytes;
    }

    private static int charWireBytes(char c) {
        switch (c) {
            case '"':
            case '\\':
            case '\n':
            case '\r':
            case '\t':
            case '\b':
            case '\f':
                return 2;
            default:
                break;
        }
        if (c < 0x20) {
            return 6;
        }
        if (c < 0x80) {
            return 1;
        }
        if (c < 0x800) {
            return 2;
        }
        // Each surrogate is written as a six-byte \\uXXXX escape by the served (byte-writing) Jackson
        // generator, so a pair costs twelve. This used to charge two each, on the assumption that a
        // pair is emitted as its four raw UTF-8 bytes; feature 402's round-2 review measured the escape,
        // and an astral-plane id then overran every budget that priced it (an id of 45 such characters
        // was charged 256 bytes and served as 616).
        if (Character.isSurrogate(c)) {
            return 6;
        }
        return 3;
    }

    /**
     * The longest PREFIX of {@code entries} whose total cost fits {@code budget}, dropping whole
     * entries from the tail.
     *
     * <p>Never trims inside an entry. The query-expansion hint exists so an agent can re-issue one
     * of the terms it lists; a silently shortened identifier is a wrong identifier, not a bounded
     * one, and would send the agent after a symbol that does not exist. If not even the first entry
     * fits, the result is empty and the caller reports the whole list as omitted.
     */
    public static <T> List<T> fitEntries(List<T> entries, ToIntFunction<T> cost, int budget) {
        if (entries == null || entries.isEmpty() || budget <= 0) {
            return List.of();
        }
        List<T> kept = new ArrayList<>(entries.size());
        int used = 0;
        for (T entry : entries) {
            int entryCost = cost.applyAsInt(entry);
            if (used + entryCost > budget) {
                break;
            }
            used += entryCost;
            kept.add(entry);
        }
        return List.copyOf(kept);
    }

    static boolean isEnabled(String boundId) {
        return !DISABLED.get().contains(boundId);
    }

    /**
     * Disables one bound on this thread. Returns {@code false} for an unrecognised id.
     *
     * <p>Package-private on purpose: this is a test seam, and a public "turn the response-size guard
     * off" switch has no business in the released jar. Feature 385's equivalent seam is scoped the
     * same way, and its cross-module tests reach it by reflection.
     *
     * <p>The return value is not decoration. A negative control that misspelled an id would
     * otherwise disable nothing, then observe the bound still working and pass — asserting that a
     * guard which was never switched off still holds.
     */
    static boolean disableForTest(String boundId) {
        if (!BOUND_IDS.contains(boundId)) {
            return false;
        }
        Set<String> next = new LinkedHashSet<>(DISABLED.get());
        next.add(boundId);
        DISABLED.set(Set.copyOf(next));
        return true;
    }

    /**
     * Re-enables every bound on this thread.
     *
     * <p>Calls {@code remove()} rather than setting an empty set: JUnit reuses pool threads across
     * test classes, so a leaked entry would silently disable a bound for an unrelated class and turn
     * its assertions green for the wrong reason.
     */
    static void enableAllForTest() {
        DISABLED.remove();
    }

    /** How many bounds are active on this thread; lets a control assert it disabled all of them. */
    static int enabledCount() {
        return BOUND_IDS.size() - DISABLED.get().size();
    }
}
