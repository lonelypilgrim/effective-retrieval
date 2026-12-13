package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 396 (ROADMAP #301) — contracts C4, C5, C7, C8.
 *
 * <p>C5 is the arithmetic the spec gate caught: the count is {@code eligibleCount − embedded}, and
 * when rank 1 is not a method <b>nothing</b> is embedded, so it is {@code k} and not {@code k − 1}.
 * Nine of the reference run's 44 embedding packets are that shape, so this is not a corner.
 */
class PacketChangeSurfaceDiagnosticTest {

    static final String CODE = "related.change_surface_omitted";

    private static RelatedContextResponse modify(GraphSnapshot snapshot, String seed,
                                                 PacketChangeSurfaceFixture.CountingFixContextPort port) {
        return PacketChangeSurfaceFixture.assembler(snapshot, seed, port)
                .assemble(RelatedContextRequest.builder("safely change savePatient")
                        .intent(RelatedIntent.MODIFY).maxResponseSize(131072).build());
    }

    private static List<DiagnosticNote> notes(RelatedContextResponse r) {
        return r.diagnostics().stream().filter(n -> CODE.equals(n.code())).toList();
    }

    private static long methodResources(RelatedContextResponse r) {
        return r.rankedResources().stream().filter(res -> res.kind().startsWith("java.method")).count();
    }

    // ------------------------------------------------------------------- C4

    @Test
    void theNoteIsPresentExactlyWhenASurfaceWasOmitted() {
        // Present: four eligible resources, one embedded.
        RelatedContextResponse omitting = modify(PacketChangeSurfaceFixture.fourMethods(),
                PacketChangeSurfaceFixture.SEED_METHOD,
                new PacketChangeSurfaceFixture.CountingFixContextPort());
        assertThat(notes(omitting)).as("a packet that omits surfaces says so").hasSize(1);
        assertThat(notes(omitting).get(0).message())
                .as("the count is the machine contract; the tool name is the recovery hint")
                .contains("assemble_fix_context");

        // Absent: exactly one eligible resource, and it is rank 1.
        RelatedContextResponse omittingNothing = modify(PacketChangeSurfaceFixture.loneMethod(),
                PacketChangeSurfaceFixture.SEED_METHOD,
                new PacketChangeSurfaceFixture.CountingFixContextPort());
        assertThat(methodResources(omittingNothing)).isEqualTo(1);
        assertThat(notes(omittingNothing))
                .as("a note that always fires carries no information").isEmpty();
    }

    @Test
    void anUnderstandPacketNeverCarriesTheNote() {
        RelatedContextResponse r = PacketChangeSurfaceFixture
                .assembler(PacketChangeSurfaceFixture.fourMethods(),
                        PacketChangeSurfaceFixture.SEED_METHOD,
                        new PacketChangeSurfaceFixture.CountingFixContextPort())
                .assemble(RelatedContextRequest.builder("understand patient save")
                        .maxResponseSize(131072).build());
        assertThat(methodResources(r)).isGreaterThanOrEqualTo(3);
        assertThat(notes(r)).isEmpty();
    }

    // ------------------------------------------------------------------- C5

    @Test
    void aNonMethodRankOneOmitsEveryEligibleSurfaceNotAllButOne() {
        PacketChangeSurfaceFixture.CountingFixContextPort port =
                new PacketChangeSurfaceFixture.CountingFixContextPort();
        RelatedContextResponse r = modify(
                PacketChangeSurfaceFixture.nonMethodTopWithMethodNeighbours(),
                PacketChangeSurfaceFixture.SEED_CLASS, port);

        long eligible = methodResources(r);
        assertThat(eligible).as("the fixture must reach method neighbours").isGreaterThanOrEqualTo(1);
        assertThat(r.rankedResources().get(0).kind()).isEqualTo("java.class");

        assertThat(notes(r)).hasSize(1);
        assertThat(notes(r).get(0).omittedSurfaces())
                .as("k, not k - 1: nothing was embedded, so every eligible resource was omitted")
                .isEqualTo((int) eligible);
        // TQ-006.2 / TQ-002: the claim about work is made against the counting fake, never inferred
        // from the absence of changeSurface fields on the wire.
        assertThat(port.callCount()).isZero();
    }

    @Test
    void aMethodRankOneOmitsAllButOne() {
        RelatedContextResponse r = modify(PacketChangeSurfaceFixture.fourMethods(),
                PacketChangeSurfaceFixture.SEED_METHOD,
                new PacketChangeSurfaceFixture.CountingFixContextPort());
        long eligible = methodResources(r);
        assertThat(eligible).isGreaterThanOrEqualTo(3);
        assertThat(notes(r).get(0).omittedSurfaces()).isEqualTo((int) eligible - 1);
    }

    // ------------------------------------------------------------------- C7

    @Test
    void everyOmittedSurfaceHasAnAddressableResourceOnTheWire() {
        RelatedContextResponse r = modify(PacketChangeSurfaceFixture.fourMethods(),
                PacketChangeSurfaceFixture.SEED_METHOD,
                new PacketChangeSurfaceFixture.CountingFixContextPort());
        int omitted = notes(r).get(0).omittedSurfaces();
        List<String> addressableMethods = r.rankedResources().stream()
                .filter(res -> res.kind().startsWith("java.method"))
                .filter(res -> res.changeSurface() == null)
                .map(RankedResource::artifactId)
                .toList();
        assertThat(addressableMethods)
                .as("the caller can make every assemble_fix_context call the note names")
                .hasSize(omitted)
                .doesNotContainNull();
    }

    // ------------------------------------------------------------------- C8

    @Test
    void theNoteIsAddedBesideTheDiagnosticsThePacketAlreadyHad() {
        // An unresolvable seed id makes the assembler emit `related.unknown_seed` regardless.
        RelatedContextResponse r = PacketChangeSurfaceFixture
                .assembler(PacketChangeSurfaceFixture.fourMethods(),
                        PacketChangeSurfaceFixture.SEED_METHOD,
                        new PacketChangeSurfaceFixture.CountingFixContextPort())
                .assemble(RelatedContextRequest.builder("safely change savePatient")
                        .intent(RelatedIntent.MODIFY)
                        .seedArtifactIds(List.of(PacketChangeSurfaceFixture.SEED_METHOD,
                                "java.method:com.x.Nope#gone()"))
                        .maxResponseSize(131072).build());

        List<String> codes = r.diagnostics().stream().map(DiagnosticNote::code).toList();
        assertThat(codes).as("asserted by content, never by diagnostics.size() == 1")
                .contains("related.unknown_seed")
                .contains(CODE);
        assertThat(notes(r)).as("exactly one note with THIS code").hasSize(1);
    }
}
