package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 396 (ROADMAP #301) — contracts C1, C1a, C2, C2a.
 *
 * <p>C1/C2 state an upper bound and C1a/C2a state the floor, because <b>an upper bound alone is a
 * contract a never-embed satisfies</b>: "at most one embed" and "at most one port call" are both true
 * of an implementation that embeds nothing. The plan gate caught that in an earlier draft, and
 * sabotage (a2) is the counterexample.
 *
 * <p>The port is a COUNTING fake (TQ-002): FR-002 is a claim about the work the assembler does, not
 * about how many {@code changeSurface} fields reach the wire. An implementation that assembles every
 * surface and emits only rank 1's satisfies the wire claim and violates this one.
 */
class PacketChangeSurfaceRankOneTest {

    private static RelatedContextResponse modifyPacket(GraphSnapshot snapshot, String seed,
                                                       PacketChangeSurfaceFixture.CountingFixContextPort port) {
        return PacketChangeSurfaceFixture.assembler(snapshot, seed, port)
                .assemble(RelatedContextRequest.builder("safely change savePatient")
                        .intent(RelatedIntent.MODIFY).maxResponseSize(131072).build());
    }

    private static List<RankedResource> withSurface(RelatedContextResponse r) {
        return r.rankedResources().stream().filter(res -> res.changeSurface() != null).toList();
    }

    // ---------------------------------------------------------------- C1 / C1a

    @Test
    void onlyTheTopRankedResourceCarriesAChangeSurface() {
        PacketChangeSurfaceFixture.CountingFixContextPort port =
                new PacketChangeSurfaceFixture.CountingFixContextPort();
        RelatedContextResponse r = modifyPacket(PacketChangeSurfaceFixture.fourMethods(),
                PacketChangeSurfaceFixture.SEED_METHOD, port);

        // The fixture reaches four method resources; the pre-396 assembler embeds on all four.
        assertThat(r.rankedResources()).as("the fixture must actually reach several method resources")
                .hasSizeGreaterThanOrEqualTo(3);
        assertThat(r.rankedResources().stream().skip(1).map(RankedResource::changeSurface))
                .as("no resource below rank 1 carries a change surface")
                .containsOnlyNulls();
    }

    @Test
    void anEligibleTopResourceCarriesExactlyOneChangeSurface() {
        PacketChangeSurfaceFixture.CountingFixContextPort port =
                new PacketChangeSurfaceFixture.CountingFixContextPort();
        RelatedContextResponse r = modifyPacket(PacketChangeSurfaceFixture.fourMethods(),
                PacketChangeSurfaceFixture.SEED_METHOD, port);

        assertThat(withSurface(r)).as("exactly one embed, not merely no more than one").hasSize(1);
        assertThat(withSurface(r).get(0).rank()).isEqualTo(1);
        assertThat(withSurface(r).get(0).artifactId())
                .isEqualTo(PacketChangeSurfaceFixture.SEED_METHOD);
    }

    // ---------------------------------------------------------------- C2 / C2a

    @Test
    void theFixContextPortIsCalledAtMostOnce() {
        PacketChangeSurfaceFixture.CountingFixContextPort port =
                new PacketChangeSurfaceFixture.CountingFixContextPort();
        modifyPacket(PacketChangeSurfaceFixture.fourMethods(),
                PacketChangeSurfaceFixture.SEED_METHOD, port);
        assertThat(port.callCount())
                .as("the port is WORK, not a field: four method resources must not mean four assemblies")
                .isLessThanOrEqualTo(1);
    }

    @Test
    void thePortIsCalledExactlyOnceForTheTopResource() {
        PacketChangeSurfaceFixture.CountingFixContextPort port =
                new PacketChangeSurfaceFixture.CountingFixContextPort();
        modifyPacket(PacketChangeSurfaceFixture.fourMethods(),
                PacketChangeSurfaceFixture.SEED_METHOD, port);
        assertThat(port.callCount()).isEqualTo(1);
        assertThat(port.subjects()).containsExactly(PacketChangeSurfaceFixture.SEED_METHOD);
    }

    @Test
    void anIneligibleTopResourceCausesNoPortCallAtAll() {
        PacketChangeSurfaceFixture.CountingFixContextPort port =
                new PacketChangeSurfaceFixture.CountingFixContextPort();
        RelatedContextResponse r = modifyPacket(
                PacketChangeSurfaceFixture.nonMethodTopWithMethodNeighbours(),
                PacketChangeSurfaceFixture.SEED_CLASS, port);

        assertThat(r.rankedResources().get(0).kind()).isEqualTo("java.class");
        assertThat(r.rankedResources().stream().anyMatch(res -> res.kind().startsWith("java.method")))
                .as("the fixture must reach method neighbours, or this proves nothing").isTrue();
        assertThat(port.callCount()).isZero();
        assertThat(withSurface(r)).isEmpty();
    }

    // ------------------------------------------------------------------- R1

    @Test
    void rankOneIsAlwaysASeedResourceOnASeededRequest() {
        // R1's invariant, asserted on a fixture rather than inherited from the census's 1,044/1,044
        // (which needs gitignored run data and lives in measurement/). `orderingComparator` sorts
        // `isSeed() ? 0 : 1` FIRST, as a structural floor, before score, hop and id.
        PacketChangeSurfaceFixture.CountingFixContextPort port =
                new PacketChangeSurfaceFixture.CountingFixContextPort();
        RelatedContextResponse r = modifyPacket(PacketChangeSurfaceFixture.fourMethods(),
                PacketChangeSurfaceFixture.SEED_METHOD, port);
        assertThat(r.rankedResources().get(0).artifactId())
                .isEqualTo(PacketChangeSurfaceFixture.SEED_METHOD);
        assertThat(r.rankedResources().get(0).whyRelated())
                .as("rank 1 carries the seed marker, so 'rank 1' and 'the seed' name the same resource")
                .contains("Discovered seed matching the prompt.");
    }
}
