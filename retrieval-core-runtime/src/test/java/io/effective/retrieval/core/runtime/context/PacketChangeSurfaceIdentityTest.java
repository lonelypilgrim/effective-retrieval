package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * Feature 396 (ROADMAP #301) — contracts C9 and C10.
 *
 * <p><b>The oracle is a capture taken on a scratch git worktree at the merge base `a68d7e899`</b>
 * ({@code packet396-pre-change-capture.json}, produced by {@link PacketChangeSurfaceCaptureTest}), not
 * a golden regenerated from this branch. A golden taken after the change is a record of what the
 * change does; FR-006 is a claim about a tree that no longer exists, and that distinction is the whole
 * of SC-004.
 *
 * <p>The population is defined by what a packet CONTAINS ({@code omittedSurfaces == 0}), not by intent.
 * All four arms below reach it by different routes: no eligible resource because the intent is
 * {@code understand}; none because no resource is a method; exactly one and it is rank 1; and
 * {@code maxArtifacts = 1}.
 */
class PacketChangeSurfaceIdentityTest {

    private static final String CODE = "related.change_surface_omitted";

    private static JsonNode capture() {
        try (InputStream in = PacketChangeSurfaceIdentityTest.class.getClassLoader()
                .getResourceAsStream("packet396-pre-change-capture.json")) {
            assertThat(in).as("the merge-base capture must be on the classpath").isNotNull();
            return ResponseJson.mapper().readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (Exception ex) {
            throw new IllegalStateException("could not read the merge-base capture", ex);
        }
    }

    @Test
    void everyPacketThatOmitsNothingIsByteIdentical() {
        JsonNode captured = capture();
        for (String arm : PacketChangeSurfaceFixture.IDENTITY_ARMS) {
            assertThat(captured.has(arm)).as("the capture covers arm " + arm).isTrue();
            PacketChangeSurfaceFixture.CountingFixContextPort port =
                    new PacketChangeSurfaceFixture.CountingFixContextPort();
            String served = ResponseJson.toJson(PacketChangeSurfaceFixture.identityArm(arm, port));

            JsonNode expected = captured.get(arm);
            assertThat(expected.has("json")).as("the capture entry for " + arm + " has bytes").isTrue();
            // Feature 498 (plan D7): the 396 merge-base bytes moved by exactly 498's enumerated delta.
            assertThat(served).as("served bytes for " + arm + " are the merge base's, moved only by 498's delta")
                    .isEqualTo(Packet498Projection.apply(expected.get("json").asText()));

            assertThat(expected.has("portCalls")).as("the capture entry records port calls").isTrue();
            assertThat(port.callCount()).as("the port is called the same number of times for " + arm)
                    .isEqualTo(expected.get("portCalls").asInt());
        }
    }

    @Test
    void noIdentityArmCarriesTheOmissionNote() {
        for (String arm : PacketChangeSurfaceFixture.IDENTITY_ARMS) {
            RelatedContextResponse packet = PacketChangeSurfaceFixture.identityArm(
                    arm, new PacketChangeSurfaceFixture.CountingFixContextPort());
            assertThat(packet.diagnostics().stream().map(DiagnosticNote::code))
                    .as("omittedSurfaces == 0 means no note, for arm " + arm)
                    .doesNotContain(CODE);
        }
    }

    @Test
    void anUnderstandPacketWithMethodResourcesTouchesNothing() {
        PacketChangeSurfaceFixture.CountingFixContextPort port =
                new PacketChangeSurfaceFixture.CountingFixContextPort();
        RelatedContextResponse r = PacketChangeSurfaceFixture
                .assembler(PacketChangeSurfaceFixture.fourMethods(),
                        PacketChangeSurfaceFixture.SEED_METHOD, port)
                .assemble(RelatedContextRequest.builder("understand patient save").build());

        assertThat(r.rankedResources().stream()
                .filter(res -> res.kind().startsWith("java.method")).count())
                .as("the fixture must reach several method resources, or this proves nothing")
                .isGreaterThanOrEqualTo(3);
        assertThat(port.callCount()).as("understand never touches the fix-context port").isZero();
        assertThat(r.rankedResources().stream().map(RankedResource::changeSurface))
                .containsOnlyNulls();
    }
}
