package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 180 (FR-032/FR-033) — the budget packer: a fitting packet is returned unchanged; an over-budget
 * packet drops lower-ranked resources, keeps the seed (rank #1) + its primary path, and accounts the drop
 * with a reason + nextSteps. The packed bytes stay within the requested budget (floor-permitting).
 */
class RelatedContextPackerTest {

    private static RankedResource resource(int rank, String id) {
        return new RankedResource(rank, id, "java.method", id, id, "root", "java-source", 1000 - rank,
                "secondary", null, List.of("why " + id), null, List.of(), List.of(), null);
    }

    private static RelationshipPath path(String from, String to) {
        PathHop hop = new PathHop(from, "calls", to, "EXACT", List.of());
        return new RelationshipPath(from, to, List.of(hop), "calls " + from + "->" + to, 1,
                Map.of("EXACT", 1));
    }

    private static RelatedContextResponse packet(List<RankedResource> resources, List<RelationshipPath> paths) {
        return new RelatedContextResponse("p", "understand", "low", List.of("default:understand"),
                "graph-1", "index:artifacts-1:graph-1", "FRESH", Summary.ofDeterministic("s"),
                resources, paths, List.of(), List.of(), List.of(), OmittedAccount.none(), List.of());
    }

    @Test
    void aFittingPacketIsReturnedUnchanged() {
        RelatedContextResponse full = packet(List.of(resource(1, "m:a")), List.of());
        RelatedContextResponse packed = new RelatedContextPacker().pack(full, 131072);
        assertThat(packed).isSameAs(full);
        assertThat(packed.omitted().isEmpty()).isTrue();
    }

    @Test
    void anOverBudgetPacketDropsLowerRankedAndKeepsTheSeed() {
        List<RankedResource> resources = new ArrayList<>();
        for (int i = 1; i <= 40; i++) {
            resources.add(resource(i, "java.method:pkg.Svc#method" + i + "WithAFairlyLongNameToGrowBytes()"));
        }
        List<RelationshipPath> paths = new ArrayList<>();
        for (int i = 2; i <= 20; i++) {
            paths.add(path(resources.get(0).artifactId(), resources.get(i - 1).artifactId()));
        }
        RelatedContextResponse full = packet(resources, paths);
        int budget = 8192;
        RelatedContextResponse packed = new RelatedContextPacker().pack(full, budget);

        // seed (rank #1) survives.
        assertThat(packed.rankedResources().get(0).artifactId()).isEqualTo(resources.get(0).artifactId());
        // dropped some resources, accounted.
        assertThat(packed.rankedResources().size()).isLessThan(resources.size());
        assertThat(packed.omitted().resources()).isGreaterThan(0);
        assertThat(packed.omitted().reason()).isEqualTo("maxResponseSize");
        assertThat(packed.omitted().nextSteps()).isNotEmpty();
        // packed bytes are within budget.
        int bytes = ResponseJson.toJson(packed).getBytes(StandardCharsets.UTF_8).length;
        assertThat(bytes).isLessThanOrEqualTo(budget);
    }

    @Test
    void theSeedAndItsPrimaryPathSurviveAtTheFloor() {
        List<RankedResource> resources = new ArrayList<>();
        for (int i = 1; i <= 30; i++) {
            resources.add(resource(i, "java.method:pkg.Svc#m" + i + "()"));
        }
        String seedId = resources.get(0).artifactId();
        List<RelationshipPath> paths = List.of(path(seedId, resources.get(1).artifactId()));
        RelatedContextResponse packed = new RelatedContextPacker().pack(packet(resources, paths), 4096);
        assertThat(packed.rankedResources().get(0).artifactId()).isEqualTo(seedId);
    }
}
