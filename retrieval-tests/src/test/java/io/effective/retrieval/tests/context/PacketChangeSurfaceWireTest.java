package io.effective.retrieval.tests.context;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.context.RelatedIntent;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.tests.eval.ScorecardFixtureLoader;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 396 (ROADMAP #301) — contract C6, on SERIALIZED bytes and through a WIRED service.
 *
 * <p>Two rules govern every assertion here.
 *
 * <p><b>TQ-001.</b> Every value assertion carries a presence assertion beside it.
 * {@code JsonNode.path(k).asInt()} is 0 for a MISSING key, so an assertion that a count "is 0" is green
 * whether the field is on the wire or gone — feature 395's final review found exactly that, in a test
 * eighteen sabotages had not probed.
 *
 * <p><b>TQ-003.</b> This runs through a real indexed fixture and the real service, not against an
 * assembler with a stub port, because {@code @JsonInclude(NON_NULL)} is a serialization claim and an
 * assembler-level test cannot see it.
 */
class PacketChangeSurfaceWireTest {

    private static final String CODE = "related.change_surface_omitted";

    private static JsonNode wire(RelatedContextResponse packet) {
        try {
            return ResponseJson.mapper().readTree(ResponseJson.toJson(packet));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static JsonNode noteWithCode(JsonNode packet, String code) {
        for (JsonNode note : packet.path("diagnostics")) {
            if (code.equals(note.path("code").asText())) {
                return note;
            }
        }
        return null;
    }

    @Test
    void theCountIsTypedAndAbsentFromEveryOtherNote(@TempDir Path tmp) {
        ScorecardFixtureLoader.Loaded loaded = ScorecardFixtureLoader.loadInto(tmp);
        String methodId = loaded.constants().fooLoadFoo();

        RelatedContextResponse packet = loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder("safely change loadFoo and everything it calls")
                        .intent(RelatedIntent.MODIFY)
                        // An unresolvable second seed guarantees at least one OTHER diagnostic
                        // (`related.unknown_seed`), so the absence claim below has something to be
                        // about. Without it this fixture's packet carries no diagnostics at all and
                        // the test passes vacuously — which is what the guard at the end caught.
                        .seedArtifactIds(java.util.List.of(methodId, "java.method:com.x.Nope#gone()"))
                        .maxResponseSize(131072)
                        .build());
        JsonNode served = wire(packet);

        // Whatever this packet's shape, EVERY note that is not the omission note must not carry the key.
        int inspected = 0;
        for (JsonNode note : served.path("diagnostics")) {
            assertThat(note.has("code")).as("a diagnostic note always carries its code").isTrue();
            if (CODE.equals(note.get("code").asText())) {
                continue;
            }
            inspected++;
            assertThat(note.has("omittedSurfaces"))
                    .as("`omittedSurfaces` is ABSENT from note `%s` — not null, not 0. Without "
                            + "@JsonInclude(NON_NULL) it would be `null` here on every packet, because "
                            + "ResponseJson Rule 1 never reaches a record's components.",
                            note.get("code").asText())
                    .isFalse();
        }

        JsonNode omission = noteWithCode(served, CODE);
        if (omission != null) {
            assertThat(omission.has("omittedSurfaces"))
                    .as("the counted note carries the key; path(...).asInt() would be 0 either way")
                    .isTrue();
            assertThat(omission.get("omittedSurfaces").isInt()).isTrue();
            assertThat(omission.get("omittedSurfaces").asInt()).isGreaterThanOrEqualTo(1);
            assertThat(omission.path("message").asText()).contains("assemble_fix_context");
        }

        // The test must actually have looked at a note that is NOT the omission note, or the absence
        // claim is vacuous. The unresolvable seed above is what guarantees one.
        assertThat(inspected)
                .as("no non-omission diagnostic was inspected, so the ABSENCE claim proved nothing")
                .isGreaterThanOrEqualTo(1);
    }

    @Test
    void anUnderstandPacketFromAWiredServiceCarriesNeitherTheNoteNorAnyChangeSurface(@TempDir Path tmp) {
        ScorecardFixtureLoader.Loaded loaded = ScorecardFixtureLoader.loadInto(tmp);
        RelatedContextResponse packet = loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder("understand how loadFoo works")
                        .seedArtifactIds(java.util.List.of(loaded.constants().fooLoadFoo()))
                        .maxResponseSize(131072).build());
        JsonNode served = wire(packet);

        assertThat(served.has("rankedResources")).isTrue();
        assertThat(served.path("rankedResources").size()).isGreaterThanOrEqualTo(1);
        for (JsonNode resource : served.path("rankedResources")) {
            // Feature 498 (ROADMAP #303): packet records are NON_EMPTY, so a resource with no change
            // surface carries no key at all — not the explicit null this test pinned before.
            assertThat(resource.has("changeSurface"))
                    .as("no change surface, so no key: absent, not null")
                    .isFalse();
        }
        assertThat(noteWithCode(served, CODE)).isNull();
    }

    @Test
    void atMostOneResourceOnTheWireCarriesAChangeSurface(@TempDir Path tmp) {
        ScorecardFixtureLoader.Loaded loaded = ScorecardFixtureLoader.loadInto(tmp);
        RelatedContextResponse packet = loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder("safely change loadFoo")
                        .intent(RelatedIntent.MODIFY)
                        .seedArtifactIds(java.util.List.of(loaded.constants().fooLoadFoo()))
                        .maxResponseSize(131072).build());
        JsonNode served = wire(packet);

        int carriers = 0;
        int index = 0;
        for (JsonNode resource : served.path("rankedResources")) {
            // Feature 498: a carrier is a resource that HAS the key; no resource carries an explicit null.
            assertThat(resource.path("changeSurface").isNull()).as("never an explicit null").isFalse();
            if (resource.has("changeSurface")) {
                carriers++;
                assertThat(index).as("and the carrier is rank 1").isZero();
            }
            index++;
        }
        // An upper bound alone is satisfied by a wired never-embed, so state the FLOOR too whenever
        // rank 1 is eligible. The assembler tests close this at the unit level; the diff gate asked
        // for it on the wire path as well, and it costs one branch.
        JsonNode rankOne = served.path("rankedResources").get(0);
        assertThat(rankOne).isNotNull();
        assertThat(rankOne.has("kind")).isTrue();
        // This fixture seeds a java.method, so rank 1 IS eligible and the branch below must take its
        // FIRST arm. Without this the test silently degrades to "exactly zero" if the fixture shifts,
        // and an exact bound that quietly becomes a different exact bound is not a bound.
        assertThat(rankOne.get("kind").asText())
                .as("the fixture's rank 1 is the seeded method")
                .startsWith("java.method");
        if (rankOne.get("kind").asText().startsWith("java.method")) {
            assertThat(carriers).as("rank 1 is a method under modify, so it MUST carry one").isEqualTo(1);
        } else {
            assertThat(carriers).as("rank 1 is not a method, so nothing is embedded").isZero();
        }
    }
}
