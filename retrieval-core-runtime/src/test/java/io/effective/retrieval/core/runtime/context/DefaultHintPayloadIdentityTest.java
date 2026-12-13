package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 372, T010 — the shipped default hint path did not move.
 *
 * <p>FR-015 changes {@link RelatedContextHintPlanner} to test the limit before appending rather than
 * after. That is a one-line change on a path every {@code assemble_related_context} call takes, so the
 * single highest-risk claim in this feature is that <b>every limit &ge; 1 is unaffected</b> and only
 * {@code limit = 0} moves.
 *
 * <p><b>What this test proves, stated exactly, because over-claiming an identity check is how
 * feature 371 shipped a golden that proved self-consistency instead of identity.</b> It proves two
 * things:
 *
 * <ol>
 *   <li>the recorded hints in {@code /context/default-hint-corpus.json} are a
 *       <i>default-limit</i> corpus — every {@code followUpHints} array is within the schema default
 *       of 8 and carries contiguous ranks from 1 — so the corpus is consistent with the shipped
 *       default and none of its rows could have been produced at {@code limit = 0}; and</li>
 *   <li>the planner's cut is <b>prefix-stable</b>: the hints for limit N are exactly the first N of
 *       the hints for any larger limit. That is the property which makes "only limit 0 moved" a
 *       consequence rather than an assertion — if the new loop had shifted the cut by one anywhere,
 *       some N would stop being a prefix of N+1.</li>
 * </ol>
 *
 * <p><b>What it does NOT prove.</b> It does not re-run {@code assemble_related_context} end to end
 * and diff the served bytes: those packets were captured against an indexed OpenMRS corpus that no
 * unit test can rebuild. This is a contract-level identity check plus a corpus-consistency check, and
 * it is named that way rather than "byte identity" so a later reader does not credit it with more
 * than it did.
 *
 * <p>The compact fixture retains the exact hint arrays from 66 captured packets and the names of
 * two metadata captures without hints: 68 entries and 319 hints in total. Unused packet diagnostics
 * and metadata bodies are omitted. The original captures remain unchanged in the private archive.
 */
class DefaultHintPayloadIdentityTest {

    /** The schema default for {@code followUpHintLimit} (assemble_related_context.schema.json:65-70). */
    private static final int SCHEMA_DEFAULT_LIMIT = 8;

    private final RelatedContextHintPlanner planner = new RelatedContextHintPlanner();

    private static Artifact artifact() {
        Evidence ev = new Evidence("fixture", "src/X.java", 1, 2, "decl", "declaration", Confidence.EXACT);
        return new Artifact("java.method:a.b.Svc#save()", "java.method", "root", "save()", "save()",
                "summary", "", "src/X.java", Map.of(), "fixture", "gen-1", List.of(ev));
    }

    private static RankedResource resource(Artifact a) {
        return new RankedResource(1, a.id(), a.kind(), a.name(), a.qualifiedName(), a.module(), a.producer(),
                100, "primary", null, List.of("why"), null, List.of(), List.of(), null);
    }

    private List<FollowUpHint> plan(int limit) {
        Artifact method = artifact();
        return planner.plan(RelatedIntent.MODIFY, method, List.of(resource(method)),
                true, true, "save method", id -> method, id -> "cluster-1", limit);
    }

    @Test
    @DisplayName("the recorded hint corpus is consistent with the shipped default limit")
    void committedPacketsAreConsistentWithTheShippedDefault() throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        JsonNode cases;
        try (InputStream input = getClass().getResourceAsStream("/context/default-hint-corpus.json")) {
            assertThat(input).as("the recorded hint corpus must be on the test classpath").isNotNull();
            cases = mapper.readTree(input).path("cases");
        }
        assertThat(cases.isArray()).as("the corpus contains an array of named captures").isTrue();
        List<String> offenders = new ArrayList<>();
        List<String> captures = new ArrayList<>();
        List<String> metadataCaptures = new ArrayList<>();
        int packets = 0;
        int totalHints = 0;

        for (JsonNode entry : cases) {
            packets++;
            String capture = entry.path("capture").asText();
            assertThat(capture).as("each recorded entry has its original capture name").isNotBlank();
            captures.add(capture);
            JsonNode hints = entry.path("followUpHints");
            if (hints.isMissingNode()) {
                metadataCaptures.add(capture);
            } else {
                assertThat(hints.isArray()).as("hint array in %s", capture).isTrue();
            }
            totalHints += hints.size();
            if (hints.size() > SCHEMA_DEFAULT_LIMIT) {
                offenders.add(capture + " has " + hints.size() + " hints");
            }
            for (int i = 0; i < hints.size(); i++) {
                int rank = hints.get(i).path("rank").asInt(-1);
                if (rank != i + 1) {
                    offenders.add(capture + " rank[" + i + "]=" + rank + ", expected " + (i + 1));
                }
            }
        }

        assertThat(packets).as("the corpus size is load-bearing evidence and is pinned").isEqualTo(68);
        assertThat(captures).as("each original capture contributes once").doesNotHaveDuplicates();
        assertThat(metadataCaptures).as("only the two original metadata captures have no hint array")
                .containsExactly("identity.json", "nondeterminism.json");
        assertThat(offenders)
                .as("every committed packet must sit within the schema default of %d with contiguous "
                        + "ranks from 1; a packet outside that was not produced by the shipped default "
                        + "path and could not serve as this feature's identity evidence",
                        SCHEMA_DEFAULT_LIMIT)
                .isEmpty();
        assertThat(totalHints)
                .as("total hints across the corpus — pinned so a silently regenerated corpus is visible")
                .isEqualTo(319);
    }

    /**
     * <b>This is a REGRESSION GUARD, not a TQ-008 plant, and it could not have been red.</b> The old
     * add-then-check loop and the new check-then-add loop return identical output for every
     * {@code limit >= 1} — that is precisely the claim being protected — so this test passed before
     * the fix and passes after it. It is recorded as a guard rather than counted as a control,
     * because a control list that quietly contains a non-control is how the tally of "guards proven
     * to fail" drifts (the same reason T030 is labelled a characterization test).
     *
     * <p>Its value is forward-looking: any future edit to the cut that shifts it by one breaks
     * prefix-stability here.
     */
    @Test
    @DisplayName("REGRESSION GUARD (never red): the cut is prefix-stable — limit N is the first N of N+1")
    void theCutIsPrefixStableAcrossEveryNonZeroLimit() {
        List<FollowUpHint> widest = plan(SCHEMA_DEFAULT_LIMIT + 12);
        assertThat(widest.size())
                .as("the fixture must produce more than one hint or prefix-stability is vacuous")
                .isGreaterThan(1);

        for (int n = 1; n <= widest.size(); n++) {
            List<FollowUpHint> narrower = plan(n);
            assertThat(narrower)
                    .as("limit %d must be exactly the first %d hints of the unbounded plan — if the "
                            + "FR-015 loop change had shifted the cut anywhere, this is where it shows",
                            n, n)
                    .isEqualTo(widest.subList(0, n));
        }
    }

    @Test
    @DisplayName("REGRESSION GUARD (never red): the shipped default of 8 is unchanged")
    void theShippedDefaultIsUnchanged() {
        List<FollowUpHint> atDefault = plan(SCHEMA_DEFAULT_LIMIT);
        List<FollowUpHint> unbounded = plan(SCHEMA_DEFAULT_LIMIT + 12);

        assertThat(atDefault)
                .as("the default path is the one every assemble_related_context call takes")
                .isEqualTo(unbounded.subList(0, Math.min(SCHEMA_DEFAULT_LIMIT, unbounded.size())));
    }
}
