package io.effective.retrieval.tests.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.context.RankedResource;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.context.RelatedIntent;
import io.effective.retrieval.core.runtime.fixcontext.ChangePacketWire;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.Intent;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.tests.eval.ScorecardFixtureLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

/**
 * Feature 180 (T020 / SC-005 / FR-043) — for a method+modify seed, the embedded {@code changeSurface}
 * serializes BYTE-IDENTICAL to {@code ChangePacketWire.toWire(packet)} (= {@code AssembleFixContextTool
 * .toPayload(packet)}, the SAME WIRE-LAYER Map the assemble_fix_context tool emits — NOT the raw record) for
 * the same method, at a large/untruncated budget. The packer leaves it intact (does not mutate/trim it).
 */
class ChangeSurfaceIdentityTest {

    @Test
    void embeddedChangeSurfaceEqualsFixContextWireProjection(@TempDir Path tmp) {
        ScorecardFixtureLoader.Loaded loaded = ScorecardFixtureLoader.loadInto(tmp);
        String methodId = loaded.constants().fooLoadFoo();

        // 180 packet at a large/untruncated budget, modify intent, with the method as the seed.
        RelatedContextResponse r = loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder("safely change loadFoo")
                        .intent(RelatedIntent.MODIFY)
                        .seedArtifactIds(java.util.List.of(methodId))
                        .maxResponseSize(131072)
                        .build());

        RankedResource methodResource = r.rankedResources().stream()
                .filter(res -> res.artifactId().equals(methodId)).findFirst().orElseThrow();
        assertThat(methodResource.changeSurface()).as("changeSurface present for method+modify").isNotNull();

        // The independent fix-context WIRE projection for the same method (the SAME projection the tool emits).
        FixContextPacket packet = loaded.service().assembleFixContext(methodId, null, Intent.MODIFY_BEHAVIOR);
        Object expectedWire = ChangePacketWire.toWire(packet);

        byte[] embedded = ResponseJson.toJson(methodResource.changeSurface()).getBytes(StandardCharsets.UTF_8);
        byte[] expected = ResponseJson.toJson(expectedWire).getBytes(StandardCharsets.UTF_8);
        assertThat(embedded).as("structural identity at the wire layer").isEqualTo(expected);
    }

    @Test
    void nonMethodAnchorModifyHasNoChangeSurface(@TempDir Path tmp) {
        ScorecardFixtureLoader.Loaded loaded = ScorecardFixtureLoader.loadInto(tmp);
        String tableId = loaded.constants().invoiceTable();
        RelatedContextResponse r = loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder("change the invoice table")
                        .intent(RelatedIntent.MODIFY)
                        .seedArtifactIds(java.util.List.of(tableId))
                        .build());
        RankedResource tableResource = r.rankedResources().stream()
                .filter(res -> res.artifactId().equals(tableId)).findFirst().orElseThrow();
        assertThat(tableResource.changeSurface()).as("no changeSurface for a non-method anchor").isNull();
    }
}
