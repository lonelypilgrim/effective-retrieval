package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 396 (ROADMAP #301) — contract C11: the four behaviours that must NOT change.
 *
 * <p>These are characterization controls. They are expected green on both sides of the production
 * change, and `evidence/red-first.md` records that rather than reporting them as a TDD miss.
 */
class PacketChangeSurfaceEdgeCaseTest {

    private static final String CODE = "related.change_surface_omitted";

    @Test
    void maxArtifactsOneKeepsTheRankOneEmbedAndSaysNothingAboutWhatItDidNotReach() {
        PacketChangeSurfaceFixture.CountingFixContextPort port =
                new PacketChangeSurfaceFixture.CountingFixContextPort();
        RelatedContextResponse r = PacketChangeSurfaceFixture
                .assembler(PacketChangeSurfaceFixture.fourMethods(),
                        PacketChangeSurfaceFixture.SEED_METHOD, port)
                .assemble(RelatedContextRequest.builder("safely change savePatient")
                        .intent(RelatedIntent.MODIFY).maxArtifacts(1).maxResponseSize(131072).build());

        assertThat(r.rankedResources()).hasSize(1);
        assertThat(r.rankedResources().get(0).changeSurface()).isNotNull();
        assertThat(port.callCount()).isEqualTo(1);
        assertThat(r.diagnostics().stream().map(DiagnosticNote::code))
                .as("nothing eligible was dropped by THIS rule; maxArtifacts owns its own accounting")
                .doesNotContain(CODE);
    }

    @Test
    void aThrowingPortStillPropagatesExactlyAsItDoesToday() {
        assertThatThrownBy(() -> PacketChangeSurfaceFixture
                .assembler(PacketChangeSurfaceFixture.fourMethods(),
                        PacketChangeSurfaceFixture.SEED_METHOD,
                        PacketChangeSurfaceFixture.throwingPort())
                .assemble(RelatedContextRequest.builder("safely change savePatient")
                        .intent(RelatedIntent.MODIFY).maxResponseSize(131072).build()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("fix-context unavailable");
    }

    @Test
    void aRankOneSurfaceAloneOverTheBudgetIsStillServedByThePackersFloorBranch() {
        // RelatedContextPacker:41 — `n == keepResources && p == 0` returns an OVER-budget packet
        // rather than an empty one. The reference run reaches it 5 times (all over-ceiling prompts,
        // which feature 395 now refuses) and 0 times through a rank-1 surface. Pinned so a future
        // corpus that does reach it cannot do so silently.
        String filler = "x".repeat(40_000);
        RelatedContextAssembler.FixContextPort huge = subjectId -> {
            java.util.Map<String, Object> surface = new java.util.LinkedHashMap<>();
            surface.put("subject", java.util.Map.of("id", subjectId));
            surface.put("filler", filler);
            return surface;
        };
        RelatedContextResponse r = PacketChangeSurfaceFixture
                .assembler(PacketChangeSurfaceFixture.fourMethods(),
                        PacketChangeSurfaceFixture.SEED_METHOD, huge)
                .assemble(RelatedContextRequest.builder("safely change savePatient")
                        .intent(RelatedIntent.MODIFY).maxResponseSize(4096).build());

        assertThat(r.rankedResources()).as("the floor keeps rank 1 rather than serving nothing")
                .hasSize(1);
        assertThat(r.rankedResources().get(0).changeSurface()).isNotNull();
        assertThat(io.effective.retrieval.core.runtime.output.ResponseJson.toJson(r).length())
                .as("and the served packet is over its budget, by construction").isGreaterThan(4096);

        // FR-005 on the packer's floor branch — the case the diff gate found. Before the note was
        // re-stated against the PACKED packet, this fixture served a count of 3 while carrying ONE
        // resource, telling the caller to fetch surfaces for two artifact ids no longer on the wire.
        assertThat(omissionNote(r))
                .as("rank 1 is embedded and nothing else survived, so nothing is omitted")
                .isNull();
    }

    @Test
    void aPackedPacketCountsOnlyTheRESOURCESItStillCarries() {
        // A budget small enough to drop resources but large enough to keep several: the count must
        // follow the packed list, not the assembled one, and every id it counts must be on the wire.
        PacketChangeSurfaceFixture.CountingFixContextPort port =
                new PacketChangeSurfaceFixture.CountingFixContextPort();
        RelatedContextResponse full = PacketChangeSurfaceFixture
                .assembler(PacketChangeSurfaceFixture.fourMethods(),
                        PacketChangeSurfaceFixture.SEED_METHOD, port)
                .assemble(RelatedContextRequest.builder("safely change savePatient")
                        .intent(RelatedIntent.MODIFY).maxResponseSize(131072).build());
        int fullBytes = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(full).length();

        RelatedContextResponse packed = PacketChangeSurfaceFixture
                .assembler(PacketChangeSurfaceFixture.fourMethods(),
                        PacketChangeSurfaceFixture.SEED_METHOD,
                        new PacketChangeSurfaceFixture.CountingFixContextPort())
                .assemble(RelatedContextRequest.builder("safely change savePatient")
                        .intent(RelatedIntent.MODIFY).maxResponseSize(fullBytes / 2).build());

        assertThat(packed.rankedResources().size())
                .as("the packer must actually have dropped something, or this proves nothing")
                .isLessThan(full.rankedResources().size());

        long stillOmitted = packed.rankedResources().stream()
                .filter(res -> res.changeSurface() == null)
                .filter(res -> res.kind().startsWith("java.method"))
                .count();
        DiagnosticNote note = omissionNote(packed);
        if (stillOmitted == 0) {
            assertThat(note).isNull();
        } else {
            assertThat(note).isNotNull();
            assertThat(note.omittedSurfaces()).isNotNull();
            assertThat(note.omittedSurfaces())
                    .as("FR-005: the count is what the SERVED packet still carries")
                    .isEqualTo((int) stillOmitted);
        }
    }

    @Test
    void theFinalChangeSurfaceNoteIsMeasuredInThePacketBudget() {
        var assembler = PacketChangeSurfaceFixture
                .assembler(PacketChangeSurfaceFixture.fourMethods(),
                        PacketChangeSurfaceFixture.SEED_METHOD,
                        new PacketChangeSurfaceFixture.CountingFixContextPort());
        var request = RelatedContextRequest.builder("safely change savePatient " + "é".repeat(1800))
                .intent(RelatedIntent.MODIFY).followUpHintLimit(0).maxRelationshipPaths(0);
        var full = assembler.assemble(request.maxResponseSize(131072).build());
        assertThat(omissionNote(full).omittedSurfaces()).isEqualTo(3);

        int withNote = ResponseJson.toJson(full).getBytes(StandardCharsets.UTF_8).length;
        int noteBytes = ResponseJson.toJson(omissionNote(full)).getBytes(StandardCharsets.UTF_8).length;
        int limit = withNote - noteBytes / 2;
        var bounded = request.maxResponseSize(limit).build();
        assertThat(bounded.maxResponseSize()).isEqualTo(limit);

        var packed = assembler.assemble(bounded);
        assertThat(ResponseJson.toJson(packed).getBytes(StandardCharsets.UTF_8)).hasSizeLessThanOrEqualTo(limit);
        assertThat(packed.completeness()).containsEntry("state", "truncated");
        assertThat(packed.rankedResources().size()).isBetween(2, full.rankedResources().size() - 1);
        int servedWithoutSurface = (int) packed.rankedResources().stream()
                .filter(row -> "java.method".equals(row.kind()) && row.changeSurface() == null).count();
        assertThat(omissionNote(packed)).isNotNull();
        assertThat(omissionNote(packed).omittedSurfaces()).isEqualTo(servedWithoutSurface).isLessThan(3);
    }

    private static DiagnosticNote omissionNote(RelatedContextResponse r) {
        return r.diagnostics().stream().filter(n -> CODE.equals(n.code())).findFirst().orElse(null);
    }

    @Test
    void aModifyRequestWithZeroRankedResourcesEmbedsNothingSaysNothingAndCallsNothing() {
        PacketChangeSurfaceFixture.CountingFixContextPort port =
                new PacketChangeSurfaceFixture.CountingFixContextPort();
        GraphSnapshot empty = PacketChangeSurfaceFixture.noMethods();
        RelatedContextAssembler.SearchPort noHits =
                (query, max, kinds) -> RelatedContextAssembler.SeedSearchHits.passThrough(List.<RankedResult>of());
        RelatedContextResponse r = new RelatedContextAssembler(noHits, empty, port,
                new RelatedExpansionPolicy(), PacketChangeSurfaceFixture.GEN,
                "index:gen:gen", "FRESH")
                .assemble(RelatedContextRequest.builder("safely change nothing at all")
                        .intent(RelatedIntent.MODIFY).build());

        assertThat(r.rankedResources()).isEmpty();
        assertThat(port.callCount()).isZero();
        assertThat(r.diagnostics().stream().map(DiagnosticNote::code)).doesNotContain(CODE);
    }
}
