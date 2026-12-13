package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.ReviewExecution;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate;
import io.effective.retrieval.core.api.model.structural.StructuralSearchRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 384 (T001a capture / T033 control, FR-011): the four production entry points that reach
 * the same Lucene ranking WITHOUT passing through {@code searchArtifactsForAgent} must be
 * byte-identical after the guard lands.
 *
 * <p>Two design points, both of which a shorter version of this test would get wrong.
 *
 * <p><strong>Each tool is compared against its own captured payload</strong>, not against a
 * {@code search_artifacts} envelope. They are different shapes; comparing across them would assert
 * nothing about either.
 *
 * <p><strong>Exactly one delta is permitted, and it is asserted rather than tolerated.</strong>
 * {@code structural_search} serializes {@code AgentNavigationResponse} DIRECTLY, so appending a
 * nullable component to that shared record adds a literal {@code "queryReduction":null} to its
 * payload — the same mechanical ripple {@code tokenizationMode} (351) and {@code queryGrounding}
 * (369) already left there, and visible in the captured baseline. It cannot be suppressed with
 * {@code @JsonInclude(NON_NULL)}: {@code retrieval-core-api} has no Jackson dependency and must not
 * acquire one to tidy a null. So this control does not assert raw byte identity — it asserts that the
 * ONLY difference is that one key, which is a stronger statement than byte identity would have been,
 * because it fails on any other change including a ranking one.
 *
 * <p><strong>Comparison is over key-sorted JSON, because one of these payloads is not
 * order-deterministic — and that was found here, not assumed.</strong> {@code structural_search}
 * emits {@code matchedAttributes} whose key order varies run to run: it survives
 * {@code MapOrderCanonicalizer} (which sorts HashMaps but preserves LinkedHashMap order verbatim),
 * so its order is whatever an unordered upstream produced. That is a pre-existing property of that
 * tool, entirely independent of feature 384, and a raw byte comparison against it would be a flaky
 * control rather than a strong one. Sorting keys costs nothing FR-011 cares about: the property under
 * protection is rows, ranks and semantics, not the order two sibling keys happen to serialize in.
 *
 * <p><strong>Every free-text capture is OVER the threshold.</strong> FR-011's advertised failure
 * mode is a reducing helper added inside {@code LuceneArtifactSearch} — and such a helper fires
 * only above the threshold by construction. A control built from short prompts stays byte-identical
 * straight through that leak, which would make this test a guard that greens the exact defect it
 * exists to catch. {@code assemble_related_context}'s {@code prompt} and {@code resolve_symbol}'s
 * {@code name} are the two free-text inputs here, and both are captured long.
 */
class QueryGuardScopeIsolationTest {

    private static final Path BASELINE_DIR =
            Path.of("retrieval-tests", "src", "test", "resources", "384", "baseline-scope");
    private static final boolean CAPTURE = Boolean.getBoolean("er.384.capture");

    @TempDir
    Path projectRoot;

    @Test
    void theFourOutOfScopeLuceneEntryPointsAreByteIdenticalToThePreFeatureBaseline() throws IOException {
        RetrievalService service = QueryGuardBaselineFixture.fixtureService(projectRoot);
        String longFreeText = QueryGuardBaselineFixture.overThresholdQuery();
        assertThat(longFreeText.codePointCount(0, longFreeText.length()))
                .as("the free-text captures must be OVER the threshold or this control is vacuous")
                .isGreaterThan(QueryGuardBaselineFixture.THRESHOLD);

        Map<String, Function<RetrievalService, Object>> calls = new LinkedHashMap<>();
        calls.put("assemble-related-context-long-prompt", s -> s.assembleRelatedContext(
                new RelatedContextRequest(longFreeText, List.of(), null, 10, 10, 2,
                        1_000_000, 3, 3, false, false, "standard", List.of(), List.of())));
        calls.put("resolve-symbol-long-name", s -> s.resolveSymbol(
                new ResolveSymbolRequest(longFreeText, null, 10)));
        calls.put("structural-search", s -> s.structuralSearchOutcome(
                new StructuralSearchRequest(new StructuralPredicate.Leaf("kind", "java.class"), 10,
                        1_000_000, null, null, null)));
        calls.put("assemble-review-context-long-target", s -> s.assembleReviewContext(
                "reviewer",
                List.of(new ReviewTarget(longFreeText, TargetKind.NAME)),
                List.of(), ReviewControls.defaults(), ReviewExecution.defaults(), null));

        Map<String, String> failures = new LinkedHashMap<>();
        for (Map.Entry<String, Function<RetrievalService, Object>> e : calls.entrySet()) {
            String outcome = outcome(service, e.getValue());
            Path file = resolve(e.getKey());
            if (!CAPTURE && e.getKey().equals(RELATED_CONTEXT)) {
                assertSupersededByFeature385(Files.readString(file, StandardCharsets.UTF_8), outcome);
                continue;
            }
            if (CAPTURE) {
                Files.createDirectories(file.getParent());
                Files.writeString(file, outcome, StandardCharsets.UTF_8);
                continue;
            }
            String expected = Files.readString(file, StandardCharsets.UTF_8);
            if (e.getKey().equals(RESOLVE_LONG_NAME)) {
                outcome = withoutFeature515Deltas(outcome);
            }
            // The one permitted delta (see the class javadoc): a null-valued queryReduction key where
            // the tool serializes the shared envelope record directly. Normalising it away here means
            // any OTHER difference — a row, a rank, a score, a diagnostic — still fails.
            String normalised = canonical(outcome
                    .replace(",\"queryReduction\":null", "")
                    .replace(",\"queryBounds\":null", ""));
            if (!canonical(expected).equals(normalised)) {
                int i = 0;
                String canonicalExpected = canonical(expected);
                int max = Math.min(canonicalExpected.length(), normalised.length());
                while (i < max && canonicalExpected.charAt(i) == normalised.charAt(i)) {
                    i++;
                }
                failures.put(e.getKey(), "first difference at offset " + i
                        + "\n  expected: ..." + canonicalExpected.substring(Math.max(0, i - 40),
                                Math.min(canonicalExpected.length(), i + 80))
                        + "\n  actual:   ..." + normalised.substring(Math.max(0, i - 40),
                                Math.min(normalised.length(), i + 80)));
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
                .as("out-of-scope Lucene entry points that the guard perturbed (FR-011)")
                .isEmpty();

        // The normalisation above must not be silently doing nothing. If structural_search stopped
        // emitting the key, the stripping would be inert and this control would quietly weaken into a
        // plain byte comparison that happens to pass — so assert the delta it forgives actually exists.
        String structural = outcome(service, calls.get("structural-search"));
        assertThat(structural)
                .as("the permitted delta must be REAL, or the normalisation is a vacuous clause")
                .contains("\"queryReduction\":null");
        assertThat(structural)
                .as("feature 385 appended a second nullable component, with the same mechanical "
                        + "ripple on the one tool that serializes the record directly — asserted for "
                        + "the same reason: a stripping clause that forgives an absent key forgives "
                        + "nothing and quietly weakens this control")
                .contains("\"queryBounds\":null");
    }

    /** The entry feature 515 changes by design, and the key it is filed under. */
    private static final String RESOLVE_LONG_NAME = "resolve-symbol-long-name";

    /** The 317 no_match action when no near miss exists: what the 384 baseline recorded. */
    private static final String PRE_515_ACTION = "No symbol resolved under that name and no close match exists. "
            + "Search for the term with search_artifacts instead of resolving again.";

    /**
     * Feature 515 (FR-001, FR-006): the over-threshold free text is a no_match whose pieces contain indexed names,
     * so the outcome now carries {@code tokenNearMisses} and the no_match action points at them. Those two deltas,
     * and only those, are undone here, so a guard leak into resolve still fails. Each is asserted REAL first, for
     * the reason the queryReduction clause below is: a normalisation that forgives an absent delta forgives
     * nothing.
     */
    private static String withoutFeature515Deltas(String outcome) {
        try {
            ObjectNode tree = (ObjectNode) JSON.readTree(outcome);
            assertThat(tree.path("tokenNearMisses").size()).as("515: the long name carries token rows").isPositive();
            assertThat(tree.path("nearMisses").size()).as("515: the baseline's action assumes no near miss").isZero();
            tree.remove("tokenNearMisses");
            int reset = 0;
            for (JsonNode diagnostic : tree.path("diagnostics")) {
                if ("resolve.no_match".equals(diagnostic.path("code").asText())) {
                    assertThat(diagnostic.path("recommendedAction").asText()).isNotEqualTo(PRE_515_ACTION);
                    ((ObjectNode) diagnostic).put("recommendedAction", PRE_515_ACTION);
                    reset++;
                }
            }
            assertThat(reset).as("515: exactly one no_match action is reset").isEqualTo(1);
            return tree.toString();
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** The one entry feature 385 deliberately changed, and the key it is filed under. */
    private static final String RELATED_CONTEXT = "assemble-related-context-long-prompt";

    /**
     * Feature 385: this entry's 384-era baseline is SUPERSEDED, and superseding it is the point of
     * that feature rather than an inconvenience for this one.
     *
     * <p>The captured outcome is not a payload — it is the recorded exception. A 4,000-code-point
     * prompt did not reach {@code assemble_related_context}'s ranking at all; the probe's whole-query
     * wildcard refused to compile and the caller got nothing (ROADMAP {@code #278}). Feature 385
     * bounded that shape, so the same call now returns.
     *
     * <p>The baseline file is left EXACTLY as 384 captured it, and this method asserts the transition
     * instead: the recorded outcome must still be that throw, and the current outcome must be a
     * packet carrying the bound that replaced it. Re-blessing the file would have deleted the
     * evidence that the defect was ever there — and would have made this control pass whether or not
     * 385 did anything.
     */
    private static void assertSupersededByFeature385(String captured, String current) {
        assertThat(captured)
                .as("the 384 baseline for this entry must still be the recorded #278 exception; if it "
                        + "is not, this supersession clause is asserting a transition that already "
                        + "happened and proves nothing")
                .startsWith("__THREW__")
                .contains("TooComplexToDeterminizeException");
        assertThat(current)
                .as("385's whole claim on this surface: the call returns instead of refusing")
                .doesNotStartWith("__THREW__");
        assertThat(current)
                .as("and it says what it cut, rather than returning a quietly narrowed answer")
                .contains(io.effective.retrieval.core.api.model.SearchDiagnosticCodes
                        .QUERY_BOUND_CONTAINS_TIER_SKIPPED);
        // 384's ACTUAL property for this entry, which the supersession must not drop with the byte
        // comparison: no query reduction happens outside the guarded path. A reducer added inside
        // assembleRelatedContext would otherwise leave this clause green.
        assertThat(current)
                .as("feature 384's contract still holds here: this entry does not reduce")
                .doesNotContain("queryReduction");
    }

    /** Payload, or the exception — the same recording rule as the search control. */
    private static String outcome(RetrievalService service, Function<RetrievalService, Object> call) {
        try {
            return ResponseJson.toJson(call.apply(service));
        } catch (RuntimeException ex) {
            return QueryGuardByteIdentityTest.THREW + ex.getClass().getName();
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    /** Key-sorted JSON, or the raw string when the payload is a recorded throw rather than JSON. */
    private static String canonical(String json) {
        if (json.startsWith(QueryGuardByteIdentityTest.THREW)) {
            return json;
        }
        try {
            return sort(JSON.readTree(json)).toString();
        } catch (Exception ex) {
            return json;
        }
    }

    private static JsonNode sort(JsonNode node) {
        if (node instanceof ObjectNode object) {
            ObjectNode sorted = JSON.createObjectNode();
            java.util.List<String> keys = new java.util.ArrayList<>();
            object.fieldNames().forEachRemaining(keys::add);
            java.util.Collections.sort(keys);
            keys.forEach(k -> sorted.set(k, sort(object.get(k))));
            return sorted;
        }
        if (node instanceof ArrayNode array) {
            ArrayNode out = JSON.createArrayNode();
            array.forEach(child -> out.add(sort(child)));
            return out;
        }
        return node;
    }

    private static Path resolve(String name) {
        Path direct = BASELINE_DIR.resolve(name + ".json");
        if (Files.exists(direct) || Files.exists(direct.getParent())) {
            return direct;
        }
        return Path.of("src", "test", "resources", "384", "baseline-scope", name + ".json");
    }
}
