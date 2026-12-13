package io.effective.retrieval.core.runtime.claims;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.claims.ClaimPredicate;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.claims.WitnessHop;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feature 496 (T007, TQ-002): re-checks a served witness path from the snapshot ALONE. It never calls
 * {@link ClaimEvaluator}: the subject candidates come from the test, which knows its fixture's ids, and link
 * admissibility is re-derived here from the raw {@code fields} map (the {@code defaultWalk} facet), not through
 * {@code DefaultWalkPolicy}.
 */
final class WitnessPathValidator {

    private static final Pattern DEPTH = Pattern.compile("reached at depth (\\d+) via ");

    private WitnessPathValidator() {
    }

    /** Asserts every FR-001/FR-002 property of {@code result}'s path; returns the path for further assertions. */
    static List<WitnessHop> validate(GraphSnapshot snapshot, ClaimResult result, Set<String> subjectCandidates) {
        assertThat(result.claim().predicate()).isEqualTo(ClaimPredicate.REACHES);
        assertThat(result.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        List<WitnessHop> path = result.witnessPath();
        assertThat(path).as("a confirmed reaches always carries its path").isNotNull();
        String target = result.object().resolvedId();
        if (path.isEmpty()) {
            assertThat(result.reason()).contains("reached at depth 0");
            assertThat(subjectCandidates).as("a self-reach starts at its own target").contains(target);
            return path;
        }
        Matcher depth = DEPTH.matcher(result.reason());
        assertThat(depth.find()).as("reason names the depth: %s", result.reason()).isTrue();
        assertThat(path).as("one hop per reported level").hasSize(Integer.parseInt(depth.group(1)));
        assertThat(subjectCandidates).as("hop 1 starts at a subject candidate").contains(path.getFirst().from());
        assertThat(path.getLast().to()).as("the last hop ends at the confirmed object").isEqualTo(target);
        assertThat(result.witnesses()).containsExactly(target);
        List<String> edgeTypes = result.claim().edgeTypes();
        for (int i = 0; i < path.size(); i++) {
            WitnessHop hop = path.get(i);
            if (i + 1 < path.size()) {
                assertThat(hop.to()).as("hop %d is contiguous with hop %d", i + 1, i + 2).isEqualTo(path.get(i + 1).from());
            }
            Link link = linkOf(snapshot, hop);
            assertThat(link).as("hop %d %s is a link in the snapshot", i + 1, hop).isNotNull();
            if (edgeTypes.isEmpty()) {
                Map<String, Object> fields = link.fields();
                assertThat(fields == null ? null : fields.get("defaultWalk"))
                        .as("hop %d is default-counted", i + 1).isNotEqualTo("exclude");
            } else {
                assertThat(edgeTypes).as("hop %d type is admitted", i + 1).contains(hop.type());
            }
            assertThat(hop.evidence()).as("hop %d carries one evidence object", i + 1).isNotNull();
        }
        // No hop repeats a node: a shortest path never revisits.
        assertThat(path.stream().map(WitnessHop::to).distinct().count()).isEqualTo(path.size());
        return path;
    }

    private static Link linkOf(GraphSnapshot snapshot, WitnessHop hop) {
        for (Link l : snapshot.linksFrom(hop.from())) {
            if (l.targetId().equals(hop.to()) && l.type().equals(hop.type())) {
                return l;
            }
        }
        return null;
    }
}
