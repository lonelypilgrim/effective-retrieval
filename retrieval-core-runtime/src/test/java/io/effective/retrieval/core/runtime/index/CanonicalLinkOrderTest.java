package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Feature 462 (ROADMAP #68, FR-001/FR-002): {@link CanonicalLinkOrder} is total over every link-record
 * component, renders fields independently of map and set iteration order, and leaves the order of
 * links whose six leading keys differ unchanged.
 */
class CanonicalLinkOrderTest {

    static Evidence ev(String path, Integer line, String snippet) {
        return new Evidence("properties", path, line, line, snippet, "declared", Confidence.EXACT,
                EvidencePrecision.EXACT_LINE);
    }

    static Link link(String source, Confidence confidence, String generation, Map<String, Object> fields,
            List<Evidence> evidence) {
        return new Link("id:" + source, source, "java.class:T", "configures", confidence, "reason", fields,
                "properties", generation, evidence);
    }

    static Link tie(Confidence confidence, String generation, Map<String, Object> fields, List<Evidence> evidence) {
        return link("config.property:k", confidence, generation, fields, evidence);
    }

    static final List<Evidence> E1 = List.of(ev("a.properties", 1, "k"));

    private static int sign(Link a, Link b) {
        return Integer.signum(CanonicalLinkOrder.ORDER.compare(a, b));
    }

    @Test
    void confidenceBreaksASixKeyTie() {
        Link exact = tie(Confidence.EXACT, "g", Map.of(), E1);
        Link inferred = tie(Confidence.INFERRED, "g", Map.of(), E1);
        assertThat(sign(exact, inferred)).isNotZero().isEqualTo(-sign(inferred, exact));
    }

    @Test
    void contentDecidesBeforeGenerationIdInAMixedGenerationTie() {
        // An incremental union mixes a cached link (prior generation) with a fresh one (new generation).
        // Evidence must decide their order whichever generation id happens to sort first.
        List<Evidence> first = List.of(ev("a.properties", 1, "k"));
        List<Evidence> second = List.of(ev("b.properties", 1, "k"));
        for (String[] gens : new String[][] {{"generation-0", "generation-f"}, {"generation-f", "generation-0"}}) {
            Link cached = tie(Confidence.EXACT, gens[0], Map.of(), first);
            Link fresh = tie(Confidence.EXACT, gens[1], Map.of(), second);
            assertThat(CanonicalLinkOrder.sort(List.of(fresh, cached))).containsExactly(cached, fresh);
            Link cachedFields = tie(Confidence.EXACT, gens[0], Map.of("n", "a"), E1);
            Link freshFields = tie(Confidence.EXACT, gens[1], Map.of("n", "b"), E1);
            assertThat(CanonicalLinkOrder.sort(List.of(freshFields, cachedFields))).containsExactly(cachedFields, freshFields);
        }
    }

    @Test
    void generationIdBreaksASixKeyTie() {
        assertThat(sign(tie(Confidence.EXACT, "g1", Map.of(), E1), tie(Confidence.EXACT, "g2", Map.of(), E1)))
                .isNegative();
    }

    @Test
    void fieldsBreakASixKeyTie() {
        Link a = tie(Confidence.EXACT, "g", Map.of("candidateIds", List.of("x", "y")), E1);
        Link b = tie(Confidence.EXACT, "g", Map.of("candidateIds", List.of("x", "z")), E1);
        assertThat(sign(a, b)).isNegative();
        assertThat(sign(b, a)).isPositive();
    }

    @Test
    void evidenceBreaksASixKeyTieOnEveryComponent() {
        Evidence base = ev("a.properties", 1, "k");
        List<Evidence> variants = List.of(
                new Evidence("propertiez", "a.properties", 1, 1, "k", "declared", Confidence.EXACT, EvidencePrecision.EXACT_LINE),
                new Evidence("properties", "b.properties", 1, 1, "k", "declared", Confidence.EXACT, EvidencePrecision.EXACT_LINE),
                new Evidence("properties", "a.properties", 2, 2, "k", "declared", Confidence.EXACT, EvidencePrecision.EXACT_LINE),
                new Evidence("properties", "a.properties", 1, 3, "k", "declared", Confidence.EXACT, EvidencePrecision.EXACT_LINE),
                new Evidence("properties", "a.properties", 1, 1, "l", "declared", Confidence.EXACT, EvidencePrecision.EXACT_LINE),
                new Evidence("properties", "a.properties", 1, 1, "k", "declares", Confidence.EXACT, EvidencePrecision.EXACT_LINE),
                new Evidence("properties", "a.properties", 1, 1, "k", "declared", Confidence.INFERRED, EvidencePrecision.EXACT_LINE),
                new Evidence("properties", "a.properties", 1, 1, "k", "declared", Confidence.EXACT, EvidencePrecision.PARTIAL_LINE));
        Link b = tie(Confidence.EXACT, "g", Map.of(), List.of(base));
        for (Evidence v : variants) {
            Link other = tie(Confidence.EXACT, "g", Map.of(), List.of(v));
            assertThat(sign(b, other)).as("component differing in %s", v).isNotZero().isEqualTo(-sign(other, b));
        }
    }

    @Test
    void nullEvidenceComponentsAreOrderedNotThrown() {
        Evidence nulls = new Evidence("properties", null, null, null, null, "declared", Confidence.EXACT);
        Link withNulls = tie(Confidence.EXACT, "g", Map.of(), List.of(nulls));
        Link withValues = tie(Confidence.EXACT, "g", Map.of(), E1);
        assertThat(sign(withNulls, withValues)).isNegative();
        assertThat(sign(withValues, withNulls)).isPositive();
        assertThat(sign(withNulls, tie(Confidence.EXACT, "g", Map.of(), List.of(nulls)))).isZero();
    }

    @Test
    void aShorterEvidencePrefixSortsFirst() {
        Link one = tie(Confidence.EXACT, "g", Map.of(), E1);
        Link two = tie(Confidence.EXACT, "g", Map.of(), List.of(E1.get(0), ev("b.properties", 1, "k")));
        assertThat(sign(one, two)).isNegative();
    }

    @Test
    void evidenceOrderInsideALinkIsSignificant() {
        Evidence a = ev("a.properties", 1, "k");
        Evidence b = ev("b.properties", 1, "k");
        assertThat(sign(tie(Confidence.EXACT, "g", Map.of(), List.of(a, b)),
                tie(Confidence.EXACT, "g", Map.of(), List.of(b, a)))).isNotZero();
    }

    @Test
    void canonicalFieldsIgnoreMapIterationOrderAtEveryDepth() {
        Map<String, Object> innerAb = new LinkedHashMap<>();
        innerAb.put("a", 1);
        innerAb.put("b", 2);
        Map<String, Object> innerBa = new LinkedHashMap<>();
        innerBa.put("b", 2);
        innerBa.put("a", 1);
        Map<String, Object> outerAb = new LinkedHashMap<>();
        outerAb.put("x", innerAb);
        outerAb.put("y", "v");
        Map<String, Object> outerBa = new LinkedHashMap<>();
        outerBa.put("y", "v");
        outerBa.put("x", innerBa);
        assertThat(CanonicalLinkOrder.canonical(outerAb)).isEqualTo(CanonicalLinkOrder.canonical(outerBa));
        assertThat(sign(tie(Confidence.EXACT, "g", outerAb, E1), tie(Confidence.EXACT, "g", outerBa, E1))).isZero();
    }

    @Test
    void canonicalFieldsIgnoreSetIterationOrderButNotListOrder() {
        LinkedHashSet<Object> xy = new LinkedHashSet<>(List.of("x", "y"));
        LinkedHashSet<Object> yx = new LinkedHashSet<>(List.of("y", "x"));
        assertThat(CanonicalLinkOrder.canonical(xy)).isEqualTo(CanonicalLinkOrder.canonical(yx));
        assertThat(CanonicalLinkOrder.canonical(List.of("x", "y")))
                .isNotEqualTo(CanonicalLinkOrder.canonical(List.of("y", "x")));
        assertThat(CanonicalLinkOrder.canonical(List.of("x", "y")))
                .isNotEqualTo(CanonicalLinkOrder.canonical(new LinkedHashSet<>(List.of("x", "y"))));
    }

    @Test
    void canonicalFieldsTagEveryValueWithItsType() {
        assertThat(CanonicalLinkOrder.canonical(1)).isNotEqualTo(CanonicalLinkOrder.canonical(1L));
        assertThat(CanonicalLinkOrder.canonical("1")).isNotEqualTo(CanonicalLinkOrder.canonical(1));
        assertThat(CanonicalLinkOrder.canonical(true)).isNotEqualTo(CanonicalLinkOrder.canonical("true"));
        assertThat(CanonicalLinkOrder.canonical(Confidence.EXACT)).isNotEqualTo(CanonicalLinkOrder.canonical("EXACT"));
        assertThat(sign(tie(Confidence.EXACT, "g", Map.of("n", 1), E1), tie(Confidence.EXACT, "g", Map.of("n", 1L), E1)))
                .isNotZero();
    }

    @Test
    void canonicalStringsCannotBeForgedByEmbeddedDelimiters() {
        assertThat(CanonicalLinkOrder.canonical(List.of("a,b")))
                .isNotEqualTo(CanonicalLinkOrder.canonical(List.of("a", "b")));
        // Without the length prefix both render as L[S:a,S:b]: a string can embed the next element's tag.
        assertThat(CanonicalLinkOrder.canonical(List.of("a,S:b")))
                .isNotEqualTo(CanonicalLinkOrder.canonical(List.of("a", "b")));
        assertThat(CanonicalLinkOrder.canonical(Map.of("k", "v,S:k2=S:v2")))
                .isNotEqualTo(CanonicalLinkOrder.canonical(Map.of("k", "v", "k2", "v2")));
        assertThat(CanonicalLinkOrder.canonical(Map.of("a", "b=c")))
                .isNotEqualTo(CanonicalLinkOrder.canonical(Map.of("a=b", "c")));
    }

    @Test
    void canonicalRendersNullsAndArrays() {
        Map<String, Object> withNull = new HashMap<>();
        withNull.put("k", null);
        assertThat(CanonicalLinkOrder.canonical(withNull)).isNotEqualTo(CanonicalLinkOrder.canonical(Map.of("k", "null")));
        assertThat(CanonicalLinkOrder.canonical(java.util.Arrays.asList("v", null)))
                .isEqualTo("L[S1:v,N]")
                .isNotEqualTo(CanonicalLinkOrder.canonical(List.of("v", "null")));
        assertThat(CanonicalLinkOrder.canonical(new int[] {1, 2})).isEqualTo(CanonicalLinkOrder.canonical(new int[] {1, 2}));
        assertThat(CanonicalLinkOrder.canonical(new int[] {1, 2})).isNotEqualTo(CanonicalLinkOrder.canonical(new int[] {2, 1}));
        assertThat(CanonicalLinkOrder.canonical(new String[] {"a"})).isNotEqualTo(CanonicalLinkOrder.canonical(List.of("a")));
    }

    @Test
    void sixLeadingKeysStillDecideBeforeAnyTieBreaker() {
        Link earlySourceButWeak = link("a", Confidence.INFERRED, "z", Map.of("z", "z"), List.of(ev("z", 9, "z")));
        Link lateSourceButStrong = link("b", Confidence.EXACT, "a", Map.of(), E1);
        assertThat(sign(earlySourceButWeak, lateSourceButStrong)).isNegative();
        List<Link> sorted = CanonicalLinkOrder.sort(List.of(lateSourceButStrong, earlySourceButWeak));
        assertThat(sorted).containsExactly(earlySourceButWeak, lateSourceButStrong);
    }

    @Test
    void sortReturnsAFreshListAndLeavesTheInputUntouched() {
        List<Link> input = new ArrayList<>(List.of(tie(Confidence.INFERRED, "g", Map.of(), E1),
                tie(Confidence.EXACT, "g", Map.of(), E1)));
        List<Link> before = List.copyOf(input);
        List<Link> sorted = CanonicalLinkOrder.sort(input);
        assertThat(input).isEqualTo(before);
        assertThat(sorted).isNotSameAs(input).containsExactlyInAnyOrderElementsOf(before);
    }

    @Test
    void compareIsZeroExactlyForEqualRecordsOverAGeneratedSample() {
        List<Link> sample = CanonicalLinkOrderPermutationPropertyTest.tieRichPopulation(new Random(462));
        for (Link a : sample) {
            for (Link b : sample) {
                int ab = sign(a, b);
                assertThat(ab).as("antisymmetry %s / %s", a, b).isEqualTo(-sign(b, a));
                assertThat(ab == 0).as("zero iff equal records: %s / %s", a, b).isEqualTo(a.equals(b));
            }
        }
    }

    @Test
    void compareIsTransitiveOverAGeneratedSample() {
        List<Link> sample = CanonicalLinkOrderPermutationPropertyTest.tieRichPopulation(new Random(4620));
        for (Link a : sample) {
            for (Link b : sample) {
                if (sign(a, b) > 0) {
                    continue;
                }
                for (Link c : sample) {
                    if (sign(b, c) <= 0) {
                        assertThat(sign(a, c)).as("transitivity").isLessThanOrEqualTo(0);
                    }
                }
            }
        }
    }
}
