package contract;

import io.effective.retrieval.mcp.HonestNegativeDelta;
import io.effective.retrieval.tests.output.BaselineFallout;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 384 (T001 capture / T029 control, SC-002, TQ-008): the below-threshold and
 * {@code verbatim} payloads must be byte-identical to the PRE-feature build's.
 *
 * <p>The baseline is <em>captured</em>, never hand-written. A hand-written expectation cannot
 * distinguish "unchanged" from "changed in the same way the expectation was written", and a
 * baseline regenerated from the post-change build proves only that the build equals itself. The
 * committed files under {@code src/test/resources/384/baseline/} were produced by running this
 * class with {@code -Der.384.capture=true} on the pre-feature tree, and that is the only time they
 * may be regenerated.
 *
 * <p>Regenerating them to make a red test green is the failure this control exists to prevent. If a
 * comparison fails, either the guard reached a query it must not reach, or a genuinely intended
 * envelope change happened elsewhere and belongs in its own feature.
 */
class QueryGuardByteIdentityTest {

    @TempDir
    Path projectRoot;

    private static final Path BASELINE_DIR =
            Path.of("retrieval-tests", "src", "test", "resources", "384", "baseline");
    private static final boolean CAPTURE = Boolean.getBoolean("er.384.capture");
    /**
     * Feature 407 (FR-014): fixtures whose query the subject-seed resolver resolves, so the served page
     * withholds retrieval.bm25_false_positive_risk. Measured, not assumed (evidence/golden-fallout.md).
     */
    private static final java.util.Set<String> ADVISORY_WITHHELD = java.util.Set.of();

    @Test
    void everyBelowThresholdAndExemptQueryIsByteIdenticalToThePreFeatureBaseline() throws IOException {
        RetrievalService service = QueryGuardBaselineFixture.fixtureService(projectRoot);
        Map<String, String> failures = new LinkedHashMap<>();
        // Feature 386 supersession, counted rather than merely tolerated: if a future change made
        // these entries identical again, the supersession branch would be dead code and nobody would
        // notice. Pinning the count keeps that visible.
        List<String> superseded = new ArrayList<>();

        for (Map.Entry<String, String> e : QueryGuardBaselineFixture.queries().entrySet()) {
            String json = payloadJson(service, e.getValue(), null);
            Path file = resolve(e.getKey());
            if (CAPTURE) {
                Files.createDirectories(file.getParent());
                Files.writeString(file, json, StandardCharsets.UTF_8);
                continue;
            }
            // Feature 407 (T030, plan D7): compared through BaselineFallout, never re-captured.
            String frozen = Files.readString(file, StandardCharsets.UTF_8);
            json = HonestNegativeDelta.strip(json); // Feature 507 (T013): validated, then stripped
            boolean withheld = ADVISORY_WITHHELD.contains(e.getKey());
            String advisory = BaselineFallout.advisoryProblem(frozen, json, withheld);
            if (advisory != null) {
                failures.put(e.getKey(), advisory);
                continue;
            }
            String expected = BaselineFallout.expectedServedBytes(frozen, withheld);
            if (!expected.equals(json)) {
                // Feature 386 SUPERSESSION. That feature bounds the bytes a response spends echoing
                // the query back, so a fixture whose expansion list runs past its 1,024-byte budget
                // is now clipped -- legitimately, and by a different feature than this one. The
                // baseline is NOT re-captured: re-capturing would make these entries green while
                // silently accepting any other change that landed in the same payload. Instead the
                // difference is CHECKED, and allowed only if it is exactly 386's clip -- retained
                // tokens a strict prefix of this baseline's, an omitted count that reconciles, and
                // every other byte unchanged. Anything else still lands in `failures` below.
                String problem = Feature386Supersession.explain(expected, json);
                if (problem == null) {
                    superseded.add(e.getKey());
                } else {
                    failures.put(e.getKey(), problem + "\n" + diff(expected, json));
                }
            }
        }

        if (CAPTURE) {
            // Capture mode writes baselines and asserts nothing, so it must not be reachable from an
            // ordinary build. An earlier version guarded it by re-asserting `er.384.capture == true`
            // INSIDE `if (CAPTURE)` — which is the condition that got us here, so the very scenario
            // the comment named (a stray -Der.384.capture=true in a CI profile) sailed through and
            // re-blessed the baselines. The guard has to key on something else, so it demands a
            // SECOND, independent token that no profile would carry by accident.
            assertThat(System.getProperty("er.384.captureConfirm"))
                    .as("capture re-writes the oracle: pass -Der.384.captureConfirm=i-am-rebaselining "
                            + "as well, deliberately, on a PRE-feature tree")
                    .isEqualTo("i-am-rebaselining");
            return;
        }
        assertThat(failures)
                .as("payloads that changed against the pre-feature baseline")
                .isEmpty();
        assertThat(superseded)
                .as("exactly one fixture -- the supplementary-plane boundary query, whose expansion "
                        + "list is 900 astral characters long -- is clipped by feature 386's echo "
                        + "bound. If this list empties, the supersession check above has become dead "
                        + "code; if it grows, a fixture crossed the echo budget unnoticed.")
                .containsExactly("boundary-supplementary-plane");

        // SC-002's SECOND clause, which the first pass left untested: `verbatim` must be
        // byte-identical to the pre-feature build for EVERY query, not only for the over-threshold
        // one. Re-issuing the same fixtures with the mode set explicitly is the only way to see it —
        // the loop above sends no mode at all.
        Map<String, String> verbatimFailures = new LinkedHashMap<>();
        List<String> verbatimSuperseded = new ArrayList<>();
        for (Map.Entry<String, String> e : QueryGuardBaselineFixture.queries().entrySet()) {
            String json = payloadJson(service, e.getValue(), "verbatim");
            String frozen = Files.readString(resolve(e.getKey()), StandardCharsets.UTF_8);
            json = HonestNegativeDelta.strip(json); // Feature 507 (T013): validated, then stripped
            boolean withheld = ADVISORY_WITHHELD.contains(e.getKey());
            String advisory = BaselineFallout.advisoryProblem(frozen, json, withheld);
            if (advisory != null) {
                failures.put(e.getKey() + " (verbatim)", advisory);
                continue;
            }
            String expected = BaselineFallout.expectedServedBytes(frozen, withheld);
            if (!expected.equals(json)) {
                // Same feature-386 supersession as the loop above, for the same reason.
                String problem = Feature386Supersession.explain(expected, json);
                if (problem == null) {
                    verbatimSuperseded.add(e.getKey());
                } else {
                    verbatimFailures.put(e.getKey(), problem + "\n" + diff(expected, json));
                }
            }
        }
        assertThat(verbatimFailures)
                .as("queryMode=verbatim must reproduce the pre-feature bytes for every query")
                .isEmpty();
        assertThat(verbatimSuperseded)
                .as("the same single fixture, on the verbatim pass")
                .containsExactly("boundary-supplementary-plane");
    }

    /**
     * The pre-feature OUTCOME of one query — its serialized payload, or the exception it threw.
     *
     * <p>Recording the throw is not defensive coding, it is the finding. A 4,000-code-point query
     * does not merely produce a large payload on this build: it raises
     * {@code TooComplexToDeterminize} out of {@code LuceneArtifactSearch.probeCandidateQuery},
     * because the probe compiles the whole query string into one automaton (ROADMAP {@code #278}).
     * Reproduced here in-process with a ten-artifact fixture and no benchmark corpus at all.
     *
     * <p>That makes the contract sharper than "byte-identical", and SC-002 is stated accordingly:
     * {@code verbatim} must reproduce the pre-feature outcome <em>whatever it was</em> — the same
     * bytes where there were bytes, and the same exception where there was an exception. A guard
     * that quietly made a previously-throwing query succeed under {@code verbatim} would be
     * changing behaviour behind an escape hatch whose whole purpose is to change nothing.
     */
    private static String payloadJson(RetrievalService service, String query, String queryMode) {
        try {
            AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                    query, null, null, QueryGuardBaselineFixture.controls().withQueryMode(queryMode));
            return ResponseJson.toJson(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));
        } catch (RuntimeException ex) {
            return THREW + ex.getClass().getName();
        }
    }

    /** Marker prefix distinguishing a recorded throw from a recorded payload. */
    static final String THREW = "__THREW__ ";

    private static Path resolve(String name) {
        Path direct = BASELINE_DIR.resolve(name + ".json");
        if (Files.exists(direct) || Files.exists(direct.getParent())) {
            return direct;
        }
        // Surefire may run from the module directory rather than the reactor root.
        return Path.of("src", "test", "resources", "384", "baseline", name + ".json");
    }

    /** First differing offset plus a window, so a failure names the change instead of dumping 60 KB. */
    private static String diff(String expected, String actual) {
        int i = 0;
        int max = Math.min(expected.length(), actual.length());
        while (i < max && expected.charAt(i) == actual.charAt(i)) {
            i++;
        }
        int from = Math.max(0, i - 60);
        return "first difference at offset " + i
                + "\n  expected: ..." + window(expected, from, i)
                + "\n  actual:   ..." + window(actual, from, i);
    }

    private static String window(String s, int from, int at) {
        return s.substring(from, Math.min(s.length(), at + 60));
    }
}
