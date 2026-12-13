package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 394 — the silent cases. This is a CHARACTERIZATION suite, not a red-first one: every case
 * is green at the pre-feature head by construction and must stay green, and that is the whole of its
 * claim. It is reported separately from the red-first suite in {@code evidence/test-quality.md} so a
 * green run here is never counted as a passed RED gate.
 *
 * <p>The goldens it reads are the bytes the shipped truncator produced before the feature
 * ({@code 394/head-goldens.tsv}, {@code kind=identity}). Case definitions come from
 * {@link HintShedGoldens} so the golden and the assertion cannot describe different pages.
 */
class HintShedNoOpTest {

    private static final String SHED_CODE = "retrieval.refinement_hints_shed";
    private static final Map<String, HintShedGoldens.Observation> HEAD = HintShedGoldens.load();

    /** Every identity case this class actually asserted, so the roster test checks names and not counts. */
    private static final java.util.Set<String> ASSERTED = new java.util.TreeSet<>();

    private static HintShedGoldens.Case caseNamed(String name) {
        return HintShedGoldens.cases().stream()
                .filter(c -> c.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no golden case named " + name));
    }

    /** Assert the served bytes are exactly what the pre-feature head produced, and carry no shed code. */
    private static void assertUnchanged(String name) {
        HintShedGoldens.Case testCase = caseNamed(name);
        HintShedGoldens.Observation golden = HEAD.get(name);
        assertThat(golden).as("golden row for %s", name).isNotNull();
        assertThat(golden.kind()).as("%s is an identity case", name).isEqualTo(HintShedGoldens.Case.IDENTITY);

        ASSERTED.add(name);
        HintShedGoldens.Observation now = HintShedGoldens.observe(testCase);

        assertThat(now.sha256()).as("%s served bytes (head %d B / %d rows / %s, now %d B / %d rows / %s)",
                        name, golden.bytes(), golden.rows(), golden.reason(),
                        now.bytes(), now.rows(), now.reason())
                .isEqualTo(golden.sha256());
        assertThat(now.bytes()).isEqualTo(golden.bytes());
        assertThat(now.rows()).isEqualTo(golden.rows());
        assertThat(now.reason()).isEqualTo(golden.reason());

        String json = ResponseJson.toJson(new McpResponseTruncator()
                .enforce(MaddSeamTestSupport.descriptor("search_artifacts", testCase.bound()),
                        testCase.page().get()));
        assertThat(json).as("%s discloses no shed because none happened", name).doesNotContain(SHED_CODE);
    }

    // ------------------------------------------------------------------ C6: the five silent rows

    @Test
    @DisplayName("C6: rows too large to fit even without the hints — the hint is not traded for nothing")
    void rowsTooLargeAfterTheShedAreUnchanged() {
        assertUnchanged("c6-rows-too-large-after-shed");
    }

    @Test
    @DisplayName("C6: a page carrying no refinementHints key at all is unchanged")
    void aPageWithNoHintsIsUnchanged() {
        assertUnchanged("c6-hints-absent");
    }

    @Test
    @DisplayName("C6: an EMPTY refinementHints is not sheddable — shedding it would recover nothing")
    void anEmptyHintListIsUnchanged() {
        assertUnchanged("c6-hints-empty");
    }

    @Test
    @DisplayName("C6: a refinementHints that is not a collection is left alone and does not throw")
    void aNonCollectionHintValueIsUnchangedAndDoesNotThrow() {
        HintShedGoldens.Case testCase = caseNamed("c6-hints-not-a-collection");
        assertThatCode(() -> new McpResponseTruncator().enforce(
                MaddSeamTestSupport.descriptor("search_artifacts", testCase.bound()), testCase.page().get()))
                .doesNotThrowAnyException();

        assertUnchanged("c6-hints-not-a-collection");
    }

    @Test
    @DisplayName("C6/US3.1: a page already serving a row keeps its hint — 4 of 100 rows and a 60 KB hint, unchanged")
    void aPageAlreadyServingARowKeepsItsHint() {
        assertUnchanged("c6-already-serving-a-row");

        HintShedGoldens.Case testCase = caseNamed("c6-already-serving-a-row");
        Map<?, ?> served = (Map<?, ?>) new McpResponseTruncator().enforce(
                MaddSeamTestSupport.descriptor("search_artifacts", testCase.bound()), testCase.page().get());
        assertThat(served.containsKey("refinementHints"))
                .as("the disclosed limit: the shed does not maximise rows").isTrue();
        assertThat((List<?>) served.get("data")).hasSize(4);
    }

    // ------------------------------------------------------------------ SC-004: the bound sweep

    @Test
    @DisplayName("SC-004: a bound sweep over {300, 600, 900, 4096, 8192, 16384, 65536} is byte-identical")
    void theBoundSweepIsByteIdentical() {
        for (int bound : List.of(300, 600, 900, 4_096, 8_192, 16_384, 65_536)) {
            assertUnchanged("sc004-bound-" + bound);
        }
    }

    @Test
    @DisplayName("SC-004: the 100x800 shape is byte-identical at a hint that costs nothing and at one that costs 96 rows")
    void theHundredRowShapeIsByteIdenticalAtBothHintSizes() {
        assertUnchanged("sc004-100x800-hint-64");
        assertUnchanged("sc004-100x800-hint-60000");
    }

    // ------------------------------------------------------------------ C9: a shape with no hints to shed

    @Test
    @DisplayName("C9: the traverse shape declares no refinementHints and is byte-identical")
    void theTraverseShapeIsUntouched() {
        assertUnchanged("traverse-shape");
    }

    // ------------------------------------------------------------------ the goldens themselves

    @Test
    @org.junit.jupiter.api.Order(Integer.MAX_VALUE)
    @DisplayName("every identity golden is asserted BY NAME by a case above, and every unshed golden by the recovery suite")
    void everyGoldenRowHasAnAssertion() {
        // By NAME rather than by count: a count check passes if a case is renamed in both cases() and
        // the .tsv while its test method is deleted, leaving a golden nothing asserts. Every
        // assertUnchanged records the name it checked (fresh-Opus final review, optional).
        for (String name : List.of("c6-rows-too-large-after-shed", "c6-hints-absent", "c6-hints-empty",
                "c6-hints-not-a-collection", "c6-already-serving-a-row", "sc004-bound-300",
                "sc004-bound-600", "sc004-bound-900", "sc004-bound-4096", "sc004-bound-8192",
                "sc004-bound-16384", "sc004-bound-65536", "sc004-100x800-hint-64",
                "sc004-100x800-hint-60000", "traverse-shape")) {
            assertUnchanged(name);
        }

        List<String> identity = HEAD.values().stream()
                .filter(o -> o.kind().equals(HintShedGoldens.Case.IDENTITY))
                .map(HintShedGoldens.Observation::name).sorted().toList();
        List<String> unshed = HEAD.values().stream()
                .filter(o -> o.kind().equals(HintShedGoldens.Case.UNSHED))
                .map(HintShedGoldens.Observation::name).toList();

        assertThat(ASSERTED).as("every identity golden is asserted by name")
                .containsExactlyElementsOf(identity);
        assertThat(unshed).containsExactlyInAnyOrder(
                "unshed-5x40-hint-64420", "unshed-5x40-hint-70000", "unshed-100x800-hint-64500");
        assertThat(HintShedGoldens.cases()).as("the file and the case list have not drifted")
                .hasSize(HEAD.size());
    }
}
