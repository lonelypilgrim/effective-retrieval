package io.effective.retrieval.tests.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.testing.Sequential;
import io.effective.retrieval.tests.eval.CallsiteAnswerKey.CallKind;
import io.effective.retrieval.tests.eval.CallsiteAnswerKey.Category;
import io.effective.retrieval.tests.eval.CallsiteAnswerKey.Expectation;
import io.effective.retrieval.tests.eval.CallsiteAnswerKey.GroundTruthCallsite;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 304 (ROADMAP #65), T005a — tests for the Axis A score export.
 *
 * <p>Written in Phase 0, green before the answer key is extended and before any corpus cell exists.
 * Each test names the wrong outcome it prevents: the export feeds a rule whose only lever on the
 * FR-023 grid is Axis A, so a miscounted numerator or a stale baseline waved through here becomes a
 * confident, wrong KILL or PROCEED downstream with nothing left to catch it.
 */
@Sequential // mutates System properties
class AnswerKeyScoreExportTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // ---- the Axis A denominator (FR-021) ------------------------------------------------------

    @Test
    void noLinkSitesAreExcludedFromTheDenominator() {
        // A NO_LINK site is a free mark: the resolver "succeeds" by emitting nothing. Counting those
        // in raises the overall hit rate, and a higher Axis A argues for KILL.
        Map<String, Object> doc = document(
                List.of(emits("a", Category.FIELD_RECEIVER), emits("b", Category.GENERIC_BASE),
                        noLink("ext", Category.EXTERNAL_RECEIVER),
                        noLink("amb", Category.AMBIGUOUS_TYPE)),
                Set.of("a", "b"));

        assertThat(doc.get("emitsLinkSites")).as("EMITS_LINK sites only").isEqualTo(2);
        assertThat(doc.get("noLinkSites")).isEqualTo(2);
        assertThat(doc.get("siteCount")).isEqualTo(4);
        // 2/2, not 4/4 — both read as "perfect", but only one is the pre-registered denominator.
        assertThat(doc.get("idealTargetHits")).isEqualTo(2);
    }

    @Test
    void aMissedIdealTargetLowersTheNumerator() {
        // Falsifiability of the export itself: if `idealTargetHits` could not go down, Axis A would
        // be a constant and the FR-023 grid would collapse to one row.
        Map<String, Object> doc = document(
                List.of(emits("a", Category.FIELD_RECEIVER), emits("b", Category.GENERIC_BASE)),
                Set.of("a"));

        assertThat(doc.get("emitsLinkSites")).isEqualTo(2);
        assertThat(doc.get("idealTargetHits")).isEqualTo(1);
    }

    @Test
    void countsAreOverSitesNotCategories() {
        // They coincide today (one labeled site per category) and must not be assumed to keep
        // coinciding: a category with two sites, one hit, is 50% — not 100% because "the category
        // scored" nor 0% because "the category did not".
        Map<String, Object> doc = document(
                List.of(emits("one", Category.OVERLOAD_SAME_ARITY),
                        emits("two", Category.OVERLOAD_SAME_ARITY)),
                Set.of("one"));

        assertThat(doc.get("emitsLinkSites")).isEqualTo(2);
        assertThat(doc.get("idealTargetHits")).isEqualTo(1);
        assertThat(doc.get("categoryCount")).as("one category, two sites").isEqualTo(1);
    }

    @Test
    void perCategoryBreakdownsSumToTheHeadlineCounts() {
        // The report quotes the headline; a reader must be able to re-derive it rather than trust it.
        Map<String, Object> doc = document(
                List.of(emits("a", Category.FIELD_RECEIVER), emits("b", Category.GENERIC_BASE),
                        emits("c", Category.GENERIC_BASE), noLink("x", Category.EXTERNAL_RECEIVER)),
                Set.of("a", "c"));

        assertThat(sumOf(doc, "emitsLinkSitesByCategory")).isEqualTo((int) doc.get("emitsLinkSites"));
        assertThat(sumOf(doc, "idealTargetHitsByCategory")).isEqualTo((int) doc.get("idealTargetHits"));
    }

    @Test
    void everyCategoryAppearsInTheBreakdownEvenWithNoEmitsLinkSites() {
        // A NO_LINK-only category must still be listed, at zero. Dropping it would make the export's
        // category set silently disagree with the answer key's.
        Map<String, Object> doc = document(
                List.of(emits("a", Category.FIELD_RECEIVER), noLink("x", Category.EXTERNAL_RECEIVER)),
                Set.of("a"));

        @SuppressWarnings("unchecked")
        Map<String, Integer> emitsByCategory = (Map<String, Integer>) doc.get("emitsLinkSitesByCategory");
        assertThat(emitsByCategory)
                .containsEntry("FIELD_RECEIVER", 1)
                .containsEntry("EXTERNAL_RECEIVER", 0);
    }

    // ---- the per-category recall floor (FR-021's second conjunct) ------------------------------

    @Test
    void perCategoryRecallCarriesEveryCategoryIncludingNoLinkOnes() {
        // FR-021 says "no category below 0.75 recall", unqualified. A NO_LINK category can only fall
        // below that floor by LEAKING a spurious link — a real defect that should open the gap. Hiding
        // those categories from the rule would suppress exactly that signal.
        Map<Category, double[]> measured = new LinkedHashMap<>();
        measured.put(Category.FIELD_RECEIVER, new double[] {1.0, 1.0});
        measured.put(Category.EXTERNAL_RECEIVER, new double[] {0.0, 0.0});
        Map<String, Object> doc = AnswerKeyScoreExport.document(new AnswerKeyScoreExport.Inputs(
                List.of(emits("a", Category.FIELD_RECEIVER), noLink("x", Category.EXTERNAL_RECEIVER)),
                site -> true, measured, measured, true));

        @SuppressWarnings("unchecked")
        Map<String, Double> recall = (Map<String, Double>) doc.get("perCategoryRecall");
        assertThat(recall).containsEntry("FIELD_RECEIVER", 1.0).containsEntry("EXTERNAL_RECEIVER", 0.0);
    }

    // ---- self-reported trust (why the Python side may refuse the file) ------------------------

    @Test
    void matchingTheCommittedBaselineIsReported() {
        Map<Category, double[]> measured = Map.of(Category.FIELD_RECEIVER, new double[] {1.0, 1.0});
        Map<Category, double[]> committed = Map.of(Category.FIELD_RECEIVER, new double[] {1.0, 1.0});

        assertThat(build(measured, committed, true).get("matchesCommittedBaseline")).isEqualTo(true);
    }

    @Test
    void aScoreThatDivergedFromTheCommittedBaselineIsFlagged() {
        // The scores Axis A reads must be the ones a human reviewed as a diff. A resolver change that
        // moved a category without re-committing the baseline means they are not.
        Map<Category, double[]> measured = Map.of(Category.FIELD_RECEIVER, new double[] {1.0, 0.5});
        Map<Category, double[]> committed = Map.of(Category.FIELD_RECEIVER, new double[] {1.0, 1.0});

        assertThat(build(measured, committed, true).get("matchesCommittedBaseline")).isEqualTo(false);
    }

    @Test
    void anExtendedKeyWithAStaleBaselineIsFlaggedEvenWhenEverySharedScoreMatches() {
        // The P1 guard. Adding six categories without committing their baselines leaves every
        // PRE-EXISTING score equal — a value-only comparison would call that "reviewed" and let Axis A
        // be computed over categories nobody signed off on.
        Map<Category, double[]> measured = new LinkedHashMap<>();
        measured.put(Category.FIELD_RECEIVER, new double[] {1.0, 1.0});
        measured.put(Category.GENERIC_BASE, new double[] {0.0, 0.0});
        Map<Category, double[]> committed = Map.of(Category.FIELD_RECEIVER, new double[] {1.0, 1.0});

        assertThat(build(measured, committed, true).get("matchesCommittedBaseline")).isEqualTo(false);
    }

    @Test
    void aRedRunIsReportedAsNotGreen() {
        // `@AfterAll` fires on a red run too, so the file exists either way and only this flag can
        // tell the difference. Without it the rule would read numbers the build itself rejected.
        Map<Category, double[]> scores = Map.of(Category.FIELD_RECEIVER, new double[] {1.0, 1.0});

        assertThat(build(scores, scores, false).get("green")).isEqualTo(false);
        assertThat(build(scores, scores, true).get("green")).isEqualTo(true);
    }

    // ---- the file the Python side actually reads ----------------------------------------------

    @Test
    void theWrittenFileCarriesTheSchemaAndTheAxisAInputs(@TempDir Path dir) throws IOException {
        Path out = AnswerKeyScoreExport.write(
                document(List.of(emits("a", Category.FIELD_RECEIVER),
                                 noLink("x", Category.EXTERNAL_RECEIVER)), Set.of("a")),
                dir.resolve("nested/scores.json"));

        assertThat(out).exists();
        JsonNode parsed = MAPPER.readTree(Files.readString(out));
        assertThat(parsed.get("schema").asText()).isEqualTo("er.answer-key-scores/1");
        assertThat(parsed.get("emitsLinkSites").asInt()).isEqualTo(1);
        assertThat(parsed.get("idealTargetHits").asInt()).isEqualTo(1);
        assertThat(parsed.get("perCategoryRecall").isObject()).isTrue();
        assertThat(parsed.get("green").isBoolean()).isTrue();
        assertThat(parsed.get("matchesCommittedBaseline").isBoolean()).isTrue();
    }

    @Test
    void theOutputPathIsOverridableSoTheDriverCanDirectIt() {
        try {
            System.setProperty(AnswerKeyScoreExport.OUT_PROPERTY, "/tmp/er-scores.json");
            assertThat(AnswerKeyScoreExport.resolveOut()).isEqualTo(Path.of("/tmp/er-scores.json"));
        } finally {
            System.clearProperty(AnswerKeyScoreExport.OUT_PROPERTY);
        }
        assertThat(AnswerKeyScoreExport.resolveOut()).isEqualTo(AnswerKeyScoreExport.DEFAULT_OUT);
    }

    // ---- helpers ------------------------------------------------------------------------------

    private static GroundTruthCallsite emits(String label, Category category) {
        return new GroundTruthCallsite(label, category, "Src#" + label + "()", CallKind.METHOD,
                Expectation.EMITS_LINK, "com.example.gt.Target#" + label + "()");
    }

    private static GroundTruthCallsite noLink(String label, Category category) {
        return new GroundTruthCallsite(label, category, "Src#" + label + "()", CallKind.METHOD,
                Expectation.NO_LINK_EXTERNAL, null);
    }

    /** Sites scored against an explicit hit set, with measured == committed so trust is not at issue. */
    private static Map<String, Object> document(List<GroundTruthCallsite> sites, Set<String> hitLabels) {
        Map<Category, double[]> measured = new LinkedHashMap<>();
        for (GroundTruthCallsite site : sites) {
            measured.putIfAbsent(site.category(), new double[] {1.0, 1.0});
        }
        return AnswerKeyScoreExport.document(new AnswerKeyScoreExport.Inputs(
                sites, site -> hitLabels.contains(site.label()), measured, measured, true));
    }

    private static Map<String, Object> build(Map<Category, double[]> measured,
                                             Map<Category, double[]> committed, boolean green) {
        return AnswerKeyScoreExport.document(new AnswerKeyScoreExport.Inputs(
                List.of(emits("a", Category.FIELD_RECEIVER)), site -> true, measured, committed, green));
    }

    private static int sumOf(Map<String, Object> doc, String key) {
        @SuppressWarnings("unchecked")
        Map<String, Integer> counts = (Map<String, Integer>) doc.get(key);
        return counts.values().stream().mapToInt(Integer::intValue).sum();
    }
}
