package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 326 (ROADMAP #144, stage (b) second slice) — the committed PRE-CHANGE traverse envelope
 * goldens under {@code src/test/resources/golden326/}, captured ONCE from the UNCHANGED
 * pre-extraction implementation via {@code -Der326.regenGoldens=<dir>} (the 196/197 mechanism) and
 * rendered through {@link Canonical326}.
 *
 * <h2>Why this corpus had to be built rather than inherited</h2>
 *
 * {@code golden196/} is the search envelope. {@code golden197/} is eight {@code flow-*}, four
 * {@code impact-*} and one {@code trace-rider-fixture}. <b>Neither contains a traverse case</b>, so
 * the surface feature 326 moves had no identity oracle at all, and the 33 traverse-facing test
 * files are a regression net rather than a proof. Capturing this corpus BEFORE the extraction is
 * the whole point: a golden captured afterwards records whatever the new code does.
 *
 * <p><b>Golden regeneration is FORBIDDEN for the life of feature 326.</b> A mismatch means the
 * extraction changed behaviour — never that the golden is stale.
 *
 * <h2>The two freshness cases are the sharp ones</h2>
 *
 * {@code traverse-invalid-id-wired-diff} and {@code traverse-invalid-id-unwired-diff} sit on the
 * same arm and differ only in {@code isWired()}, because that is what the freshness ternary at the
 * head of {@code TraverseReadModel.traverseWithSnapshot} branches on. A single differential case cannot kill both substitutions — "always read
 * {@code status().freshness()}" and "always read the raw field" each survive the case that agrees
 * with it. {@link #theTwoFreshnessVocabulariesActuallyDifferInBothFixtures()} refuses to let the
 * fixtures degrade into agreement, which would make the pair decorative.
 */
class TraverseEnvelopeByteIdentityTest {

    private static final String GOLDEN_DIR = "/golden326/";

    @TempDir
    Path projectRoot;

    /**
     * Renders every case. Insertion order is the documented case order; the map is
     * {@link LinkedHashMap} so a capture run writes them predictably.
     */
    private Map<String, String> renderAll() {
        Map<String, String> rendered = new LinkedHashMap<>();

        // --- the four pre-load short-circuits ---------------------------------------------------

        RetrievalService wiredDiff = TraverseGolden326Fixture.wiredDiffering(projectRoot);
        rendered.put("traverse-invalid-id-wired-diff",
                Canonical326.envelope(wiredDiff.traverseWithSnapshot(query("  ", null))));

        RetrievalService partialDiff = TraverseGolden326Fixture.partiallyWiredDiffering(projectRoot);
        rendered.put("traverse-invalid-id-unwired-diff",
                Canonical326.envelope(partialDiff.traverseWithSnapshot(query("  ", null))));

        rendered.put("traverse-unwired-diff",
                Canonical326.envelope(partialDiff.traverseWithSnapshot(
                        query(TraverseGolden326Fixture.CHAIN_HEAD, null))));

        rendered.put("traverse-not-indexed",
                Canonical326.envelope(TraverseGolden326Fixture.notIndexed(projectRoot)
                        .traverseWithSnapshot(query(TraverseGolden326Fixture.CHAIN_HEAD, null))));

        rendered.put("traverse-stale-generation",
                Canonical326.envelope(TraverseGolden326Fixture.staleGeneration(projectRoot)
                        .traverseWithSnapshot(query(TraverseGolden326Fixture.CHAIN_HEAD, null))));

        // --- the walks ---------------------------------------------------------------------------

        RetrievalService healthy = TraverseGolden326Fixture.healthy(projectRoot);

        rendered.put("traverse-discovery",
                Canonical326.envelope(healthy.traverseWithSnapshot(
                        new RetrievalService.TraverseQuery(TraverseGolden326Fixture.CHAIN_HEAD, null,
                                3, 5, Set.of(), RetrievalService.TraverseDirection.FORWARD))));

        rendered.put("traverse-target",
                Canonical326.envelope(healthy.traverseWithSnapshot(
                        query(TraverseGolden326Fixture.CHAIN_HEAD, TraverseGolden326Fixture.CHAIN_TAIL))));

        // 18 spokes against the default maxPaths of 15 → truncated=true.
        rendered.put("traverse-truncated",
                Canonical326.envelope(healthy.traverseWithSnapshot(
                        query(TraverseGolden326Fixture.HUB, null))));

        // Target mode + a one-node budget → the search aborts and reports it honestly.
        rendered.put("traverse-budget-exhausted",
                Canonical326.envelope(TraverseGolden326Fixture.healthy(projectRoot)
                        .withTraceNodeBudget(1)
                        .traverseWithSnapshot(query(TraverseGolden326Fixture.CHAIN_HEAD,
                                TraverseGolden326Fixture.CHAIN_TAIL))));

        rendered.put("traverse-reverse-polymorphic-union",
                Canonical326.envelope(healthy.traverseWithSnapshot(
                        new RetrievalService.TraverseQuery(TraverseGolden326Fixture.UNION_SUBJECT, null,
                                3, 15, Set.of(), RetrievalService.TraverseDirection.REVERSE))));

        rendered.put("traverse-empty-whynot",
                Canonical326.envelope(healthy.traverseWithSnapshot(
                        query(TraverseGolden326Fixture.ISOLATED, null))));

        return rendered;
    }

    @Test
    void everyTraverseEnvelopeMatchesTheCommittedPreChangeGolden() throws IOException {
        Map<String, String> rendered = renderAll();

        assertThat(rendered)
                .as("the eleven documented case ids — a dropped arm is a silent loss of coverage")
                .containsOnlyKeys("traverse-invalid-id-wired-diff", "traverse-invalid-id-unwired-diff",
                        "traverse-unwired-diff", "traverse-not-indexed", "traverse-stale-generation",
                        "traverse-discovery", "traverse-target", "traverse-truncated",
                        "traverse-budget-exhausted", "traverse-reverse-polymorphic-union",
                        "traverse-empty-whynot");

        String regenDir = System.getProperty("er326.regenGoldens");
        for (Map.Entry<String, String> entry : rendered.entrySet()) {
            byte[] actual = entry.getValue().getBytes(StandardCharsets.UTF_8);
            if (regenDir != null && !regenDir.isBlank()) {
                Path target = Path.of(regenDir).resolve(entry.getKey() + ".golden");
                Files.createDirectories(target.getParent());
                Files.write(target, actual);
                continue;
            }
            assertThat(actual)
                    .as("traverse envelope bytes for case %s vs the committed pre-change golden",
                            entry.getKey())
                    .isEqualTo(golden(entry.getKey()));
        }
        assertThat(regenDir)
                .as("golden regeneration mode must never run in the suite")
                .isNull();
    }

    /**
     * The precondition that makes the differential pair worth having. If the two vocabularies hold
     * the same string at capture time, an implementation that collapses them into one source
     * reproduces both goldens byte-for-byte and the corpus certifies the collapse instead of
     * catching it — which is how two of feature 325's three freshness guards turned out to be
     * toothless.
     */
    @Test
    void theTwoFreshnessVocabulariesActuallyDifferInBothFixtures() {
        RetrievalService wired = TraverseGolden326Fixture.wiredDiffering(projectRoot);
        assertThat(wired.status().freshness())
                .as("wired fixture: status() must resolve FRESH from the manifest")
                .isEqualTo("FRESH")
                .isNotEqualTo(TraverseGolden326Fixture.RAW_FRESHNESS_MARKER);

        RetrievalService partial = TraverseGolden326Fixture.partiallyWiredDiffering(projectRoot);
        assertThat(isWired(partial))
                .as("the partially-wired fixture must take the FALSE branch of the freshness ternary; if "
                        + "it were wired this case would duplicate the wired one and FR-009b would be "
                        + "satisfied by two copies of the same branch")
                .isFalse();
        assertThat(partial.status().freshness())
                .as("partially-wired fixture: status() must STILL resolve from the manifest — a fully "
                        + "unwired service returns the raw field itself from status(), which "
                        + "would make this case unable to detect an always-status() substitution")
                .isNotEqualTo(TraverseGolden326Fixture.RAW_FRESHNESS_MARKER);
    }

    /** {@code isWired()} is private; the branch it selects is what FR-009b constrains. */
    private static boolean isWired(RetrievalService service) {
        try {
            java.lang.reflect.Method m = RetrievalService.class.getDeclaredMethod("isWired");
            m.setAccessible(true);
            return (boolean) m.invoke(service);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("isWired() moved or changed shape", e);
        }
    }

    private static RetrievalService.TraverseQuery query(String from, String to) {
        return new RetrievalService.TraverseQuery(from, to, 0, 0, Set.of(),
                RetrievalService.TraverseDirection.FORWARD);
    }

    private byte[] golden(String caseId) throws IOException {
        String resource = GOLDEN_DIR + caseId + ".golden";
        try (InputStream in = getClass().getResourceAsStream(resource)) {
            assertThat(in).as("missing committed golden resource %s", resource).isNotNull();
            return in.readAllBytes();
        }
    }
}
