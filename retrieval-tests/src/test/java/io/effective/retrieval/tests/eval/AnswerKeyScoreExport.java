package io.effective.retrieval.tests.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.effective.retrieval.tests.eval.CallsiteAnswerKey.Category;
import io.effective.retrieval.tests.eval.CallsiteAnswerKey.Expectation;
import io.effective.retrieval.tests.eval.CallsiteAnswerKey.GroundTruthCallsite;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Predicate;

/**
 * Feature 304 (ROADMAP #65), T005a — export the 117 answer-key scores as JSON for
 * {@code docs/tests/binding_gap_rule.py} Axis A.
 *
 * <p><b>Why this exists.</b> The decision rule is executable code precisely so that assembling the
 * FR-023 outcome is not a judgment call (research.md D7). Forbidding a hand-assembled <i>outcome</i>
 * while hand-typing the numbers that produce it would reintroduce the identical failure mode one
 * field earlier — so Axis A's inputs are machine-produced here and read from a file, never
 * transcribed.
 *
 * <p><b>The document vouches for itself.</b> Two self-report fields exist so the Python side can
 * refuse an export it should not trust:
 * <ul>
 *   <li>{@code green} — every test in the producing class executed and passed. A red run still writes
 *       a document (JUnit's {@code @AfterAll} fires regardless), so the flag, not the file's
 *       existence, is the signal.</li>
 *   <li>{@code matchesCommittedBaseline} — the measured per-category scores equal the reviewed,
 *       committed baseline exactly. This is the property Axis A actually depends on: the numbers it
 *       reads are the ones a human reviewed as a diff.</li>
 * </ul>
 *
 * <p><b>The denominator is {@code EMITS_LINK} sites only</b> (FR-021). A {@code NO_LINK_EXTERNAL} /
 * {@code NO_LINK_UNRESOLVED} site expects the resolver to emit <i>nothing</i>, so it scores a free
 * mark; counting those in would inflate the overall hit rate, and inflating Axis A argues for KILL.
 * The per-category recall map, by contrast, carries <i>every</i> category, matching FR-021's
 * unqualified "no category below 0.75 recall" — a {@code NO_LINK} category can only fail that floor
 * by leaking a spurious link, which is a real defect that should open the gap.
 *
 * <p>Counts are over <b>sites</b>, not categories. They coincide today (one labeled site per
 * category) and must not be assumed to keep coinciding.
 */
public final class AnswerKeyScoreExport {

    /** Bumped when the shape changes; `binding_gap_rule.load_scores` refuses anything else. */
    static final String SCHEMA = "er.answer-key-scores/1";

    static final String OUT_PROPERTY = "er.answerKeyScores.out";
    static final Path DEFAULT_OUT = Path.of("target", "117-answer-key-scores.json");

    private AnswerKeyScoreExport() {
    }

    /**
     * @param sites             the answer key being scored
     * @param idealTargetHit    did this site receive a link to its ideal target (EMITS_LINK sites only)
     * @param measured          per category, {precision, recall} as scored on this run
     * @param committedBaseline per category, {precision, recall} as committed and human-reviewed
     * @param green             every test in the producing class ran and passed
     */
    record Inputs(List<GroundTruthCallsite> sites,
                  Predicate<GroundTruthCallsite> idealTargetHit,
                  Map<Category, double[]> measured,
                  Map<Category, double[]> committedBaseline,
                  boolean green) {
    }

    static Map<String, Object> document(Inputs in) {
        Map<String, Integer> emitsByCategory = new TreeMap<>();
        Map<String, Integer> hitsByCategory = new TreeMap<>();
        int emits = 0;
        int hits = 0;
        for (GroundTruthCallsite site : in.sites()) {
            String category = site.category().name();
            emitsByCategory.putIfAbsent(category, 0);
            hitsByCategory.putIfAbsent(category, 0);
            if (site.expectation() != Expectation.EMITS_LINK) {
                continue;
            }
            emits++;
            emitsByCategory.merge(category, 1, Integer::sum);
            if (in.idealTargetHit().test(site)) {
                hits++;
                hitsByCategory.merge(category, 1, Integer::sum);
            }
        }

        Map<String, Double> precision = new TreeMap<>();
        Map<String, Double> recall = new TreeMap<>();
        in.measured().forEach((category, score) -> {
            precision.put(category.name(), score[0]);
            recall.put(category.name(), score[1]);
        });

        Map<String, Object> doc = new TreeMap<>();
        doc.put("schema", SCHEMA);
        doc.put("generatedBy", "JavaCallsiteGroundTruthHarnessTest");
        doc.put("green", in.green());
        doc.put("matchesCommittedBaseline", matchesBaseline(in.measured(), in.committedBaseline()));
        doc.put("siteCount", in.sites().size());
        doc.put("categoryCount", in.measured().size());
        // FR-021's Axis A inputs. `overall = idealTargetHits / emitsLinkSites` is left to the rule
        // rather than precomputed here: a ratio written by the producer cannot be cross-checked.
        doc.put("emitsLinkSites", emits);
        doc.put("idealTargetHits", hits);
        doc.put("noLinkSites", in.sites().size() - emits);
        doc.put("emitsLinkSitesByCategory", emitsByCategory);
        doc.put("idealTargetHitsByCategory", hitsByCategory);
        doc.put("perCategoryPrecision", precision);
        doc.put("perCategoryRecall", recall);
        return doc;
    }

    /**
     * Exact equality, including the key set. A category present on one side only means the key was
     * extended (or narrowed) without re-committing the baseline — the export must not claim the
     * numbers were reviewed when part of them were not.
     */
    private static boolean matchesBaseline(Map<Category, double[]> measured,
                                           Map<Category, double[]> committed) {
        if (!measured.keySet().equals(committed.keySet())) {
            return false;
        }
        for (Map.Entry<Category, double[]> entry : measured.entrySet()) {
            double[] expected = committed.get(entry.getKey());
            if (entry.getValue()[0] != expected[0] || entry.getValue()[1] != expected[1]) {
                return false;
            }
        }
        return true;
    }

    /** Writes to {@link #DEFAULT_OUT}, or to {@code -Der.answerKeyScores.out=<path>}. */
    static Path write(Map<String, Object> document) throws IOException {
        return write(document, resolveOut());
    }

    static Path resolveOut() {
        String override = System.getProperty(OUT_PROPERTY);
        return override == null || override.isBlank() ? DEFAULT_OUT : Path.of(override);
    }

    static Path write(Map<String, Object> document, Path out) throws IOException {
        if (out.getParent() != null) {
            Files.createDirectories(out.getParent());
        }
        ObjectMapper mapper = new ObjectMapper()
                .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
        Files.writeString(out, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(document)
                + System.lineSeparator());
        return out;
    }
}
