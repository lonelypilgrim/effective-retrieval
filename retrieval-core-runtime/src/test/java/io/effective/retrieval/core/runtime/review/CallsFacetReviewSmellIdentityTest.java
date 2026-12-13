package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.review.ImpactRef;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.TargetReview;
import io.effective.retrieval.core.api.model.smell.DetectSmellsResult;
import io.effective.retrieval.core.api.model.smell.SmellFinding;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.smells.DetectSmellsRequest;
import io.effective.retrieval.core.runtime.smells.GraphSmellService;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 343 — the END-TO-END half of the null-policy identity proof, at the two REAL non-flagship call
 * sites.
 *
 * <p>{@code CallsFacetPolicyIdentityTest} pins the seam. This class pins the two surfaces that reach it:
 * {@code ReviewContextAssembler.impact} ({@code assemble_review_context}) and
 * {@code GraphSmellService.untestedImpactFindings} ({@code detect_smells}). Both call the 3-arg
 * {@code findImpacted}, which passes a {@code null} policy; neither is a flagship {@code calls} walk and
 * neither has any spec authority to narrow.
 *
 * <p>Both fixtures below are built so a filtered walk would give a VISIBLY different answer — the smells
 * case sits exactly on the 25-hop threshold with 10 of the 25 callers labelled {@code may}/{@code method-ref},
 * so a filtered walk would count 15 and the finding would vanish entirely. That is what makes this an
 * identity claim rather than a fixture that happens not to contain the interesting edges.
 */
class CallsFacetReviewSmellIdentityTest {

    private static final String GEN = "gen-343";

    private final ReviewContextAssembler assembler = new ReviewContextAssembler(
            new ArtifactStructureService(new StructureProviderRegistry(List.of())),
            new TestCoverageReadModel(),
            new GraphTraversalService());

    private final GraphSmellService smells = new GraphSmellService();

    // ---- detect_smells ---------------------------------------------------------------------------

    @Test
    @DisplayName("detect_smells counts EVERY reverse caller, including may and method-ref ones")
    void detectSmellsIsUnfiltered() {
        // 25 distinct callers, exactly the coverage.untested-impact threshold. Ten of them carry facet
        // labels the two flagship defaults would drop; if this walk were filtered the count would be 15,
        // fall below the threshold, and the finding would not fire at all.
        GraphSnapshot graph = subjectWithLabelledCallers(25, 10);

        DetectSmellsResult result = smells.detectSmells(graph, "CURRENT",
                new DetectSmellsRequest(null, Set.of("coverage.untested-impact"), 50, null, null));

        assertThat(result.findings()).hasSize(1);
        SmellFinding finding = result.findings().get(0);
        assertThat(finding.metrics())
                .as("the impact count must be the FULL 25, not the 15 a default-filtered walk would see")
                .containsEntry("impactCount", 25)
                .containsEntry("threshold", 25);
    }

    @Test
    @DisplayName("the smells fixture really is discriminating: 15 unlabelled callers do NOT fire")
    void theSmellsFixtureIsDiscriminating() {
        // The control that makes the case above non-vacuous. Fifteen callers — what a default-FILTERED walk
        // over the 25-caller fixture would have counted — is below the threshold and fires nothing. So if
        // detect_smells were ever narrowed, the case above turns red rather than merely changing a number.
        GraphSnapshot graph = subjectWithLabelledCallers(15, 0);

        DetectSmellsResult result = smells.detectSmells(graph, "CURRENT",
                new DetectSmellsRequest(null, Set.of("coverage.untested-impact"), 50, null, null));

        assertThat(result.findings()).isEmpty();
    }

    // ---- assemble_review_context -----------------------------------------------------------------

    @Test
    @DisplayName("assemble_review_context lists EVERY reverse dependent, including may and method-ref ones")
    void reviewContextImpactIsUnfiltered() {
        GraphSnapshot graph = subjectWithLabelledCallers(6, 3);

        TargetReview review = assembler.assemble(graph, "java.method:target",
                ReviewContextAssembler.CODE_REVIEWER_INCLUDES, ReviewControls.defaults(),
                new ReviewContextAssembler.TruncationSink());

        List<String> impacted = review.impact().reverseImpact().stream().map(ImpactRef::artifactId).toList();
        assertThat(impacted)
                .as("all six callers, labelled or not — assemble_review_context is not a flagship calls walk")
                .hasSize(6)
                .contains("java.method:caller0", "java.method:caller1", "java.method:caller2");
    }

    @Test
    @DisplayName("the review fixture really is discriminating: the labelled callers are the majority-halving ones")
    void theReviewFixtureIsDiscriminating() {
        // Same fixture, walked through the FLAGSHIP seam with a default policy. Three of the six drop.
        // Without this cell, "all six appear" would be satisfiable by a policy that never filters anything.
        GraphSnapshot graph = subjectWithLabelledCallers(6, 3);

        List<String> filtered = new GraphTraversalService()
                .findImpacted(graph, "java.method:target", ReviewControls.defaults().neighborhoodHops(),
                        null, new io.effective.retrieval.graph.snapshot.CallsFacetPolicy(false, false))
                .hops().stream().map(io.effective.retrieval.core.api.model.ImpactHop::artifactId).toList();

        assertThat(filtered)
                .as("the flagship default really would have halved this set")
                .hasSize(3)
                .doesNotContain("java.method:caller0", "java.method:caller1", "java.method:caller2");
    }

    // ---- fixture ---------------------------------------------------------------------------------

    /**
     * A subject with {@code callerCount} distinct direct callers, of which the first {@code labelledCount}
     * carry facet labels the two flagship defaults DROP (alternating {@code may} and {@code method-ref}, so
     * neither axis alone accounts for the difference). Deliberately no {@code tests} edge, so the
     * untested-impact detector's coverage gate is open.
     */
    private static GraphSnapshot subjectWithLabelledCallers(int callerCount, int labelledCount) {
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        artifacts.add(method("java.method:target", "target"));
        for (int i = 0; i < callerCount; i++) {
            String id = "java.method:caller" + i;
            artifacts.add(method(id, "caller" + i));
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("callKind", "method");
            if (i < labelledCount) {
                fields.put("invocationForm", i % 2 == 0 ? "method-ref" : "direct");
                fields.put("targetResolution", i % 2 == 0 ? "must" : "may");
            } else {
                fields.put("invocationForm", "direct");
                fields.put("targetResolution", "must");
            }
            links.add(link(id, "java.method:target", "calls", fields));
        }
        return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
    }

    private static Artifact method(String id, String name) {
        Evidence ev = new Evidence("test", name + ".java", 12, 14, "method", "fixture", Confidence.EXACT);
        return new Artifact(id, "java.method", "root", name, "com.example." + name, name, name,
                name + ".java:12", Map.of(), "test", GEN, List.of(ev));
    }

    private static Link link(String from, String to, String type, Map<String, Object> fields) {
        Evidence ev = new Evidence("test", "L.java", 1, 1, type, "fixture", Confidence.EXACT);
        return new Link(from + "|" + type + "|" + to, from, to, type, Confidence.EXACT, "fixture",
                Map.copyOf(fields), "test", GEN, List.of(ev));
    }
}
