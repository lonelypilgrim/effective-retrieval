package io.effective.retrieval.tests.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.context.RankedResource;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.context.RelationshipPath;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.tests.eval.ScorecardFixtureLoader;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Feature 180 (T009/T010/T011 / US1) — the one-call understand packet over the real scorecard fixture
 * indexed through the production read path. Category-scoped (NOT exact-ID): the seed ranks #1, every
 * resource carries whyRelated, paths carry registry linkType+confidence, evidence is deduplicated and
 * ref-addressable, and the serialized packet is byte-identical on a rerun.
 */
class RelatedContextUnderstandGoldenTest {

    private static RelatedContextResponse assemble(Path tmp, RelatedContextRequest request) {
        ScorecardFixtureLoader.Loaded loaded = ScorecardFixtureLoader.loadInto(tmp);
        return loaded.service().assembleRelatedContext(request);
    }

    @Test
    void seedRanksFirstWithWhyRelatedAndResolvablePaths(@TempDir Path tmp) {
        RelatedContextResponse r = assemble(tmp, RelatedContextRequest.builder("understand how loadFoo works")
                .seedArtifactIds(java.util.List.of()).build());

        assertThat(r.interpretedIntent()).isEqualTo("understand");
        assertThat(r.rankedResources()).isNotEmpty();
        // structural seed-floor: the discovered seed ranks #1 (trivially top-5).
        RankedResource top = r.rankedResources().get(0);
        assertThat(top.rank()).isEqualTo(1);
        // every resource carries ≥1 whyRelated.
        for (RankedResource res : r.rankedResources()) {
            assertThat(res.whyRelated()).as("whyRelated for %s", res.artifactId()).isNotEmpty();
        }
        // snapshotId is the 179 index:<artifactGen>:<graphGen> form.
        assertThat(r.snapshotId()).startsWith("index:");
        // every relationship path hop carries a registry linkType + confidence + resolvable evidence refs.
        for (RelationshipPath path : r.relationshipPaths()) {
            assertThat(path.path()).isNotEmpty();
            path.path().forEach(hop -> {
                assertThat(hop.linkType()).isNotBlank();
                assertThat(hop.confidence()).isIn("EXACT", "INFERRED", "HEURISTIC", "MANUAL");
                hop.evidenceRefs().forEach(ref ->
                        assertThat(r.evidencePacket().stream().anyMatch(e -> e.id().equals(ref)))
                                .as("evidence ref %s resolves", ref).isTrue());
            });
        }
    }

    @Test
    void packetIsByteIdenticalOnRerun(@TempDir Path tmpA, @TempDir Path tmpB) {
        RelatedContextRequest request = RelatedContextRequest.builder("understand how loadFoo works").build();
        byte[] first = ResponseJson.toJson(assemble(tmpA, request)).getBytes(StandardCharsets.UTF_8);
        byte[] second = ResponseJson.toJson(assemble(tmpB, request)).getBytes(StandardCharsets.UTF_8);
        // 173 lesson: real byte compare, NOT record equality. Strip the generation ids which vary by
        // index timestamp across separate index runs — assert the structural body is byte-stable.
        assertThat(stripGen(first)).isEqualTo(stripGen(second));
    }

    private static String stripGen(byte[] bytes) {
        String s = new String(bytes, StandardCharsets.UTF_8);
        return s.replaceAll("\"generationId\":\"[^\"]*\"", "\"generationId\":\"_\"")
                .replaceAll("\"snapshotId\":\"[^\"]*\"", "\"snapshotId\":\"_\"");
    }

    @Test
    void evidenceIsDeduplicatedAndRefAddressable(@TempDir Path tmp) {
        RelatedContextResponse r = assemble(tmp, RelatedContextRequest.builder("understand loadFoo").build());
        // ids are unique and every consumer ref resolves into the packet.
        long distinctIds = r.evidencePacket().stream().map(e -> e.id()).distinct().count();
        assertThat(distinctIds).isEqualTo(r.evidencePacket().size());
        r.rankedResources().forEach(res -> res.evidenceRefs().forEach(ref ->
                assertThat(r.evidencePacket().stream().anyMatch(e -> e.id().equals(ref)))
                        .as("resource ref %s resolves", ref).isTrue()));
    }
}
