package io.effective.retrieval.tests.context;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.tests.eval.ScorecardFixtureLoader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 335 — the byte-identity oracle for FR-005(a) / SC-002, captured from the <b>pre-change</b> build.
 *
 * <p><b>Why the capture lives in the tree instead of being a one-off script.</b> SC-002 claims byte identity
 * against a build that will not exist again once the feature lands. A golden regenerated afterwards proves
 * only self-consistency, so the capture routine is deliberately opt-in
 * ({@code -Der335.capture=true}) and the corpus it ranges over is held in
 * {@link RelatedContextArityBaseline}, shared with the comparison, so the two cannot drift apart and turn a
 * byte-identity claim into a claim about their intersection.
 *
 * <p><b>Feature 338 re-captured these goldens, and the re-capture was PROVEN safe rather than
 * assumed.</b> 338 adds an eighth component, {@code precision}, to {@code Evidence}, so every
 * {@code evidencePacket} entry gains one key. That is precisely the situation this class warns about:
 * a blind re-capture would overwrite the "before" with an "after" and silently convert SC-002 into a
 * self-comparison. So the delta was measured instead of trusted: a <b>structural JSON diff</b> walks
 * both documents to their leaves and reports <b>26 added leaves</b> — every one of them an
 * {@code evidencePacket[i]/precision} — with <b>zero removed and zero changed</b>. The byte-identity
 * claim this oracle exists to make therefore still holds for every value that existed before 338.
 *
 * <p><b>The first proof of this was retracted, and the reason is worth keeping.</b> It used a
 * character-level {@code difflib.SequenceMatcher} and reported "zero non-insert changes". That is not
 * the guarantee it sounds like: when the old characters happen to appear <em>in order</em> inside the
 * new text, a genuine replacement is representable as pure inserts. It was caught elsewhere in this
 * feature, where {@code "array"} → {@code "object"} reported zero non-insert changes. The conclusion
 * here survived the stronger oracle unchanged — but a proof that cannot fail on the thing it checks
 * is not a proof, so do not restore the character-level method here.
 *
 * <p>A useful side effect: all four members appear in real captured packets, which is FR-006b
 * (every member reachable on a served response) demonstrated end-to-end rather than by construction.
 *
 * <p><b>Arity is pinned to 20.</b> That makes the assembler's computed seed arity {@code max(5, 20) = 20} —
 * exactly what the pre-feature wiring served — so this oracle isolates the kind pushdown from the arity fix.
 * FR-005 requires those two claims to be reported separately, and merging them is how a "nothing changed"
 * statement gets published about a build where something did.
 */
class RelatedContextSeedWiringTest {

    private static final Path GOLDEN_DIR =
            Path.of("src", "test", "resources", "context", "335-pre-change-arity20");

    private static final String CAPTURE_PROPERTY = "er335.capture";

    /**
     * The ONLY volatile component in an {@code assemble_related_context} packet, enumerated here rather than
     * canonicalised silently.
     *
     * <p>Discovered by running the comparison against a freshly captured golden on the <b>unmodified</b>
     * build: it failed, and the entire diff was the index generation UUID, which
     * {@code IndexingCoordinator} mints per index pass and which reaches the wire twice — as
     * {@code generationId} and inside {@code snapshotId} ({@code index:<gen>:<gen>}). Every other byte of all
     * ten packets matched. Had this not been checked, the oracle would have been a golden that could never
     * pass, and the natural next move — regenerating it after the change — would have converted SC-002 into
     * a self-comparison.
     *
     * <p>Feature 320's rule is followed deliberately: a volatile field is <i>enumerated</i> before it is
     * excluded, never quietly normalised away. {@link #generationIdsArePresentAndWellFormed} keeps the
     * exclusion honest by asserting that both fields are actually there and non-blank — an exclusion must not
     * be able to hide the field's disappearance.
     */
    private static final java.util.regex.Pattern INDEX_GENERATION =
            java.util.regex.Pattern.compile("generation-[0-9a-fA-F-]{36}");

    private static final String GENERATION_PLACEHOLDER = "generation-<PER-RUN-UUID>";

    private static String canonical(String packetJson) {
        return INDEX_GENERATION.matcher(packetJson).replaceAll(GENERATION_PLACEHOLDER);
    }

    /**
     * T012 / RC-005 case 6 — FR-005(a), SC-002.
     *
     * <p><b>GREEN before and after, by construction.</b> No kind constraint is supplied and the arity is
     * pinned to the pre-feature value. A RED here does not mean the test is working; it means
     * default-inertness broke.
     */
    @Test
    void arityPinnedPacketsAreByteIdenticalToThePreChangeBuild(@TempDir Path tmp) throws IOException {
        ScorecardFixtureLoader.Loaded loaded = ScorecardFixtureLoader.loadInto(tmp);
        if (Boolean.getBoolean(CAPTURE_PROPERTY)) {
            capture(loaded);
            return;
        }
        assertThat(Files.isDirectory(GOLDEN_DIR))
                .as("the pre-change golden must be captured before any production edit (feature 335 T001); "
                        + "regenerating it after the change would prove only self-consistency")
                .isTrue();

        for (RelatedContextArityBaseline.Case c : RelatedContextArityBaseline.cases()) {
            RelatedContextResponse response = loaded.service().assembleRelatedContext(c.request().apply(loaded));
            Path golden = GOLDEN_DIR.resolve(c.name() + ".json");
            assertThat(Files.exists(golden))
                    .as("golden missing for baseline case '%s' — the capture and the comparison must range "
                            + "over the SAME corpus, or byte identity is a claim about their intersection",
                            c.name())
                    .isTrue();
            String before = Files.readString(golden, StandardCharsets.UTF_8);
            assertThat(canonical(ResponseJson.toJson(response)))
                    .as("arity-pinned packet for '%s' matches the historical bytes, the exact 410 graph delta and "
                            + "498's enumerated wire delta (Packet498Projection)",
                            c.name())
                    .isEqualTo(io.effective.retrieval.core.runtime.context.Packet498Projection
                            .apply(with410GraphExplanations(c.name(), before)));
        }
    }

    /** Keep the captured packet and apply only the measured explanation changes. */
    private static String with410GraphExplanations(String name, String before) throws IOException {
        if (!"safely-change-loadfoo".equals(name) && !"bare-loadfoo".equals(name)) {
            return before;
        }
        JsonNode packet = ResponseJson.mapper().readTree(before);
        String pkg = "com.example.scorecard.";
        ArrayNode seed = reasons(packet, 0, "java.method:" + pkg + "FooService#loadFoo()");
        if ("bare-loadfoo".equals(name)) {
            swapAdjacent(seed, 2);
        } else {
            // The call discovered this test method in reverse, so the later return to the seed
            // does not contribute a second explanation. The independent test edge still does.
            assertThat(seed.remove(2).asText()).isEqualTo("calls from " + pkg + "FooServiceTest#shouldLoadFoo()");
            ArrayNode caller = reasons(packet, 3, "java.method:" + pkg + "FooServiceTest#shouldLoadFoo()");
            caller.insert(1, "calls to " + pkg + "FooService#loadFoo()");
            caller.add("calls to " + pkg + "FooService");
            swapAdjacent(reasons(packet, 5, "java.class:" + pkg + "FooService"), 0);
        }
        return ResponseJson.mapper().writeValueAsString(packet);
    }

    private static ArrayNode reasons(JsonNode packet, int index, String artifactId) {
        JsonNode row = packet.path("rankedResources").get(index);
        assertThat(row.path("artifactId").asText()).isEqualTo(artifactId);
        return (ArrayNode) row.path("whyRelated");
    }

    private static void swapAdjacent(ArrayNode values, int index) {
        JsonNode first = values.get(index);
        values.set(index, values.get(index + 1));
        values.set(index + 1, first);
    }

    /**
     * Keeps the one enumerated exclusion honest: {@link #canonical} erases the generation UUID, so on its own
     * it would also mask the fields vanishing entirely. This asserts they are present and well-formed in a
     * live packet, so the exclusion narrows the comparison without weakening it.
     */
    @Test
    void generationIdsArePresentAndWellFormed(@TempDir Path tmp) {
        ScorecardFixtureLoader.Loaded loaded = ScorecardFixtureLoader.loadInto(tmp);
        RelatedContextResponse response = loaded.service().assembleRelatedContext(
                RelatedContextArityBaseline.cases().get(0).request().apply(loaded));

        assertThat(response.generationId()).matches("generation-[0-9a-fA-F-]{36}");
        assertThat(response.snapshotId())
                .isEqualTo("index:" + response.generationId() + ":" + response.generationId());
        assertThat(canonical(ResponseJson.toJson(response)))
                .as("canonicalisation must erase the UUID and nothing else — the placeholder must appear "
                        + "and no raw generation id may survive")
                .contains(GENERATION_PLACEHOLDER)
                .doesNotContain(response.generationId());
    }

    // -----------------------------------------------------------------------------------------------
    // T013 / RC-005 case 1w — FR-001, FR-002 through the PRODUCTION lambda.
    // -----------------------------------------------------------------------------------------------

    @Test
    void wiredInclusionPushdownAnchorsOnlyOnTheRequestedKind(@TempDir Path tmp) {
        ScorecardFixtureLoader.Loaded loaded = ScorecardFixtureLoader.loadInto(tmp);

        // The fixture's "foo" ranking mixes kinds, so the unconstrained packet anchors on more than one —
        // which is what lets a kind narrowing be observed at all.
        RelatedContextResponse unconstrained = loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder("foo").maxArtifacts(20).build());
        assertThat(seedKinds(unconstrained))
                .as("fixture precondition: the unconstrained packet anchors on a kind OTHER than java.class, "
                        + "or this case cannot distinguish a narrowed search from an unnarrowed one")
                .contains("java.method");

        RelatedContextResponse constrained = loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder("foo").maxArtifacts(20)
                        .allowedKinds(List.of("java.class")).build());

        assertThat(seedKinds(constrained))
                .as("every DISCOVERED seed must be of the requested kind — the production lambda must push "
                        + "allowedKinds into the search, not merely accept it (FR-002)")
                .isNotEmpty()
                .containsOnly("java.class");
    }

    // -----------------------------------------------------------------------------------------------
    // T014 / RC-005 case 1bw — TQ-007(b) through the PRODUCTION lambda. THE load-bearing one.
    //
    // A lambda that builds RetrievalControls WITHOUT the kind set returns the unnarrowed window, in which
    // the target artifact does not appear at all — so this cannot pass by accident, and no amount of
    // caller-side filtering can satisfy it.
    // -----------------------------------------------------------------------------------------------

    @Test
    void wiredOutOfWindowPushdownReachesAnArtifactTheUnnarrowedWindowNeverReturns(@TempDir Path tmp) {
        ScorecardFixtureLoader.Loaded loaded = ScorecardFixtureLoader.loadInto(tmp);

        // The fixture's ranking for "foo" is 7 rows, with the ONLY test.junit.method at rank 7.
        // maxArtifacts=1 ⇒ the assembler asks the search for max(5,1)=5 rows, so rank 7 is outside the
        // unnarrowed window entirely: no post-search filter can reach it, at any point in the pipeline.
        RelatedContextResponse unnarrowed = loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder("foo").maxArtifacts(1).build());
        List<String> unnarrowedSeeds = seedIds(unnarrowed);
        assertThat(unnarrowedSeeds)
                .as("fixture precondition: the unnarrowed five-row window anchors on something, and it is "
                        + "not the rank-7 test.junit.method")
                .isNotEmpty();
        assertThat(seedKinds(unnarrowed)).doesNotContain("test.junit.method");

        RelatedContextResponse constrained = loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder("foo").maxArtifacts(1)
                        .allowedKinds(List.of("test.junit.method")).build());

        assertThat(seedKinds(constrained))
                .as("narrowing the SEARCH must surface the rank-7 artifact that the unnarrowed window never "
                        + "returned — the only behaviour the port widening buys, and one no post-filter can "
                        + "produce (TQ-007(b))")
                .containsExactly("test.junit.method");
        assertThat(seedIds(constrained)).doesNotContainAnyElementsOf(unnarrowedSeeds);
    }

    // -----------------------------------------------------------------------------------------------
    // helpers
    // -----------------------------------------------------------------------------------------------

    /** `RelatedContextAssembler` stamps this on every seed's `whyRelated`. */
    private static final String SEED_MARKER = "Discovered seed matching the prompt.";

    private static List<String> seedIds(RelatedContextResponse r) {
        return r.rankedResources().stream()
                .filter(res -> res.whyRelated().contains(SEED_MARKER))
                .map(res -> res.artifactId())
                .toList();
    }

    private static List<String> seedKinds(RelatedContextResponse r) {
        return r.rankedResources().stream()
                .filter(res -> res.whyRelated().contains(SEED_MARKER))
                .map(res -> res.kind())
                .toList();
    }

    /**
     * Capture mode (T001). Run ONCE on the pre-change build:
     * {@code ./mvnw -pl retrieval-tests -am test -Dtest=RelatedContextSeedWiringTest -Der335.capture=true}
     *
     * <p>Opt-in rather than automatic: re-running it after a production edit would overwrite the "before"
     * with an "after" and silently convert SC-002 into a self-comparison.
     */
    private static void capture(ScorecardFixtureLoader.Loaded loaded) {
        try {
            Files.createDirectories(GOLDEN_DIR);
            for (RelatedContextArityBaseline.Case c : RelatedContextArityBaseline.cases()) {
                RelatedContextResponse response =
                        loaded.service().assembleRelatedContext(c.request().apply(loaded));
                Files.writeString(GOLDEN_DIR.resolve(c.name() + ".json"),
                        canonical(ResponseJson.toJson(response)), StandardCharsets.UTF_8);
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
