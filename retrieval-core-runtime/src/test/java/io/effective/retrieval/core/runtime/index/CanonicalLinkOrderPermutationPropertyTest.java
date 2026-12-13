package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 462 (ROADMAP #68, FR-004): the property that makes the snapshot deterministic. For any
 * permutation of a link union, sorting with {@link CanonicalLinkOrder} and folding through the real
 * snapshot builder ({@link GraphSnapshotStore#build}) (pairwise {@link Link#merge}) gives the same merged links,
 * evidence compared in order. {@code Link.merge} itself is not commutative; the guarantee is the
 * order's totality. The population deliberately holds six-key ties that differ in only one of
 * confidence, generationId, fields or evidence, plus exact duplicates.
 */
class CanonicalLinkOrderPermutationPropertyTest {

    private static final int PERMUTATIONS = 200;

    static List<Link> tieRichPopulation(Random random) {
        List<Link> links = new ArrayList<>();
        List<Confidence> confidences = List.of(Confidence.EXACT, Confidence.INFERRED);
        List<String> generations = List.of("generation-a", "generation-b");
        List<Map<String, Object>> fieldsChoices = List.of(
                Map.of(),
                Map.of("resolutionReason", "fallback", "candidateIds", List.of("m1", "m2")),
                Map.of("resolutionReason", "fallback", "candidateIds", List.of("m2", "m1")),
                Map.of("count", 1),
                Map.of("count", 1L),
                Map.of("nested", Map.of("a", 1, "b", List.of("x"))),
                Map.of("tags", Set.of("p", "q", "r")),
                Map.of("tags", new java.util.LinkedHashSet<>(List.of("r", "q", "p"))),
                Map.of("nested", java.util.Arrays.asList("x", null)));
        for (String source : List.of("config.property:a", "config.property:b")) {
            for (int i = 0; i < 14; i++) {
                String path = "messages" + random.nextInt(3) + ".properties";
                Integer line = random.nextBoolean() ? null : 1 + random.nextInt(2);
                List<Evidence> evidence = new ArrayList<>();
                evidence.add(new Evidence("properties", path, line, line, "k", "declared",
                        confidences.get(random.nextInt(2)),
                        random.nextBoolean() ? null : EvidencePrecision.EXACT_LINE));
                if (random.nextInt(4) == 0) {
                    evidence.add(new Evidence("properties", "extra.properties", 3, 3, null, "declared",
                            Confidence.EXACT, EvidencePrecision.EXACT_LINE));
                }
                Link link = new Link(source + ":configures:java.class:T", source, "java.class:T", "configures",
                        confidences.get(random.nextInt(2)), "Property key segment matches consumer name",
                        fieldsChoices.get(random.nextInt(fieldsChoices.size())), "properties",
                        generations.get(random.nextInt(2)), evidence);
                links.add(link);
                if (random.nextInt(3) == 0) {
                    links.add(link);
                }
            }
        }
        links.add(new Link("solo", "java.class:S", "java.class:T", "calls", Confidence.EXACT, "solo", Map.of(),
                "java-source", "generation-a", List.of(new Evidence("java-source", "S.java", 1, 1, "s", "call",
                        Confidence.EXACT))));
        return links;
    }

    private static List<Link> merged(List<Link> union) {
        return fold(CanonicalLinkOrder.sort(union));
    }

    /** The real snapshot builder's pairwise merge fold, reached through the public store API. */
    private static List<Link> fold(List<Link> ordered) {
        List<Artifact> endpoints = ordered.stream()
                .flatMap(l -> java.util.stream.Stream.of(l.sourceId(), l.targetId())).distinct()
                .map(id -> new Artifact(id, id.substring(0, id.indexOf(':')), "root", id, id, id, id, "src/X.java", Map.of(),
                        "java-source", "g", List.of(new Evidence("java-source", "src/X.java", 1, 1, "x",
                                "declared", Confidence.EXACT))))
                .toList();
        List<Link> out = new ArrayList<>();
        new GraphSnapshotStore().build("g", "g", endpoints, ordered).linksUnboundedScan().forEach(out::add);
        return out;
    }

    @Test
    void everyPermutationMergesToTheSameLinksWithEvidenceInOrder() {
        Random random = new Random(462L);
        List<Link> population = tieRichPopulation(random);
        assertThat(population.stream().map(Link::confidence).distinct()).hasSize(2);
        assertThat(population.stream().map(Link::generationId).distinct()).hasSize(2);
        assertThat(population.stream().map(Link::fields).distinct().count()).isGreaterThan(3);
        assertThat(population.stream().distinct().count()).as("exact duplicates present").isLessThan(population.size());

        List<Link> reference = merged(population);
        assertThat(reference).hasSize(3);
        assertThat(reference).anySatisfy(l -> assertThat(l.evidence()).hasSizeGreaterThan(10));
        for (int i = 0; i < PERMUTATIONS; i++) {
            List<Link> shuffled = new ArrayList<>(population);
            Collections.shuffle(shuffled, random);
            assertThat(merged(shuffled)).as("permutation %d", i).isEqualTo(reference);
        }
        List<Link> reversed = new ArrayList<>(CanonicalLinkOrder.sort(population));
        Collections.reverse(reversed);
        assertThat(merged(reversed)).as("reverse canonical order").isEqualTo(reference);
    }

    @Test
    void theSixKeyOrderAloneIsNotEnoughForThisPopulation() {
        // The witness that the property above is not vacuous: with only the pre-462 six-key order, two
        // arrival orders of the same union merge to different survivors on this population.
        java.util.Comparator<Link> sixKey = java.util.Comparator.comparing(Link::sourceId).thenComparing(Link::type)
                .thenComparing(Link::targetId).thenComparing(Link::id).thenComparing(Link::producer)
                .thenComparing(Link::reason);
        List<Link> population = tieRichPopulation(new Random(462L));
        List<Link> forward = new ArrayList<>(population);
        forward.sort(sixKey);
        List<Link> backward = new ArrayList<>(population);
        Collections.reverse(backward);
        backward.sort(sixKey);
        assertThat(fold(forward)).isNotEqualTo(fold(backward));
    }
}
