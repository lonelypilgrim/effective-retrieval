package contract;

import io.effective.retrieval.core.api.model.QueryGuardBounds;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 393 (T002, ROADMAP #296): the adversarial population, in ONE place.
 *
 * <p>Every test in this feature reads its inputs from here, so a new character class is added once
 * and every assertion sees it (TQ-003). The population spans six axes: the seven invisible
 * characters feature 384 names, ASCII rules, box-drawing, leading non-searchable runs of 499 / 500 /
 * 501 code points, with and without a trailing identifier-blind body, and at and above
 * {@code THRESHOLD}.
 *
 * <p><strong>The eight pre-feature fail-opens are split into two named sets, and the split is
 * load-bearing.</strong> {@link #ANCHORED} holds the inputs where a letter or digit exists later in
 * the query — the re-anchored window closes those. {@link #NO_ANCHOR} holds the inputs with no
 * letter or digit anywhere — those are closed only when the terminal branch is replaced. Keeping
 * them apart is what stops one production edit being credited with the other's fix, which is the
 * exact failure this repository has recorded as "each fix left the next form open".
 */
public final class QueryGuardPassThroughFixture {

    private QueryGuardPassThroughFixture() {
    }

    /** The seven invisible code points feature 384 enumerates in {@code hasSearchableContent}'s javadoc. */
    public static final String NBSP = " ";
    public static final String ZWSP = "​";
    public static final String BOM = "﻿";
    public static final String FIGURE_SPACE = " ";
    public static final String NARROW_NBSP = " ";
    public static final String HANGUL_FILLER = "ㅤ";
    public static final String SOFT_HYPHEN = "­";
    /** Box-drawing: invisible to no one, but it carries no letter or digit. */
    public static final String BOX = "─";

    /**
     * A body with no extractable identifier: one long lowercase URL. Verified against
     * {@code QueryIdentifierExtractor.extract}, which returns an empty list for it — the extractor
     * is not being fooled here, it is being handed something it correctly does not recognise.
     */
    public static String identifierBlindBody() {
        return "https://example.internal.host/a/very/long/lowercase/path/" + "segment/".repeat(200);
    }

    /** A body the extractor DOES recognise, for the arms that must keep reducing by extraction. */
    public static String identifierBearingBody() {
        return "NullPointerException in PatientService\n"
                + "at org.openmrs.api.PatientServiceImpl.savePatient(PatientServiceImpl.java:42)\n".repeat(40);
    }

    /**
     * A query whose first {@code run} code points hold no letter or digit, followed by a body.
     *
     * <p>The run IS the first line, deliberately: the row that filed this feature described a blank
     * first line, and measurement showed the blank line is not part of the precondition (spec
     * finding 2). Building the population this way keeps the fixture honest about which conjunct
     * actually matters.
     */
    public static String leadingRun(String filler, int run, String body) {
        return filler.repeat(run) + "\n" + body;
    }

    // ---------------------------------------------------------------- the eight pre-feature fail-opens

    /**
     * Fail-opens where a letter or digit exists LATER in the query. The first-step window holds
     * nothing searchable, so today's fallback rejects it and {@code apply} returns the whole query.
     * Closed by the re-anchored window.
     */
    public static Map<String, String> anchored() {
        Map<String, String> cases = new LinkedHashMap<>();
        cases.put("asciiRuleThenUrl", leadingRun("-", 600, identifierBlindBody()));
        cases.put("nbspRunThenUrl", leadingRun(NBSP, 600, identifierBlindBody()));
        cases.put("zwspRunThenUrl", leadingRun(ZWSP, 600, identifierBlindBody()));
        cases.put("softHyphenRunThenUrl", leadingRun(SOFT_HYPHEN, 600, identifierBlindBody()));
        cases.put("boxDrawingRunThenUrl", leadingRun(BOX, 600, identifierBlindBody()));
        cases.put("mixedInvisibleRunThenUrl",
                leadingRun(NBSP + ZWSP + BOM + FIGURE_SPACE + NARROW_NBSP + SOFT_HYPHEN, 120, identifierBlindBody()));
        // Exactly BLANK_FALLBACK non-searchable code points (499 fillers + the newline): the first
        // input on the failing side of the measured boundary, and the FR-004a pair's other half.
        cases.put("runOf500ThenUrl", leadingRun("-", 499, identifierBlindBody()));
        // 501 fillers plus the newline: a leading run of 502, comfortably past the boundary. Named
        // for the filler count rather than the run length, unlike its sibling above, which is why
        // the comment says both.
        cases.put("runOf502ThenUrl", leadingRun("=", 501, identifierBlindBody()));
        // The extreme of the anchored class, named in the spec's Edge Cases: the ONLY letter is the
        // last code point of a paste that runs right up to feature 392's ceiling. The window anchors
        // on it and the executed query is one character long -- which is honest, because one
        // character is everything the caller sent that an index could match.
        cases.put("singleLetterAtTheVeryEnd", "-".repeat(QueryGuardBounds.CEILING - 1) + "a");
        return cases;
    }

    /**
     * Fail-opens with no letter or digit ANYWHERE. Today these return at step 1, before the length
     * test, at any length. Closed only when the terminal branch is replaced by the first-step window.
     */
    public static Map<String, String> noAnchor() {
        Map<String, String> cases = new LinkedHashMap<>();
        cases.put("dashesOnly", "-".repeat(5_000));
        cases.put("dashesAtCeilingMinusOne", "-".repeat(QueryGuardBounds.CEILING - 1));
        cases.put("mixedPunctuationOnly", "-=*#./|+".repeat(700));
        cases.put("nbspOnly", NBSP.repeat(2_000));
        cases.put("boxDrawingOnly", BOX.repeat(2_000));
        cases.put("whitespaceThenPunctuation", " ".repeat(QueryGuardBounds.OUTPUT_CAP + 200) + "-".repeat(300));
        return cases;
    }

    /** The union: every input that passes through unreduced on the pre-feature tree. */
    public static Map<String, String> failOpens() {
        Map<String, String> all = new LinkedHashMap<>(anchored());
        all.putAll(noAnchor());
        return all;
    }

    // ---------------------------------------------------------------- inputs this feature must NOT move

    /**
     * Inputs the guard already handles correctly. Every one of them is an identity obligation
     * (FR-005): same executed text, same reason, same term count, same pass-through.
     */
    public static Map<String, String> unmoved() {
        Map<String, String> cases = new LinkedHashMap<>();
        // Reduces by extraction today, above the threshold.
        cases.put("extractedFromRealReport", identifierBearingBody());
        cases.put("extractedWithLeadingRule", leadingRun("-", 200, identifierBearingBody()));
        // Reduces by the blank fallback today: the leading run stops ONE code point short of
        // BLANK_FALLBACK, so the first-step window still reaches the body. This is the arm the spec
        // gate's Critical was about -- it must keep today's bytes, not the re-anchored ones.
        cases.put("runOf499ThenUrl", leadingRun("-", 498, identifierBlindBody()));
        // Blank on String.isBlank() at any length: owned by search.empty_query_no_enumeration.
        cases.put("spacesOnlyAboveThreshold", " ".repeat(24_000));
        cases.put("spacesOnlyBelowThreshold", "   ");
        cases.put("tabsAndNewlinesOnly", "\t\n".repeat(700));
        // At or below THRESHOLD: nothing is reduced, on any input.
        cases.put("dashesAtThreshold", "-".repeat(QueryGuardBounds.THRESHOLD));
        cases.put("nbspBelowThreshold", NBSP.repeat(400));
        cases.put("shortIdentifier", "PatientService");
        cases.put("urlBelowThreshold", "https://example.internal.host/short/path");
        // Unicode calls U+3164 a letter, so hasSearchableContent agrees and this reduces by the
        // blank fallback today rather than failing open. Feature 384 recorded that decision
        // deliberately and this feature does not reopen it (spec Edge Cases).
        cases.put("hangulFillerRunThenUrl", leadingRun(HANGUL_FILLER, 600, identifierBlindBody()));
        return cases;
    }

    /** Every input in the population: 24 or more, across all six axes. */
    public static Map<String, String> all() {
        Map<String, String> everything = new LinkedHashMap<>(failOpens());
        everything.putAll(unmoved());
        return everything;
    }

    /**
     * Names of the inputs whose executed query must come from the FALLBACK rather than from
     * extraction, and which therefore carry the tighter {@code BLANK_FALLBACK} bound (C3).
     *
     * <p>{@code hangulFillerRunThenUrl} is deliberately NOT here, and the reason is measured:
     * U+3164 is a letter to Unicode, so the assembled title holds searchable content and the input
     * reduces by {@code extracted} — bounded by {@code OUTPUT_CAP}, not by {@code BLANK_FALLBACK}.
     * Asserting the tighter bound over it would fail for a reason that has nothing to do with this
     * feature.
     */
    public static Set<String> fallbackSubset() {
        Set<String> names = new java.util.LinkedHashSet<>(failOpens().keySet());
        names.add("runOf499ThenUrl");
        return names;
    }

    /** The row's own reproducer, kept separately so the story-level tests can name it. */
    public static String rowReproducer() {
        return "\n" + "-".repeat(600) + "\n" + identifierBlindBody();
    }

    /** Convenience for assertions that talk in code points. */
    public static int codePoints(String text) {
        return text == null ? -1 : text.codePointCount(0, text.length());
    }

    /** Every input, as JUnit arguments. */
    public static List<org.junit.jupiter.params.provider.Arguments> allAsArguments() {
        return all().entrySet().stream()
                .map(e -> org.junit.jupiter.params.provider.Arguments.of(e.getKey(), e.getValue()))
                .toList();
    }
}
