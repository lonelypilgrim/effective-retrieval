package io.effective.retrieval.graph.snapshot;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Feature 411 (TQ-006, spec FR-004): the roll-up is defined by per-element walks.
 *
 * <p>The oracle walks each origin-set element on its own, with an unshared budget, over a COPY of the
 * snapshot from which every link whose source is an origin-set element has been removed. That is
 * FR-003 by a different mechanism from the walk's own skip. Its only other roll-up knob is FR-005's
 * definition (no upward expansion in the polymorphic union). It drops origin-set ids afterwards and
 * merges by smallest distance, ties to the first element in order.
 *
 * <p>A second oracle walks the UNFILTERED snapshot and must reach the same dependent ids: FR-003 loses
 * no dependent. Distances, link types and confidences may differ there, because the polymorphic
 * union's roles depend on the paths it sees (research D8).
 */
class ImpactMemberRollupOracleTest {
    private static final String T = "java.class:g.T";
    private static final int ROOMY = 100_000;
    private static final List<Set<String>> SCOPES = List.of(Set.of(), Set.of("calls"),
            Set.of("calls", "overrides"), Set.of("extends", "reads", "declares"));
    private final GraphTraversalService traversal = new GraphTraversalService();

    static Stream<Arguments> fixtures() {
        return IntStream.range(0, 240).mapToObj(seed -> Arguments.of(seed, 1 + seed % 4, SCOPES.get(seed / 4 % 4)));
    }

    @ParameterizedTest(name = "seed {0} depth {1} scope {2}")
    @MethodSource("fixtures")
    void rolledUpHopsEqualTheMergeOfPerElementWalks(int seed, int depth, Set<String> scope) {
        Fixture fixture = generate(seed);
        CallsFacetPolicy policy = new CallsFacetPolicy(seed % 3 == 0, false);

        ImpactTraversalResult actual = traversal.findImpactedRolledUp(fixture.graph(), T, fixture.members(), depth,
                ROOMY, scope, false, policy);

        assertThat(actual.budgetExhausted()).isFalse();
        assertThat(actual.hops()).containsExactlyElementsOf(oracle(fixture, depth, scope, policy, true));
        assertThat(actual.hops()).extracting(ImpactHop::artifactId).containsExactlyInAnyOrderElementsOf(
                oracle(fixture, depth, scope, policy, false).stream().map(ImpactHop::artifactId).toList());
    }

    /**
     * The family is not vacuous: these are the fixtures in which each mechanism the oracle checks
     * actually decides something. Exact counts, because the seeds are fixed.
     */
    @org.junit.jupiter.api.Test
    void theFixtureFamilyExercisesEveryMergeMechanism() {
        int memberAttributed = 0;
        int reachedByTwoElements = 0;
        int walkCrossesTheOriginSet = 0;
        int upwardSuperPresent = 0;
        for (Arguments arguments : fixtures().toList()) {
            Object[] values = arguments.get();
            int seed = (int) values[0];
            int depth = (int) values[1];
            @SuppressWarnings("unchecked")
            Set<String> scope = (Set<String>) values[2];
            Fixture fixture = generate(seed);
            CallsFacetPolicy policy = new CallsFacetPolicy(seed % 3 == 0, false);
            Set<String> originSet = new TreeSet<>(fixture.members());
            originSet.add(T);
            List<ImpactHop> merged = oracle(fixture, depth, scope, policy, true);
            if (merged.stream().anyMatch(hop -> hop.viaMember() != null)) {
                memberAttributed++;
            }
            Map<String, Integer> reach = new HashMap<>();
            boolean crosses = false;
            List<String> elements = new ArrayList<>(originSet);
            for (String element : elements) {
                for (ImpactHop hop : plainWalk(fixture.graph(), element, depth, scope, policy)) {
                    reach.merge(hop.artifactId(), 1, Integer::sum);
                    crosses |= originSet.contains(hop.artifactId());
                }
            }
            if (reach.entrySet().stream().anyMatch(e -> e.getValue() > 1 && !originSet.contains(e.getKey()))) {
                reachedByTwoElements++;
            }
            if (crosses && !fixture.members().isEmpty()) {
                walkCrossesTheOriginSet++;
            }
            if (fixture.members().stream().anyMatch(m -> traversal.findImpactedPolymorphic(fixture.graph(), m,
                    depth, ROOMY, scope, false, policy).hops().stream()
                    .anyMatch(hop -> hop.artifactId().startsWith("java.method:g.Sup#")
                            || hop.artifactId().startsWith("java.method:g.Top#")))) {
                upwardSuperPresent++;
            }
        }
        assertThat(List.of(memberAttributed, reachedByTwoElements, walkCrossesTheOriginSet, upwardSuperPresent))
                .containsExactly(119, 91, 126, 83);
    }

    private List<ImpactHop> oracle(Fixture fixture, int depth, Set<String> scope, CallsFacetPolicy policy,
            boolean filtered) {
        Set<String> originSet = new TreeSet<>(fixture.members());
        originSet.add(T);
        GraphSnapshot graph = filtered ? withoutLinksFrom(fixture, originSet) : fixture.graph();
        List<String> elements = new ArrayList<>();
        elements.add(T);
        elements.addAll(new TreeSet<>(fixture.members()));
        Map<String, ImpactHop> merged = new HashMap<>();
        for (String element : elements) {
            String via = element.equals(T) ? null : element;
            for (ImpactHop hop : plainWalk(graph, element, depth, scope, policy)) {
                ImpactHop kept = merged.get(hop.artifactId());
                if (!originSet.contains(hop.artifactId()) && (kept == null || hop.hopDistance() < kept.hopDistance())) {
                    merged.put(hop.artifactId(), new ImpactHop(hop.artifactId(), "", "", hop.hopDistance(),
                            hop.linkType(), null, hop.confidence(), via));
                }
            }
        }
        return merged.values().stream()
                .sorted(java.util.Comparator.comparingInt(ImpactHop::hopDistance).thenComparing(ImpactHop::artifactId))
                .toList();
    }

    /** One element's walk as single-origin impact computes it, with FR-005's no-upward union only. */
    private List<ImpactHop> plainWalk(GraphSnapshot graph, String element, int depth, Set<String> scope,
            CallsFacetPolicy policy) {
        PolymorphicCallerUnion.UnionResult union = new PolymorphicCallerUnion().compute(graph, element,
                PolymorphicCallerUnion.Mode.IMPACT, depth, new GraphNodeBudget(ROOMY), scope, policy, false,
                Set.of());
        Set<String> seen = new LinkedHashSet<>();
        List<ImpactHop> hops = new ArrayList<>();
        for (PolymorphicCallerUnion.Member member : union.members()) {
            if (seen.add(member.artifactId())) {
                hops.add(new ImpactHop(member.artifactId(), "", "", Math.max(1, member.depth()), member.via(), null,
                        member.confidence()));
            }
        }
        for (ImpactHop hop : traversal.findImpacted(graph, element, depth, scope, policy).hops()) {
            if (seen.add(hop.artifactId())) {
                hops.add(hop);
            }
        }
        return hops;
    }

    private static GraphSnapshot withoutLinksFrom(Fixture fixture, Set<String> originSet) {
        return ImpactMemberRollupTest.snapshot(fixture.links().stream()
                .filter(link -> !originSet.contains(link.sourceId()))
                .toArray(Link[]::new));
    }

    private record Fixture(GraphSnapshot graph, List<Link> links, List<String> members) {
    }

    /**
     * A small type T with 0-4 members, outside callers, supers above the members, overriders below
     * them, subtypes, and intra-type calls. Edge kinds and endpoints are drawn from {@code seed}.
     */
    private static Fixture generate(int seed) {
        Random random = new Random(seed);
        int memberCount = random.nextInt(5);
        List<String> members = new ArrayList<>();
        for (int i = 0; i < memberCount; i++) {
            members.add("java.method:g.T#m" + i + "()");
        }
        List<String> outside = List.of("java.method:g.O#o0()", "java.method:g.O#o1()", "java.method:g.P#p0()",
                "java.method:g.P#p1()", "java.method:g.Q#q0()");
        List<String> supers = List.of("java.method:g.Sup#m0()", "java.method:g.Top#m0()");
        List<String> overriders = List.of("java.method:g.Sub#m0()", "java.method:g.Sub#m1()");
        List<Link> links = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>();
        for (String member : members) {
            add(links, ids, T, member, "declares");
        }
        add(links, ids, "java.class:g.Sub", T, "extends");
        if (random.nextBoolean()) {
            add(links, ids, "java.method:g.R#r()", T, "reads");
        }
        List<String> everyone = new ArrayList<>(outside);
        everyone.addAll(members);
        everyone.addAll(supers);
        everyone.addAll(overriders);
        for (int i = 0; i < 6 + random.nextInt(10); i++) {
            String target = pick(random, everyone);
            String source = pick(random, everyone);
            if (!source.equals(target)) {
                add(links, ids, source, target, "calls");
            }
        }
        for (String member : members) {
            if (random.nextInt(3) == 0) {
                add(links, ids, member, supers.get(0), "overrides");
            }
            if (random.nextInt(3) == 0) {
                add(links, ids, pick(random, overriders), member, "overrides");
            }
        }
        if (random.nextBoolean()) {
            add(links, ids, supers.get(0), supers.get(1), "overrides");
        }
        return new Fixture(ImpactMemberRollupTest.snapshot(links.toArray(Link[]::new)), List.copyOf(links), members);
    }

    private static void add(List<Link> links, Set<String> ids, String source, String target, String type) {
        if (ids.add(source + "|" + type + "|" + target)) {
            links.add(ImpactMemberRollupTest.link(source, target, type));
        }
    }

    private static String pick(Random random, List<String> from) {
        return from.get(random.nextInt(from.size()));
    }
}
