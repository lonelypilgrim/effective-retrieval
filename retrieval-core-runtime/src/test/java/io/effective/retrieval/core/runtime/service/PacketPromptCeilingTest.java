package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.PacketPromptBounds;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 395 (ROADMAP #297) — contract C1, C4 and C12: WHEN the packet path refuses, and what it
 * declines to do when it does.
 *
 * <p>The wire shape of the refusal is {@code PacketPromptRefusalWireTest}'s subject; this class is
 * about the boundary itself — where it sits, what unit it counts in, and what it stops.
 */
class PacketPromptCeilingTest {

    @TempDir
    Path projectRoot;

    private static final String CODE = "related.prompt_ceiling_exceeded";

    // =============================================================================== C1 — the boundary

    @Test
    void exactlyAtTheCeilingIsServedAndOneMoreIsRefused() {
        RetrievalService svc = PacketPromptFixtures.wiredService(
                projectRoot, PacketPromptFixtures.corpus());

        RelatedContextResponse at = assemble(svc, PacketPromptBounds.CEILING);
        RelatedContextResponse over = assemble(svc, PacketPromptBounds.CEILING + 1);

        assertThat(codes(at))
                .as("a prompt of exactly the ceiling is served; the comparison is strictly greater")
                .doesNotContain(CODE);
        assertThat(at.rankedResources()).isNotEmpty();
        assertThat(codes(over)).contains(CODE);
        assertThat(over.rankedResources()).isEmpty();
    }

    @Test
    void theUnitIsCodePointsNotCharUnits() {
        // CEILING code points of U+1D400 occupy 2 x CEILING char units. A ceiling that compared
        // String.length() would refuse this, and it would refuse it for a caller who sent exactly the
        // number of characters the tool's own schema permits.
        String astral = PacketPromptFixtures.astralPrompt(PacketPromptBounds.CEILING);
        assertThat(astral.length()).isEqualTo(2 * PacketPromptBounds.CEILING);
        assertThat(astral.codePointCount(0, astral.length())).isEqualTo(PacketPromptBounds.CEILING);

        RetrievalService svc = PacketPromptFixtures.wiredService(
                projectRoot, PacketPromptFixtures.corpus());
        RelatedContextResponse r = svc.assembleRelatedContext(
                RelatedContextRequest.builder(astral).build());

        assertThat(codes(r))
                .as("%d code points in %d char units is AT the ceiling, not over it",
                        PacketPromptBounds.CEILING, astral.length())
                .doesNotContain(CODE);
    }

    @Test
    void oneAstralCodePointOverTheCeilingIsRefused() {
        // The other side of the same boundary, so the test above cannot pass merely because astral
        // prompts are never refused at all.
        RetrievalService svc = PacketPromptFixtures.wiredService(
                projectRoot, PacketPromptFixtures.corpus());
        RelatedContextResponse r = svc.assembleRelatedContext(RelatedContextRequest
                .builder(PacketPromptFixtures.astralPrompt(PacketPromptBounds.CEILING + 1)).build());
        assertThat(codes(r)).contains(CODE);
    }

    // ============================================================ C4 — what a refusal declines to do

    @Test
    void anOverCeilingPromptLoadsNoSnapshotAndRunsNoSearchOnAnIndexedService() {
        // The load-bearing arm of C4. "An unbound service still refuses" would ALSO pass with the
        // check placed after the snapshot load, so it proves only that the refusal does not REQUIRE an
        // index. This one is on a fully indexed service with a real snapshot on disk, and it counts.
        AtomicInteger loads = new AtomicInteger();
        AtomicInteger searches = new AtomicInteger();
        RetrievalService svc = PacketPromptFixtures.wiredService(projectRoot,
                PacketPromptFixtures.corpus(), countingSearch(searches), countingStore(loads));

        assemble(svc, PacketPromptBounds.CEILING + 1);

        assertThat(loads).as("no graph snapshot is loaded for a refused prompt").hasValue(0);
        assertThat(searches).as("no candidate search is run for a refused prompt").hasValue(0);

        // And the counters are wired: the same service, one code point lower, moves both. Without this
        // half the assertions above would pass on a service whose collaborators were never called.
        RelatedContextResponse served = assemble(svc, PacketPromptBounds.CEILING);
        assertThat(served.rankedResources()).isNotEmpty();
        assertThat(loads).as("the snapshot IS loaded for a served prompt").hasValueGreaterThan(0);
        assertThat(searches).as("a search IS run for a served prompt").hasValueGreaterThan(0);
    }

    @Test
    void aResolvableSeedDoesNotBypassTheCeiling() {
        // RelatedContextAssembler:205 skips the seed port entirely when seeds are supplied, which is
        // why ROADMAP #297's proposed site (RetrievalService.seedSearch) cannot hold this boundary:
        // measured at HEAD, this exact call returned a 212,233-byte packet with the port never called.
        AtomicInteger searches = new AtomicInteger();
        RetrievalService svc = PacketPromptFixtures.wiredService(projectRoot,
                PacketPromptFixtures.corpus(), countingSearch(searches), new GraphSnapshotStore());

        RelatedContextResponse r = svc.assembleRelatedContext(
                RelatedContextRequest.builder(PacketPromptFixtures.prompt(208_007))
                        .seedArtifactIds(List.of(PacketPromptGoldens.SEED_ID)).build());

        assertThat(codes(r)).contains(CODE);
        assertThat(r.rankedResources()).isEmpty();
        assertThat(searches).hasValue(0);
    }

    @Test
    void anOverCeilingPromptOnAnUnboundServiceIsStillRefused() {
        RelatedContextResponse r = PacketPromptFixtures.unwiredService(projectRoot)
                .assembleRelatedContext(RelatedContextRequest
                        .builder(PacketPromptFixtures.prompt(PacketPromptBounds.CEILING + 1)).build());

        assertThat(codes(r))
                .as("the refusal is decided from the prompt alone and does not depend on index state")
                .contains(CODE);
    }

    // ======================================================= C12 — a blank prompt is never a refusal

    @Test
    void aWhitespaceOnlyPromptOverTheCeilingIsStillTheRequiredPromptError() {
        // Deliberately DIFFERENT from the ranked-search path, where feature 392 refuses this same input
        // at the ceiling: there the ceiling is the first statement and nothing validates the query
        // above it, while here the request record rejects a blank prompt before a packet can exist.
        String blank = " ".repeat(PacketPromptBounds.CEILING + 1);
        assertThatThrownBy(() -> RelatedContextRequest.builder(blank).build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("prompt is required");
    }

    // ---------------------------------------------------------------------------------- helpers

    private RelatedContextResponse assemble(RetrievalService svc, int codePoints) {
        return svc.assembleRelatedContext(
                RelatedContextRequest.builder(PacketPromptFixtures.prompt(codePoints)).build());
    }

    /**
     * The diagnostic codes as they appear ON THE WIRE — parsed back out of the serialized packet,
     * never read off the record (TQ-001). What a caller sees is what Rule 1 and Jackson leave behind,
     * and a record assertion cannot see a key that was dropped or a value that was renamed.
     */
    static List<String> codes(RelatedContextResponse r) {
        try {
            com.fasterxml.jackson.databind.JsonNode root =
                    ResponseJson.mapper().readTree(ResponseJson.toJson(r));
            List<String> out = new java.util.ArrayList<>();
            for (com.fasterxml.jackson.databind.JsonNode note : root.path("diagnostics")) {
                if (note.hasNonNull("code")) {
                    out.add(note.get("code").asText());
                }
            }
            return out;
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static GraphSnapshotStore countingStore(AtomicInteger loads) {
        return new GraphSnapshotStore() {
            @Override
            public GraphSnapshot load(Path file) {
                loads.incrementAndGet();
                return super.load(file);
            }
        };
    }

    private static LuceneArtifactSearch countingSearch(AtomicInteger searches) {
        return new LuceneArtifactSearch() {
            @Override
            public synchronized BoundedCandidates searchCandidatesWithBounds(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                searches.incrementAndGet();
                return super.searchCandidatesWithBounds(query, kindFilter, moduleFilter, controls);
            }
        };
    }
}
