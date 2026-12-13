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
 * Feature 385 (T001/T025, US2, SC-003): every query that succeeds before the bounds exist must
 * return the same bytes after they exist.
 *
 * <p>The baseline is <em>captured</em>, never hand-written, and it was captured on the PRE-feature
 * tree. This ordering is the whole control: a golden recorded after the bounds land compares the new
 * code with itself, and would stay green if a ranking moved. The pre-impl gate caught exactly that
 * scheduling error in this feature's first task list, which is why the capture is Phase 1 and
 * regenerating the golden is defined as a defect rather than a fix.
 *
 * <p>Capture is deliberately awkward to reach: it needs two independent system properties, because a
 * single flag that re-blesses an oracle is one stray CI profile away from making every failure
 * disappear.
 *
 * <p>Byte identity alone is not the assertion. A bound that fired plus a change that compensated for
 * it would also be byte-identical, so {@link #noBoundFiresOnAnyQueryThatSucceedsToday()} asserts the
 * mechanism separately: on this corpus no bound may fire at all.
 */
class QueryShapeByteIdentityTest {

    @TempDir
    Path projectRoot;

    private static final Path BASELINE_DIR =
            Path.of("retrieval-tests", "src", "test", "resources", "385", "baseline");
    private static final boolean CAPTURE = Boolean.getBoolean("er.385.capture");
    /**
     * Feature 407 (FR-014): the fixtures whose query the subject-seed resolver resolves, so the served page
     * withholds retrieval.bm25_false_positive_risk. Measured, not assumed (evidence/golden-fallout.md).
     */
    private static final java.util.Set<String> ADVISORY_WITHHELD = java.util.Set.of();

    @Test
    void everyCorpusQueryIsByteIdenticalToThePreFeatureBaseline() throws IOException {
        if (CAPTURE) {
            // Confirm BEFORE writing. An earlier version wrote the goldens first and checked the
            // second token afterwards, so `-Der.385.capture=true` alone already dirtied the oracle —
            // the build then failed, but the files on disk had moved.
            assertThat(System.getProperty("er.385.captureConfirm"))
                    .as("capture re-writes the oracle: pass -Der.385.captureConfirm=i-am-rebaselining "
                            + "as well, deliberately, on a PRE-feature tree")
                    .isEqualTo("i-am-rebaselining");
        }
        RetrievalService service = QueryShapeBaselineFixture.fixtureService(projectRoot);
        Map<String, String> failures = new LinkedHashMap<>();
        // Feature 386 supersession, counted rather than merely tolerated -- see below.
        List<String> superseded = new ArrayList<>();

        for (Map.Entry<String, String> e : QueryShapeBaselineFixture.queries().entrySet()) {
            String json = payloadJson(service, e.getValue());
            Path file = resolve(e.getKey());
            if (CAPTURE) {
                Files.createDirectories(file.getParent());
                Files.writeString(file, json, StandardCharsets.UTF_8);
                continue;
            }
            // Feature 407 (T030, plan D7): the frozen capture compared through BaselineFallout — un-hoisted
            // at canonical positions and re-serialised by the shipped hoister — never re-captured.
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
            return;
        }
        assertThat(failures)
                .as("payloads that changed against the pre-feature baseline")
                .isEmpty();
        assertThat(superseded)
                .as("exactly ONE fixture carries an expansion list past feature 386's 1,024-byte "
                        + "echo budget and is clipped by it. An empty list would mean the "
                        + "supersession check has become dead code; a longer one would mean another "
                        + "fixture crossed the budget without anyone noticing.")
                .containsExactly("under-cap-100-tokens");
        // `cheap-prose-6166` was on this list until 386's final review found that BOTH echo carriers
        // were being charged to the budget even when they would never be emitted. That query is
        // prose whose issued tokens equal its plain whitespace split, so the expansion hint does not
        // fire at all -- and once the budget stopped paying for an entry that never appears, the
        // response went back to being byte-identical. The count returning to one is the evidence
        // that over-clip is gone, which is why it is pinned rather than loosened to "at most two".
    }

    /**
     * The mechanism half of US2. Identity could be produced by a bound firing and something else
     * cancelling it; this asserts no bound fired at all on a corpus every member of which succeeds
     * at HEAD.
     *
     * <p>Deliberately includes {@code cheap-prose-6166} — 6,166 characters that are long but cheap
     * to compile. Any bound derived from query LENGTH rather than from the engine's own refusal
     * would fire here, so this entry is what makes FR-006 un-gameable rather than merely stated.
     */
    @Test
    void noBoundFiresOnAnyQueryThatSucceedsToday() {
        RetrievalService service = QueryShapeBaselineFixture.fixtureService(projectRoot);
        Map<String, Object> fired = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : QueryShapeBaselineFixture.queries().entrySet()) {
            AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                    e.getValue(), null, null, QueryShapeBaselineFixture.controls());
            Object bounds = boundsOf(response);
            if (bounds != null && !String.valueOf(bounds).equals("[]")) {
                fired.put(e.getKey(), bounds);
            }
        }
        assertThat(fired)
                .as("no query that succeeds at HEAD may trip a bound; a length-derived bound would "
                        + "fire on cheap-prose-6166")
                .isEmpty();
    }

    /**
     * Reads {@code queryBounds} directly.
     *
     * <p>This was reflective while the golden was being captured, so the same control could compile
     * on the pre-feature tree. The component exists now, and the reflective form failed OPEN — a
     * rename would have turned "no bound fired" into a silent vacuous pass, which is the opposite of
     * what this assertion is for.
     */
    private static Object boundsOf(AgentNavigationResponse<RankedResult> response) {
        return response.queryBounds();
    }

    private static String payloadJson(RetrievalService service, String query) {
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                query, null, null, QueryShapeBaselineFixture.controls());
        return ResponseJson.toJson(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));
    }

    private static Path resolve(String name) {
        Path direct = BASELINE_DIR.resolve(name + ".json");
        if (Files.exists(direct) || Files.exists(direct.getParent())) {
            return direct;
        }
        // Surefire may run from the module directory rather than the reactor root.
        return Path.of("src", "test", "resources", "385", "baseline", name + ".json");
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
