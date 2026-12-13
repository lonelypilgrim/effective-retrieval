package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.QueryGuardBounds;
import io.effective.retrieval.core.api.model.QueryLiterals;
import io.effective.retrieval.core.runtime.service.search.VerboseQueryGuard;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 393 (T004, ROADMAP #296): the guard's TOTALITY above the threshold, and the identity of
 * everything it already handled.
 *
 * <p>Contract C1: for every non-null query above {@code THRESHOLD} in {@code auto} mode, either the
 * query is blank on {@code String.isBlank()} and is passed through, or the executed query is at most
 * {@code OUTPUT_CAP} code points and a reduction is returned. There is no third outcome — and this
 * class is where that statement is enforced, because the production code no longer contains a branch
 * that could describe one (FR-007).
 *
 * <p><strong>Two bounds, asserted separately (C1 and C3).</strong> {@code OUTPUT_CAP} holds over the
 * whole population; the tighter {@code BLANK_FALLBACK} holds only over the inputs that reach the
 * fallback. An input that extracts successfully is bounded by the wider one, so a single 500-code-point
 * assertion across the population would fail for a reason unrelated to this feature.
 *
 * <p><strong>The identity goldens were captured from the PRE-FEATURE tree</strong>
 * ({@code /393/identity-goldens.tsv}, base commit {@code afff271d3}) — a golden generated after the
 * fallback changed would pin post-fix bytes and could not detect a drift on the very paths this
 * feature promises not to move.
 */
class QueryGuardTotalityTest {

    // ------------------------------------------------------------------ C1: totality

    @Test
    void everyOverThresholdAutoQueryIsEitherBlankOrBounded() {
        Map<String, String> unbounded = new LinkedHashMap<>();
        Map<String, String> unreported = new LinkedHashMap<>();
        QueryGuardPassThroughFixture.all().forEach((name, query) -> {
            int length = QueryGuardPassThroughFixture.codePoints(query);
            VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(query, "auto");
            if (length <= QueryGuardBounds.THRESHOLD) {
                // Branch: the length test. Nothing is reduced at or below THRESHOLD, on any input.
                assertThat(outcome.executedQuery()).as("%s: at or below THRESHOLD", name).isEqualTo(query);
                assertThat(outcome.reduction()).as("%s: at or below THRESHOLD", name).isNull();
                return;
            }
            if (query.isBlank()) {
                // Branch: step 1. Owned by search.empty_query_no_enumeration, and a blank executed
                // query is something QueryReduction cannot carry.
                assertThat(outcome.executedQuery()).as("%s: blank, passed to its owner", name).isEqualTo(query);
                assertThat(outcome.reduction()).as("%s: blank, passed to its owner", name).isNull();
                return;
            }
            // Branch: reduction. This is the conjunction C1 exists for.
            if (QueryGuardPassThroughFixture.codePoints(outcome.executedQuery()) > QueryGuardBounds.OUTPUT_CAP) {
                unbounded.put(name, length + " code points in, "
                        + QueryGuardPassThroughFixture.codePoints(outcome.executedQuery()) + " out");
            }
            if (outcome.reduction() == null) {
                unreported.put(name, length + " code points, no queryReduction");
            }
        });
        assertThat(unbounded).as("queries above THRESHOLD whose executed text exceeds OUTPUT_CAP").isEmpty();
        assertThat(unreported).as("queries above THRESHOLD served with no reduction record").isEmpty();
    }

    @Test
    void theFifteenPreFeatureFailOpensAreClosedAndNamed() {
        // The two sets are asserted separately BECAUSE they are closed by different production edits
        // (the re-anchored window, and the replaced terminal). Merging them would let one edit be
        // credited with the other's fix.
        assertThat(QueryGuardPassThroughFixture.anchored()).hasSize(9);
        assertThat(QueryGuardPassThroughFixture.noAnchor()).hasSize(6);
        assertClosed(QueryGuardPassThroughFixture.anchored(), "ANCHORED (closed by the re-anchored window)");
        assertClosed(QueryGuardPassThroughFixture.noAnchor(), "NO_ANCHOR (closed by the replaced terminal)");
    }

    private static void assertClosed(Map<String, String> cases, String set) {
        cases.forEach((name, query) -> {
            VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(query, "auto");
            assertThat(outcome.reduction())
                    .as("%s / %s: passed through unreduced", set, name)
                    .isNotNull();
            assertThat(QueryGuardPassThroughFixture.codePoints(outcome.executedQuery()))
                    .as("%s / %s: executed length", set, name)
                    .isLessThanOrEqualTo(QueryGuardBounds.BLANK_FALLBACK);
            assertThat(outcome.reduction().originalLength())
                    .as("%s / %s: the CALLER's length is reported, not the window's", set, name)
                    .isEqualTo(QueryGuardPassThroughFixture.codePoints(query));
            assertThat(outcome.reduction().executedQuery())
                    .as("%s / %s: every one of these was executed VERBATIM before this feature, so an "
                            + "executed query equal to the input would be the defect still present", set, name)
                    .isNotEqualTo(query);
        });
    }

    // ------------------------------------------------------------------ C3: the fallback's own bound

    @Test
    void everyFallbackOutcomeCarriesTheTighterBoundAndTheSharedReason() {
        Map<String, String> all = QueryGuardPassThroughFixture.all();
        QueryGuardPassThroughFixture.fallbackSubset().forEach(name -> {
            String query = all.get(name);
            assertThat(query).as("fallbackSubset names an input the population does not hold: %s", name).isNotNull();
            VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(query, "auto");
            assertThat(outcome.reduction()).as("%s: reached the fallback", name).isNotNull();
            assertThat(outcome.reduction().reason())
                    .as("%s: one fallback, one reason (FR-003a)", name)
                    .isEqualTo(QueryGuardBounds.REASON_BLANK_FALLBACK);
            assertThat(outcome.reduction().extractedTermCount())
                    .as("%s: extraction found nothing, which is why this branch was reached", name)
                    .isZero();
            assertThat(QueryGuardPassThroughFixture.codePoints(outcome.executedQuery()))
                    .as("%s: the fallback's own bound is BLANK_FALLBACK, not OUTPUT_CAP", name)
                    .isLessThanOrEqualTo(QueryGuardBounds.BLANK_FALLBACK);
        });
    }

    @Test
    void aFallbackWindowHoldsSomethingSearchableWheneverTheQueryDid() {
        QueryGuardPassThroughFixture.anchored().forEach((name, query) -> {
            VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(query, "auto");
            assertThat(searchable(query)).as("%s: the fixture input itself must hold a letter or digit", name).isTrue();
            // Asserted on the REDUCTION, not on the outcome. A pass-through preserves searchability
            // for free -- on the pre-feature tree this whole test passed for exactly that reason,
            // with both arms taking the same branch (TQ-006). Demanding a window is what makes it
            // an assertion about the window.
            assertThat(outcome.reduction()).as("%s: there must BE a window to talk about", name).isNotNull();
            assertThat(searchable(outcome.reduction().executedQuery()))
                    .as("%s: executing a window with nothing searchable in it is a manufactured blank-out", name)
                    .isTrue();
        });
        // The other side of the same rule: where the caller sent nothing searchable, no window can
        // find any, and the executed text is honestly unsearchable rather than invented.
        QueryGuardPassThroughFixture.noAnchor().forEach((name, query) -> {
            VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(query, "auto");
            assertThat(searchable(query)).as("%s: fixture input holds nothing searchable", name).isFalse();
            assertThat(outcome.reduction()).as("%s: there must BE a window to talk about", name).isNotNull();
            assertThat(searchable(outcome.reduction().executedQuery())).as("%s: nor can the window", name).isFalse();
            assertThat(outcome.reduction().executedQuery())
                    .as("%s: but it is not blank, which is what lets it be reported at all", name).isNotBlank();
        });
    }

    private static boolean searchable(String text) {
        return text != null && text.codePoints().anyMatch(Character::isLetterOrDigit);
    }

    /**
     * The property the fallback's blank branch leans on, pinned over a thousand generated inputs
     * rather than argued: a NON-BLANK query above the threshold never comes back unchanged, and its
     * executed text is never blank.
     *
     * <p>The alphabet is built from the characters that produced every fail-open in this feature —
     * the seven invisible code points, ASCII rules, box-drawing, ordinary whitespace — plus enough
     * letters and digits that roughly half the corpus has an anchor and half does not. The seed is
     * fixed, so a failure is reproducible and the suite cannot flake.
     */
    @Test
    void aThousandGeneratedAdversarialQueriesAreAllBoundedOrBlank() {
        // THREE strata, each constructed so its outcome CLASS is known before the guard runs, and
        // each counted by what the guard actually did rather than by a property of the input.
        //
        // The first draft of this test had two strata and counted "the string contains a letter" as
        // "the re-anchored branch was walked". The diff gate refuted it: a random string with letters
        // in it assembles searchable content and reduces by EXTRACTION, so the re-anchor was walked
        // approximately never while the counter said five hundred times. Stratum B exists to walk it,
        // and it is constructed rather than sampled.
        String[] nonSearchable = {"-", "=", "*", "#", ".", "/", "|", "+", " ", "\t", "\n",
                QueryGuardPassThroughFixture.NBSP, QueryGuardPassThroughFixture.ZWSP,
                QueryGuardPassThroughFixture.BOM, QueryGuardPassThroughFixture.FIGURE_SPACE,
                QueryGuardPassThroughFixture.NARROW_NBSP, QueryGuardPassThroughFixture.SOFT_HYPHEN,
                QueryGuardPassThroughFixture.BOX};
        String[] searchableToo = {"a", "Z", "7", "OrderService", "\uD83D\uDE00", "-", ".", " ",
                QueryGuardPassThroughFixture.NBSP, QueryGuardPassThroughFixture.BOX};
        // Stratum B's filler must survive `cap`'s strip(), or the first-step window reaches the body
        // and the re-anchor is never taken. An earlier version sliced the array by index and left
        // " ", "\t" and "\n" in it -- the final review measured the consequence: 317 of 400 inputs
        // took the branch the counter claimed 400 for. The set is now stated, not sliced.
        String[] nonStrippable = {"-", "=", "*", "#", ".", "/", "|", "+",
                QueryGuardPassThroughFixture.NBSP, QueryGuardPassThroughFixture.ZWSP,
                QueryGuardPassThroughFixture.BOM, QueryGuardPassThroughFixture.FIGURE_SPACE,
                QueryGuardPassThroughFixture.NARROW_NBSP, QueryGuardPassThroughFixture.SOFT_HYPHEN,
                QueryGuardPassThroughFixture.BOX};
        for (String filler : nonStrippable) {
            assertThat(filler.strip()).as("stratum B filler %s must survive strip()", filler).isNotEmpty();
        }
        String body = QueryGuardPassThroughFixture.identifierBlindBody();
        String expectedWindow = body.substring(0, QueryGuardBounds.BLANK_FALLBACK);

        java.util.Random random = new java.util.Random(393);
        int reAnchored = 0;
        int noAnchor = 0;
        int extracted = 0;
        int blank = 0;
        for (int i = 0; i < 1_000; i++) {
            String text;
            if (i < 400) {
                // A: nothing searchable anywhere -> the leading window stands (FR-003).
                StringBuilder builder = new StringBuilder();
                while (builder.codePointCount(0, builder.length()) <= QueryGuardBounds.THRESHOLD + 50) {
                    builder.append(nonSearchable[random.nextInt(nonSearchable.length)]);
                }
                text = builder.toString();
            } else if (i < 800) {
                // B: a leading non-searchable run LONGER than BLANK_FALLBACK, then a body with
                // letters and no extractable identifier -> the re-anchored window (FR-002).
                String filler = nonStrippable[random.nextInt(nonStrippable.length)];
                text = filler.repeat(QueryGuardBounds.BLANK_FALLBACK + random.nextInt(200)) + "\n" + body;
            } else {
                // C: ordinary searchable noise -> extraction, the path this feature must not move.
                StringBuilder builder = new StringBuilder();
                while (builder.codePointCount(0, builder.length()) <= QueryGuardBounds.THRESHOLD + 50) {
                    builder.append(searchableToo[random.nextInt(searchableToo.length)]);
                }
                text = builder.toString();
            }

            VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(text, "auto");
            if (text.isBlank()) {
                blank++;
                assertThat(outcome.reduction()).as("generated #%d is blank", i).isNull();
                assertThat(outcome.executedQuery()).as("generated #%d is blank", i).isEqualTo(text);
                continue;
            }
            assertThat(outcome.reduction()).as("generated #%d came back unreduced", i).isNotNull();
            assertThat(outcome.reduction().executedQuery())
                    .as("generated #%d: a blank executed query is not reportable", i).isNotBlank();
            assertThat(QueryGuardPassThroughFixture.codePoints(outcome.reduction().executedQuery()))
                    .as("generated #%d: bound", i).isLessThanOrEqualTo(QueryGuardBounds.OUTPUT_CAP);
            assertThat(outcome.reduction().originalLength())
                    .as("generated #%d: the caller's length", i)
                    .isEqualTo(QueryGuardPassThroughFixture.codePoints(text));

            if (i < 400) {
                assertThat(outcome.reduction().reason()).as("generated #%d", i)
                        .isEqualTo(QueryGuardBounds.REASON_BLANK_FALLBACK);
                assertThat(searchable(outcome.reduction().executedQuery()))
                        .as("generated #%d: no window can hold what the query never had", i).isFalse();
                noAnchor++;
            } else if (i < 800) {
                // The exact window, not merely a bound: this is the branch under test, and an
                // implementation that returned the leading rule would satisfy every bound above.
                assertThat(outcome.reduction().reason()).as("generated #%d", i)
                        .isEqualTo(QueryGuardBounds.REASON_BLANK_FALLBACK);
                assertThat(outcome.reduction().executedQuery())
                        .as("generated #%d: the window begins at the first letter", i)
                        .isEqualTo(expectedWindow);
                // Counted by what the guard DID: the re-anchor is the only path that can move the
                // window off the query's own start, so a leading window that survives strip() and
                // still holds no letter is the observable precondition. Constructing the input is
                // not the same as walking the branch, and the difference was 83 of 400 once.
                if (!searchable(text.substring(0, Math.min(text.length(),
                        QueryGuardBounds.BLANK_FALLBACK)))) {
                    reAnchored++;
                }
            } else {
                assertThat(outcome.reduction().reason())
                        .as("generated #%d: the extraction path, unmoved by this feature", i)
                        .isEqualTo(QueryGuardBounds.REASON_EXTRACTED);
                extracted++;
            }
        }
        // Each branch is counted by what the guard DID, and each must actually have been walked.
        assertThat(reAnchored).as("the re-anchored branch (FR-002), counted by observed behaviour")
                .isEqualTo(400);
        assertThat(noAnchor + blank).as("the no-anchor branch (FR-003) and blanks").isEqualTo(400);
        assertThat(noAnchor).as("the no-anchor branch must not be all blanks").isGreaterThan(100);
        assertThat(extracted).as("the extraction path, which must not move").isEqualTo(200);
    }

    // ------------------------------------------------------------------ C2: identity, against pre-feature goldens

    @Test
    void everyInputTheGuardAlreadyHandledIsHandledIdentically() {
        Map<String, String[]> goldens = goldens();
        Map<String, String> population = QueryGuardPassThroughFixture.unmoved();
        assertThat(goldens).as("one golden per input per mode").hasSize(population.size() * 2);
        goldens.forEach((key, expected) -> {
            String name = key.substring(0, key.indexOf('/'));
            String mode = key.substring(key.indexOf('/') + 1);
            String query = population.get(name);
            assertThat(query).as("golden names an input the population does not hold: %s", name).isNotNull();
            VerboseQueryGuard.Outcome outcome = VerboseQueryGuard.apply(query, mode);
            String branch = expected[0].equals("passThrough") ? "pass-through" : "reduced by " + expected[1];
            assertThat(outcome.reduction() == null ? "passThrough" : "reduced")
                    .as("%s [%s]: outcome class, captured as %s", name, mode, branch).isEqualTo(expected[0]);
            assertThat(escape(outcome.executedQuery()))
                    .as("%s [%s]: executed text, captured as %s", name, mode, branch)
                    .isEqualTo(withFeature480LeadShape(expected, query, outcome));
            if (outcome.reduction() != null) {
                assertThat(outcome.reduction().reason()).as("%s [%s]: reason", name, mode).isEqualTo(expected[1]);
                assertThat(String.valueOf(outcome.reduction().extractedTermCount()))
                        .as("%s [%s]: term count", name, mode).isEqualTo(expected[2]);
                assertThat(String.valueOf(outcome.reduction().originalLength()))
                        .as("%s [%s]: original length", name, mode).isEqualTo(expected[3]);
            }
        });
    }

    /**
     * Feature 480 (FR-003) changes ONE thing on the extracted path, and nothing else: a surviving title is
     * followed by a blank line instead of a space, because lead weighting ships. The 393 capture stays the
     * pre-feature bytes it was taken as; this applies exactly that one transformation to an extracted row whose
     * captured text begins with the query's first line and a space. Any other drift (a literal appearing, a
     * reordered term) still fails against the capture.
     */
    private static String withFeature480LeadShape(String[] expected, String query, VerboseQueryGuard.Outcome outcome) {
        String captured = expected[4];
        if (!"extracted".equals(expected[1]) || QueryLiterals.LEAD_BOOST == 1.0) {
            return captured;
        }
        String title = query.split("\\R", 2)[0].strip();
        String prefix = escape(title) + " ";
        return !title.isEmpty() && captured.startsWith(prefix)
                ? escape(title) + escape("\n\n") + captured.substring(prefix.length())
                : captured;
    }

    /** name/mode -> {outcome, reason, termCount, originalLength, escapedExecutedQuery}. */
    private static Map<String, String[]> goldens() {
        Map<String, String[]> rows = new LinkedHashMap<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                QueryGuardTotalityTest.class.getResourceAsStream("/393/identity-goldens.tsv"),
                StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("#") || line.isBlank()) {
                    continue;
                }
                String[] parts = line.split("\t", -1);
                rows.put(parts[0] + "/" + parts[1],
                        new String[] {parts[2], parts[3], parts[4], parts[5], parts[6]});
            }
        } catch (Exception e) {
            throw new IllegalStateException("pre-feature identity goldens are missing", e);
        }
        return rows;
    }

    /** The same escaping the capture used, so the comparison is on identical text. */
    private static String escape(String text) {
        StringBuilder out = new StringBuilder();
        text.codePoints().forEach(c -> {
            if (c == '\\') {
                out.append("\\\\");
            } else if (c == '\n') {
                out.append("\\n");
            } else if (c == '\t') {
                out.append("\\t");
            } else if (c == '\r') {
                out.append("\\r");
            } else if (c < 0x20 || c > 0x7e) {
                out.append(String.format("\\u%04x", c));
            } else {
                out.appendCodePoint(c);
            }
        });
        return out.toString();
    }
}
