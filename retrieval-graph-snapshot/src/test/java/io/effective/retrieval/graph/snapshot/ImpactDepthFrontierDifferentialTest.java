package io.effective.retrieval.graph.snapshot;

import static io.effective.retrieval.graph.snapshot.ImpactMemberRollupTest.link;
import static io.effective.retrieval.graph.snapshot.ImpactMemberRollupTest.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Feature 512 (T011, SC-001): the proof of FR-003's definition. Over 500 seeded random graphs, for every
 * {@code maxDepth} k from 1 to 4, {@code depthFrontier} at k is non-empty <b>iff</b> the row-id set at k + 1 has an
 * id the set at k lacks. The budget is unlimited, so the "budget aside" clause holds exactly.
 *
 * <p>The graphs mix every link the walks treat differently: plain links, {@code calls} with and without the
 * {@code may} and method-reference labels, {@code overrides} (so the union's DOWN, UP and caller roles all occur),
 * leaf links, import-only links and {@code lexical.} links. Every posture is drawn at random (scope, includeLexical,
 * includeMay, includeMentions, includeImportOnly), and a third of the cases are a roll-up over 1-3 members. Both
 * outcomes are counted, so the property cannot pass on one side alone. The detector-off walk is compared on every
 * case, so the detector is also shown to change no row.
 */
class ImpactDepthFrontierDifferentialTest {

    private static final int CASES = 500;
    private static final int UNLIMITED = Integer.MAX_VALUE;
    private static final List<String> SCOPE_TYPES = List.of("calls", "overrides", "uses", "references_type");

    private final GraphTraversalService on = new GraphTraversalService();
    private final GraphTraversalService off = new GraphTraversalService(false);

    private static String node(int i) {
        return String.format("java.method:com.acme.N%02d#m()", i);
    }

    @Test
    void theFrontierFiresExactlyWhenOneMoreLevelAddsARow() {
        Random random = new Random(512);
        int fired = 0;
        int quiet = 0;
        int rollUps = 0;
        for (int c = 0; c < CASES; c++) {
            int n = 5 + random.nextInt(10);
            List<Link> links = new ArrayList<>();
            boolean rollUp = random.nextInt(3) == 0;
            List<String> members = new ArrayList<>();
            String origin = node(0);
            if (rollUp) {
                rollUps++;
                int memberCount = 1 + random.nextInt(3);
                for (int m = 1; m <= memberCount; m++) {
                    members.add(node(m));
                    links.add(link(origin, node(m), "declares"));
                }
            }
            for (int s = 0; s < n; s++) {
                for (int t = 0; t < n; t++) {
                    if (s == t || s == 0 && t <= members.size()) {
                        continue;
                    }
                    Link l = randomLink(random, node(s), node(t));
                    if (l != null) {
                        links.add(l);
                    }
                }
            }
            GraphSnapshot graph = snapshot(links.toArray(Link[]::new));
            Set<String> scope = random.nextInt(4) == 0 ? randomScope(random) : Set.of();
            boolean includeLexical = random.nextBoolean();
            boolean includeImportOnly = random.nextBoolean();
            CallsFacetPolicy policy = new CallsFacetPolicy(random.nextBoolean(), random.nextBoolean());

            for (int k = 1; k <= 4; k++) {
                ImpactTraversalResult atK = walk(on, graph, origin, members, k, scope, includeLexical, policy,
                        includeImportOnly);
                ImpactTraversalResult atNext = walk(on, graph, origin, members, k + 1, scope, includeLexical,
                        policy, includeImportOnly);
                GraphTraversalServiceDepthFrontierTest.assertSameWalk(atK, walk(off, graph, origin, members, k,
                        scope, includeLexical, policy, includeImportOnly));

                Set<String> grown = new HashSet<>(ids(atNext));
                grown.removeAll(ids(atK));
                assertThat(atK.depthFrontier().isEmpty())
                        .as("case %d k=%d rollUp=%s scope=%s: frontier %s, new rows at k+1 %s", c, k, rollUp, scope,
                                atK.depthFrontier(), grown)
                        .isEqualTo(grown.isEmpty());
                if (grown.isEmpty()) {
                    quiet++;
                } else {
                    fired++;
                }
            }
        }
        assertThat(fired).as("cases where one more level added a row").isGreaterThanOrEqualTo(300);
        assertThat(quiet).as("cases where it added none").isGreaterThanOrEqualTo(300);
        assertThat(rollUps).isGreaterThanOrEqualTo(100);
    }

    private static Link randomLink(Random random, String source, String target) {
        int roll = random.nextInt(100);
        if (roll < 6) {
            return link(source, target, "calls");
        } else if (roll < 8) {
            return link(source, target, "calls", Map.of("targetResolution", "may"));
        } else if (roll < 9) {
            return link(source, target, "calls", Map.of("invocationForm", "method-ref"));
        } else if (roll < 12) {
            return link(source, target, "overrides");
        } else if (roll < 15) {
            return link(source, target, "uses");
        } else if (roll < 18) {
            return link(source, target, "references_type", Map.of("defaultWalk", "leaf", "sites",
                    List.of("field"), "members", List.of(source + "#f")));
        } else if (roll < 20) {
            return link(source, target, "references_type", Map.of("defaultWalk", "exclude"));
        } else if (roll < 21) {
            return link(source, target, "lexical.mentions");
        }
        return null;
    }

    private static Set<String> randomScope(Random random) {
        Set<String> scope = new HashSet<>();
        for (String type : SCOPE_TYPES) {
            if (random.nextBoolean()) {
                scope.add(type);
            }
        }
        if (scope.isEmpty()) {
            scope.add("calls");
        }
        return scope;
    }

    private static ImpactTraversalResult walk(GraphTraversalService service, GraphSnapshot graph, String origin,
            List<String> members, int maxDepth, Set<String> scope, boolean includeLexical, CallsFacetPolicy policy,
            boolean includeImportOnly) {
        return members.isEmpty()
                ? service.findImpactedPolymorphic(graph, origin, maxDepth, UNLIMITED, scope, includeLexical, policy,
                        includeImportOnly)
                : service.findImpactedRolledUp(graph, origin, members, maxDepth, UNLIMITED, scope, includeLexical,
                        policy, includeImportOnly);
    }

    private static Set<String> ids(ImpactTraversalResult result) {
        return result.hops().stream().map(ImpactHop::artifactId).collect(Collectors.toSet());
    }
}
