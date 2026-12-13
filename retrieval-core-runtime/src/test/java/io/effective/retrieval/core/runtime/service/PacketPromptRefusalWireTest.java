package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.PacketPromptBounds;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.context.RelatedIntent;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 395 (ROADMAP #297) — contracts C2, C3, C5 and C6: what a refusal LOOKS like on the wire.
 *
 * <p><b>Every assertion runs against `ResponseJson.toJson(service.assembleRelatedContext(...))`.</b>
 * Two reasons, and the second is the one that would have been missed. First, TQ-001: a record
 * assertion cannot see what Rule 1 dropped or what Jackson renamed, and the caller sees only the
 * bytes. Second, and specific to this feature: a test that built the refusal factory directly would
 * be green on a correct factory sitting beside a service that still echoes the prompt — and the
 * MCP/CLI parity test could not see it either, because two identical echoes are equal.
 */
class PacketPromptRefusalWireTest {

    @TempDir
    Path projectRoot;

    private static final String CODE = "related.prompt_ceiling_exceeded";
    private static final String PLACEHOLDER = "<prompt omitted: over the declared limit>";

    /**
     * An over-ceiling length whose code-point count has exactly five decimal digits, derived from the
     * served constant rather than written as a literal — the rule that decided the ceiling permits
     * 50,000, at which a hard-coded 25,001 would not be over-ceiling at all.
     */
    private static final int FIVE_DIGIT_OVER = Math.max(PacketPromptBounds.CEILING + 1, 10_000);

    /** Seven decimal digits. */
    private static final int SEVEN_DIGIT_OVER = 1_000_000;

    // ================================================================ C2 — the exact serialized shape

    @Test
    void theRefusalWireShapeIsPinned() {
        JsonNode packet = refuse(208_007);

        assertThat(codes(packet)).containsExactly(CODE);

        JsonNode completeness = packet.path("completeness");
        assertThat(completeness.path("state").asText()).isEqualTo("budget-partial");
        assertThat(completeness.has("posture"))
                .as("nothing was traversed, so no posture is claimed (339 FR-015)")
                .isFalse();

        assertThat(completeness.path("bounds")).hasSize(1);
        JsonNode bound = completeness.path("bounds").get(0);
        assertThat(bound.path("name").asText()).isEqualTo("prompt");
        assertThat(bound.path("limit").isInt()).isTrue();
        assertThat(bound.path("limit").asInt()).isEqualTo(PacketPromptBounds.CEILING);
        assertThat(bound.path("relaxable").asBoolean()).isFalse();
        // `isInt()` first, and it is not belt-and-braces: `path()` on an ABSENT key returns
        // MissingNode, whose `asInt()` is 0 — so the value assertion below is green whether
        // `"retained":0` is on the wire or the key is gone entirely. The final review found this
        // exact one-sided oracle here, on the one field of the bound no sabotage happened to remove.
        assertThat(bound.path("retained").isInt())
                .as("retained is PRESENT, not merely zero-or-absent")
                .isTrue();
        assertThat(bound.path("retained").asInt())
                .as("zero code points of the prompt were used")
                .isEqualTo(0);
        assertThat(bound.path("dropped").isInt()).isTrue();
        assertThat(bound.path("dropped").asInt())
                .as("all of them were not")
                .isEqualTo(208_007);

        // Feature 498 (ROADMAP #303) superseded the explicit-empty wire this block used to pin: packet
        // records are NON_EMPTY now, so an empty list costs no key — absent ≡ null ≡ empty, the reader rule
        // every other ER payload already follows. Asserted ABSENT, not merely "empty or absent".
        for (String empty : List.of("rankedResources", "relationshipPaths", "evidencePacket",
                "uncertainty", "followUpHints")) {
            assertThat(packet.has(empty)).as("%s carries nothing, so it is absent", empty).isFalse();
        }
    }

    @Test
    void theTwoIntegersAreReadableWithoutParsingProse() {
        // Constitution VI. The sentence may say anything; an agent must be able to learn the limit and
        // its own length from typed values.
        JsonNode bound = refuse(208_007).path("completeness").path("bounds").get(0);
        assertThat(bound.path("limit").isInt()).isTrue();
        assertThat(bound.path("dropped").isInt()).isTrue();
    }

    @Test
    void theDiagnosticSentenceNamesBothNumbers() {
        JsonNode note = refuse(208_007).path("diagnostics").get(0);
        assertThat(note.path("code").asText()).isEqualTo(CODE);
        assertThat(note.path("message").asText())
                .contains(String.valueOf(PacketPromptBounds.CEILING))
                .contains("208007");
    }

    // ============================================================= C3 — no echo, and a constant size

    @Test
    void theRefusalCarriesNoneOfTheRefusedPrompt() {
        String prompt = PacketPromptFixtures.prompt(208_007);
        String json = serve(RelatedContextRequest.builder(prompt).build());

        assertThat(json).doesNotContain(prompt.substring(0, 64));
        for (int start = 0; start + 16 <= prompt.length(); start += 997) {
            assertThat(json)
                    .as("no 16-code-point window of the prompt survives (offset %d)", start)
                    .doesNotContain(prompt.substring(start, start + 16));
        }
    }

    @Test
    void thePromptComponentIsTheFixedPlaceholder() {
        JsonNode packet = refuse(208_007);
        assertThat(packet.path("prompt").asText())
                .as("never the caller's text, never null, never \"\" — the declared type is string "
                        + "and the field must say why it is not the prompt")
                .isEqualTo(PLACEHOLDER);
        assertThat(packet.path("prompt").isTextual()).isTrue();
    }

    @Test
    void theRefusalSizeVariesOnlyWithTheCountsDigits() {
        int five = bytes(FIVE_DIGIT_OVER);
        int seven = bytes(SEVEN_DIGIT_OVER);
        assertThat(String.valueOf(FIVE_DIGIT_OVER)).hasSize(5);
        assertThat(String.valueOf(SEVEN_DIGIT_OVER)).hasSize(7);
        assertThat(seven - five)
                .as("the count appears in exactly two places — the completeness integer and the "
                        + "diagnostic sentence — so two more digits cost exactly four bytes. A third "
                        + "mention, or an echoed fragment, moves this.")
                .isEqualTo(4);
    }

    @Test
    void theLargestReferencePromptIsRefusedInUnderTwoKilobytes() {
        // SC-001, and a separate assertion from the 4-byte delta: a constant-size refusal could still
        // be a large one. 208,007 is the longest prompt in the 7,483-instance reference population and
        // the packet it produced at the head was 212,784 bytes on this fixture.
        //
        // Measured against a PRODUCTION-SHAPED generation id, not the 7-character fixture one. The
        // refusal writes its generation THREE times (once as `generationId`, twice inside
        // `snapshotId`), so a budget verified at `gen-395` would be verified against 120 bytes the
        // shipped refusal actually carries — and the first draft of this criterion, 1,024 bytes, was
        // set without measuring that and left exactly 2 bytes of headroom.
        int served = bytesWithGeneration(208_007, PacketPromptFixtures.PRODUCTION_SHAPED_GEN);
        assertThat(served).isLessThanOrEqualTo(2_048);
        assertThat((double) served / 212_784)
                .as("at least 99% smaller than the packet it replaces — the claim the byte cap stands in for")
                .isLessThan(0.01);
    }

    @Test
    void aRefusalIsBelowTheMaddDeferralThreshold() {
        // A refusal delivered as a cache handle would cost the caller a second round trip to read a
        // sentence. 32,768 is MADD's effective threshold for this tool, read as a fact about today's
        // shipped configuration.
        assertThat(bytes(SEVEN_DIGIT_OVER)).isLessThan(32_768);
    }

    // ================================================================= C5 — the no-snapshot envelope

    @Test
    void theRefusalsEnvelopeIsTheStatusEnvelope() {
        // The exact claim, asserted against the source it is taken from. `status()` reads the MANIFEST
        // and is documented as doing so with no snapshot load, which is what FR-003 requires — so this
        // is what the refusal can honestly say about an index it never opened.
        // On a fixture where status()'s TWO ids differ, so the order below is observable. On a
        // coherent index they are equal and this assertion cannot see them swapped.
        RetrievalService svc = PacketPromptFixtures.staleGenerationService(
                projectRoot.resolve("stale"), PacketPromptFixtures.corpus(),
                "gen-LUCENE", "gen-MANIFEST", "gen-GRAPH");
        assertThat(svc.status().artifactGenerationId())
                .as("the fixture's premise: the two status ids differ")
                .isNotEqualTo(svc.status().graphGenerationId());

        JsonNode refusal = json(svc.assembleRelatedContext(RelatedContextRequest
                .builder(PacketPromptFixtures.prompt(PacketPromptBounds.CEILING + 1)).build()));

        assertThat(refusal.path("generationId").asText()).isEqualTo(svc.status().graphGenerationId());
        assertThat(refusal.path("snapshotId").asText())
                .as("artifact generation first, graph generation second — the order the surface's own "
                        + "no-snapshot branch composes")
                .isEqualTo("index:gen-LUCENE:gen-MANIFEST");
        assertThat(refusal.path("freshness").asText()).isEqualTo(svc.status().freshness());
    }

    @Test
    void onACoherentIndexTheRefusalAndAServedPacketDescribeTheSameGeneration() {
        RetrievalService svc = PacketPromptFixtures.wiredService(
                projectRoot.resolve("coherent"), PacketPromptFixtures.corpus());
        JsonNode refusal = json(svc.assembleRelatedContext(RelatedContextRequest
                .builder(PacketPromptFixtures.prompt(PacketPromptBounds.CEILING + 1)).build()));
        JsonNode served = json(svc.assembleRelatedContext(
                RelatedContextRequest.builder(PacketPromptFixtures.prompt(50)).build()));

        assertThat(served.path("generationId").asText())
                .as("the control: the served packet names a real generation, so the comparison below "
                        + "is not two nulls agreeing")
                .isEqualTo(PacketPromptFixtures.GEN);
        for (String key : List.of("generationId", "snapshotId", "freshness")) {
            assertThat(refusal.path(key).asText(null))
                    .as("%s: on a coherent index a refusal and a served packet describe one index", key)
                    .isEqualTo(served.path(key).asText(null));
        }
    }

    @Test
    void onADIVERGENTIndexTheyDifferAndTheRefusalReportsWhatItCanKNOW() {
        // A published LIMIT, not a defect, and it is why the test above is not the whole of C5.
        //
        // A SERVED packet reports the loaded snapshot's own graph generation. A refusal loads no
        // snapshot — FR-003 — so it reports the manifest's, via `status()`. When an index is
        // incoherent the two differ, and the refusal's answer is the honest one available to something
        // that opened nothing. Asserted rather than left implicit, because the coherent-index test
        // above passes either way and would let a reader believe the equality is unconditional.
        RetrievalService svc = PacketPromptFixtures.staleGenerationService(
                projectRoot.resolve("stale2"), PacketPromptFixtures.corpus(),
                "gen-LUCENE", "gen-MANIFEST", "gen-GRAPH");
        JsonNode refusal = json(svc.assembleRelatedContext(RelatedContextRequest
                .builder(PacketPromptFixtures.prompt(PacketPromptBounds.CEILING + 1)).build()));
        JsonNode served = json(svc.assembleRelatedContext(
                RelatedContextRequest.builder(PacketPromptFixtures.prompt(50)).build()));

        assertThat(served.path("generationId").asText())
                .as("a served packet names the snapshot it LOADED")
                .isEqualTo("gen-GRAPH");
        assertThat(refusal.path("generationId").asText())
                .as("a refusal names what the manifest says, because it opened nothing")
                .isEqualTo("gen-MANIFEST");
        assertThat(refusal.path("snapshotId").asText()).isEqualTo("index:gen-LUCENE:gen-MANIFEST");
        assertThat(served.path("snapshotId").asText()).isEqualTo("index:gen-LUCENE:gen-GRAPH");
        assertThat(refusal.path("freshness").asText())
                .as("both agree the index is stale, which is the part that matters to a caller")
                .isEqualTo(served.path("freshness").asText());
    }

    @Test
    void theRefusalStillAnswersOnAnUnboundServiceWithoutInventingAGeneration() {
        JsonNode refusal = json(PacketPromptFixtures.unwiredService(projectRoot.resolve("unbound"))
                .assembleRelatedContext(RelatedContextRequest
                        .builder(PacketPromptFixtures.prompt(PacketPromptBounds.CEILING + 1)).build()));
        assertThat(refusal.path("generationId").isNull())
                .as("nothing is bound, so nothing is claimed")
                .isTrue();
        assertThat(refusal.path("freshness").asText()).isNotBlank();
    }

    // ==================================================================== C6 — intent, echoed or not

    @Test
    void anUninterpretedIntentSaysSoRatherThanClaimingTheDefault() {
        JsonNode packet = refuse(208_007);
        assertThat(packet.path("interpretedIntent").asText()).isEqualTo("understand");
        assertThat(packet.path("intentConfidence").asText()).isEqualTo("low");
        assertThat(strings(packet.path("intentEvidence")))
                .as("`default:understand` would assert the prompt was read and carried no modify "
                        + "token; this prompt was not read at all")
                .containsExactly("prompt-not-read:over-ceiling")
                .doesNotContain("default:understand");
    }

    @Test
    void aCallerSuppliedIntentIsEchoedExactlyAsTheAssemblerWouldEchoIt() {
        RetrievalService svc = PacketPromptFixtures.wiredService(
                projectRoot, PacketPromptFixtures.corpus());
        JsonNode packet = json(svc.assembleRelatedContext(
                RelatedContextRequest.builder(PacketPromptFixtures.prompt(208_007))
                        .intent(RelatedIntent.MODIFY).build()));

        assertThat(packet.path("interpretedIntent").asText()).isEqualTo("modify");
        assertThat(packet.path("intentConfidence").asText()).isEqualTo("high");
        assertThat(strings(packet.path("intentEvidence")))
                .containsExactly("caller-override:modify");
    }

    @Test
    void theOmittedAccountReportsNothingOmittedBecauseNothingWasEverAssembled() {
        // `omitted` counts what the PACKER dropped from an assembled packet under a byte budget.
        // Reporting the refusal there would make one field mean two different things on one surface:
        // "the budget cut rows" and "no rows were ever built". `completeness` is the block for the
        // second, and it is where the refusal speaks.
        JsonNode omitted = refuse(208_007).path("omitted");
        for (String count : List.of("resources", "links", "evidence", "paths")) {
            assertThat(omitted.path(count).asInt()).as("omitted.%s", count).isZero();
        }
        // Feature 498: a null reason and empty nextSteps are omitted, not written as null / [].
        assertThat(omitted.has("reason")).isFalse();
        assertThat(omitted.has("nextSteps")).isFalse();
    }

    // ---------------------------------------------------------------------------------- helpers

    private JsonNode refuse(int codePoints) {
        return json(PacketPromptFixtures.wiredService(projectRoot, PacketPromptFixtures.corpus())
                .assembleRelatedContext(RelatedContextRequest
                        .builder(PacketPromptFixtures.prompt(codePoints)).build()));
    }

    private int bytes(int codePoints) {
        return bytesWithGeneration(codePoints, PacketPromptFixtures.GEN);
    }

    private int bytesWithGeneration(int codePoints, String generation) {
        RetrievalService svc = PacketPromptFixtures.wiredService(
                projectRoot.resolve("g-" + generation.length() + "-" + codePoints),
                PacketPromptFixtures.corpus(), generation);
        return ResponseJson.toJson(svc.assembleRelatedContext(RelatedContextRequest
                        .builder(PacketPromptFixtures.prompt(codePoints)).build()))
                .getBytes(StandardCharsets.UTF_8).length;
    }

    private String serve(RelatedContextRequest request) {
        return ResponseJson.toJson(PacketPromptFixtures
                .wiredService(projectRoot, PacketPromptFixtures.corpus())
                .assembleRelatedContext(request));
    }

    private static JsonNode json(RelatedContextResponse r) {
        try {
            return ResponseJson.mapper().readTree(ResponseJson.toJson(r));
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static List<String> codes(JsonNode packet) {
        List<String> out = new ArrayList<>();
        for (JsonNode note : packet.path("diagnostics")) {
            out.add(note.path("code").asText());
        }
        return out;
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        for (JsonNode n : array) {
            out.add(n.asText());
        }
        return out;
    }
}
