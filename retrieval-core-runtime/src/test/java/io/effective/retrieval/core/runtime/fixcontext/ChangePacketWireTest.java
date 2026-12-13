package io.effective.retrieval.core.runtime.fixcontext;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.FileList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.NeighborList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Subject;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Uncertainty;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 (C1) — the canonical agent-facing WIRE projection {@link ChangePacketWire} is the SINGLE budget
 * yardstick: the bytes the packer MEASURES ({@link ChangePacketWire#serializedWireSize}) are EXACTLY the bytes
 * the MCP tool EMITS (its {@code toPayload} delegates to {@link ChangePacketWire#toWire}). This suite pins:
 *
 * <ul>
 *   <li>measured == emitted: serializedWireSize == the byte length of toWire serialized;</li>
 *   <li>the stamped {@code serializedByteSize} self-referential fixed point is EXACT — including across the
 *       4→5 digit boundary (a size crossing 9999 → 10000 adds exactly one byte and still converges);</li>
 *   <li>the wire DROPS the legacy {@code coverage}/{@code coverageGap} keys and emits the evolved superset;</li>
 *   <li>a non-ok envelope (subject null, uncertaintyBlock null, testView null) serializes without those
 *       absent-only keys;</li>
 *   <li>the wire form differs from the internal record serialization (the C1 defect being guarded).</li>
 * </ul>
 */
class ChangePacketWireTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void serializedWireSizeEqualsTheByteLengthOfTheEmittedWireJson() throws Exception {
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(6, 4, 3);
        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, 4000, Intent.NEUTRAL);

        // The ACTUAL agent-facing wire = the 130-COMPACTED toWire projection (the same ResponseJson.compact the
        // MCP server + CLI apply before the agent sees it). serializedWireSize + the stamped serializedByteSize
        // must both equal those compacted bytes (measured == emitted).
        byte[] compacted = JSON.writeValueAsBytes(
                io.effective.retrieval.core.runtime.output.ResponseJson.compact(ChangePacketWire.toWire(packet)));
        assertThat(ChangePacketWire.serializedWireSize(packet)).isEqualTo(compacted.length);
        assertThat(packet.serializedByteSize()).isEqualTo(compacted.length);
    }

    @Test
    void wireDropsLegacyCoverageKeysAndCarriesTheEvolvedSuperset() {
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(2, 1, 1);
        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, null, Intent.NEUTRAL);

        Map<String, Object> wire = ChangePacketWire.toWire(packet);
        assertThat(wire).doesNotContainKeys("coverage", "coverageGap");
        assertThat(wire).containsKeys("testView", "omitted", "nextSteps", "tierMembership",
                "budgetExceededByMandatory", "effectiveTokenBudget", "serializedByteSize");
    }

    @Test
    void wireFormDiffersFromTheInternalRecordSerialization() throws Exception {
        // The C1 defect guard: the record JSON (Jackson default field shape) is NOT the wire shape — sizing the
        // budget against the record would NOT deliver the guarantee on the wire. They MUST differ.
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(3, 2, 2);
        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, null, Intent.NEUTRAL);

        String recordJson = JSON.writeValueAsString(packet);
        Map<String, Object> wireMap = ChangePacketWire.toWire(packet);
        String wireJson = JSON.writeValueAsString(wireMap);
        assertThat(recordJson).isNotEqualTo(wireJson);
        // The record serialization carries the legacy top-level `coverage` block (a nested object); the wire
        // drops it entirely (the reconciled testView is the single test authority). NB: testView still carries
        // its OWN nested `coverageGap` field — the guard is on the TOP-LEVEL legacy key only.
        assertThat(recordJson).contains("\"coverage\":");
        assertThat(wireMap).doesNotContainKeys("coverage", "coverageGap");
    }

    @Test
    void withStampedByteSizeIsExactAcrossTheNineThousandNineToTenThousandBoundary() throws Exception {
        // DETERMINISTIC 9999 → 10000 digit-boundary case (C1): pad the followupHandle byte-by-byte so the wire
        // size sweeps THROUGH the boundary where the serializedByteSize field itself gains a 5th digit (+1 byte).
        // At every padding length the stamped value MUST equal the EXACT wire byte length — the self-referential
        // fixed point converges correctly even when adding a digit changes the length it is measuring.
        // A wide padding sweep guaranteed to straddle 10000 compacted bytes (the field gains a 5th digit).
        boolean sawFour = false;
        boolean sawFive = false;
        for (int pad = 9000; pad <= 9600; pad++) {
            String handle = "x".repeat(pad);
            FixContextPacket base = new FixContextPacket(FixContextPacket.STATUS_OK, okSubject(),
                    new NeighborList(List.of(), false, 0, handle), new NeighborList(List.of(), false, 0, null),
                    null, false, new FileList(List.of(), false, 0, null), new FileList(List.of(), false, 0, null),
                    new Uncertainty(0, 0, 0, 0), null, null, FixContextPacket.CrossModule.EMPTY, null, null, null,
                    null, List.of(), List.of(), List.of("subject"), false, 9999, null);
            FixContextPacket stamped = ChangePacketWire.withStampedByteSize(base);
            int wireLen = JSON.writeValueAsBytes(
                    io.effective.retrieval.core.runtime.output.ResponseJson.compact(
                            ChangePacketWire.toWire(stamped))).length;
            assertThat(stamped.serializedByteSize())
                    .as("stamped == exact compacted wire length at pad=%d (len=%d)", pad, wireLen)
                    .isEqualTo(wireLen);
            int digits = String.valueOf(stamped.serializedByteSize()).length();
            sawFour |= digits == 4;
            sawFive |= digits == 5;
        }
        assertThat(sawFour && sawFive)
                .as("the padding sweep must straddle the 9999 -> 10000 digit boundary").isTrue();
    }

    @Test
    void withStampedByteSizeConvergesToTheExactWireLength() {
        // The public stamping entry (used by goldens/tools) reaches the same self-referential fixed point.
        FixContextPacket unstamped = okPacketWithoutByteSize();
        FixContextPacket stamped = ChangePacketWire.withStampedByteSize(unstamped);
        assertThat(stamped.serializedByteSize())
                .isEqualTo(ChangePacketWire.serializedWireSize(stamped));
    }

    @Test
    void nonOkEnvelopeWireOmitsTestViewUncertaintyAndNegativeConstraintsKeys() {
        // A not-indexed-style envelope: subject null, uncertaintyBlock null, testView null, negative null.
        FixContextPacket envelope = new FixContextPacket(
                FixContextPacket.STATUS_NOT_INDEXED, null,
                new NeighborList(List.of(), false, 0, null), new NeighborList(List.of(), false, 0, null),
                null, false, new FileList(List.of(), false, 0, null), new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), null, FixContextPacket.NOT_INDEXED_HINT,
                FixContextPacket.CrossModule.EMPTY, null, null);

        Map<String, Object> wire = ChangePacketWire.toWire(envelope);
        assertThat(wire.get("status")).isEqualTo(FixContextPacket.STATUS_NOT_INDEXED);
        assertThat(wire).doesNotContainKeys("testView", "uncertainty", "negativeConstraints",
                "coverage", "coverageGap");
        // The list/scalar superset fields are still present (empty/false/null — honest).
        assertThat(wire.get("omitted")).isEqualTo(List.of());
        assertThat(wire.get("nextSteps")).isEqualTo(List.of());
        assertThat(wire.get("tierMembership")).isEqualTo(List.of());
        assertThat(wire.get("budgetExceededByMandatory")).isEqualTo(false);
    }

    @Test
    @SuppressWarnings("unchecked")
    void mandatoryOverflowWireDisclosesTheOverageAndOmitsEveryOptionalSection() {
        // A tiny token budget (1 token = 4 bytes) cannot fit even the mandatory tier → budgetExceededByMandatory.
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(6, 4, 3);
        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, 1, Intent.NEUTRAL);
        Map<String, Object> wire = ChangePacketWire.toWire(packet);

        // The overage is DISCLOSED on the wire (never silently truncated below the mandatory tier).
        assertThat(wire.get("budgetExceededByMandatory")).isEqualTo(true);
        // Only the mandatory tier remains in tierMembership.
        assertThat((List<String>) wire.get("tierMembership"))
                .containsExactly("subject", "callers", "callEvidenceTests", "negativeConstraints");
        // Every optional section is honestly enumerated in omitted (zero silent drops).
        List<Map<String, Object>> omitted = (List<Map<String, Object>>) wire.get("omitted");
        List<String> omittedSections = omitted.stream().map(o -> (String) o.get("section")).toList();
        assertThat(omittedSections).containsAll(ChangePacketReadModel.OPTIONAL);
        // serializedByteSize is still the EXACT wire length even when over budget.
        assertThat(packet.serializedByteSize()).isEqualTo(ChangePacketWire.serializedWireSize(packet));
    }

    @Test
    void serializedWireSizeIsStableAcrossRepeatedCalls() {
        // Determinism: the wire sizer is a pure projection; repeated calls return the identical byte count.
        GraphSnapshot snapshot = ChangePacketFixtures.plainLibraryMethod();
        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.PLAIN_SUBJECT, 2000, Intent.NEUTRAL);
        int first = ChangePacketWire.serializedWireSize(packet);
        for (int i = 0; i < 5; i++) {
            assertThat(ChangePacketWire.serializedWireSize(packet)).isEqualTo(first);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void wireSubBlocksCarryTheirExactKeySetsForTheAgentContract() {
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(4, 3, 2);
        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, null, Intent.NEUTRAL);
        Map<String, Object> wire = ChangePacketWire.toWire(packet);

        // subject: compact ArtifactRef shape (location object + confidence + containingTypeId).
        Map<String, Object> subject = (Map<String, Object>) wire.get("subject");
        assertThat(subject).containsKeys("id", "name", "kind", "location", "confidence", "containingTypeId");
        assertThat((Map<String, Object>) subject.get("location"))
                .containsKeys("path", "rangePrecision", "coordinateSource");

        // callers/callees: bounded neighbor-list envelope.
        Map<String, Object> callers = (Map<String, Object>) wire.get("callers");
        assertThat(callers).containsKeys("neighbors", "truncated", "omittedCount", "followupHandle");
        Map<String, Object> neighbor = ((List<Map<String, Object>>) callers.get("neighbors")).get(0);
        assertThat(neighbor).containsKeys("id", "name", "kind", "confidence", "resolutionStrategy",
                "candidateCount", "interfaceCoverage");

        // testView: the reconciled 152 authority shape. This fixture is BELOW K (2 call-evidence tests) so the
        // wire-computed embeddedOmittedByTier/embeddedFollowup keys are ABSENT (only present when a tier trims).
        Map<String, Object> tv = (Map<String, Object>) wire.get("testView");
        assertThat(tv).containsKeys("directEvidenceTests", "extendedTests", "coverageGaps", "coverageGap",
                "caveat", "countsByTier", "omittedByTier", "artifactGenerationId", "graphGenerationId");
        assertThat(tv).doesNotContainKeys("embeddedOmittedByTier", "embeddedFollowup");
        // Feature 172 (FR-003) — the EMBEDDED entry is leaned to EXACTLY the 4-key identity set. containsOnlyKeys
        // (not containsKeys, which passes with extras) is what actually catches the field-drop (IMPORTANT-4).
        Map<String, Object> test = ((List<Map<String, Object>>) tv.get("directEvidenceTests")).get(0);
        assertThat(test).containsOnlyKeys("testId", "selector", "tier", "confidence");

        // uncertainty (167 full block) shape.
        Map<String, Object> unc = (Map<String, Object>) wire.get("uncertainty");
        assertThat(unc).containsKeys("clean", "heuristicLinkCount", "inferredLinkCount", "heuristicLinks",
                "unpinnedCalls", "interfaceDispatchCount", "truncated", "omittedCount", "followupHandle", "note");

        // risk (153) shape.
        Map<String, Object> risk = (Map<String, Object>) wire.get("risk");
        assertThat(risk).containsKeys("overall", "dominantAxis", "subScores", "weights", "basis",
                "configWarnings");

        // negativeConstraints (166) shape — the @Generated fixture trips DO_NOT_EDIT_GENERATED.
        Map<String, Object> neg = (Map<String, Object>) wire.get("negativeConstraints");
        assertThat(neg).containsKeys("clean", "constraints", "truncated", "omittedCount", "followupHandle",
                "configWarnings");

        // crossModule (155) shape.
        Map<String, Object> cm = (Map<String, Object>) wire.get("crossModule");
        assertThat(cm).containsKeys("subjectModule", "crossModuleCallerCount", "crossModuleCalleeCount",
                "modules");

        // files shape.
        Map<String, Object> likely = (Map<String, Object>) wire.get("likelyChangeFiles");
        assertThat(likely).containsKeys("paths", "truncated", "omittedCount", "followupHandle");
    }

    @Test
    @SuppressWarnings("unchecked")
    void wireEmitsPackingEvidenceOnlyWhenANeighborSectionTruncates() {
        // Below the 086 count cap (50): no truncation → no packingEvidence key on the wire.
        GraphSnapshot small = ChangePacketFixtures.springReachablePersistedEntityMethod(3, 2, 1);
        Map<String, Object> smallWire = ChangePacketWire.toWire(ChangePacketTestSupport.assemble(
                small, ChangePacketFixtures.SPRING_SUBJECT, null, Intent.NEUTRAL));
        assertThat(smallWire).doesNotContainKey("packingEvidence");

        // Above the cap (80 callers > 50): callers truncates → packingEvidence present, keyed by section.
        GraphSnapshot large = ChangePacketFixtures.springReachablePersistedEntityMethod(80, 2, 1);
        Map<String, Object> largeWire = ChangePacketWire.toWire(ChangePacketTestSupport.assemble(
                large, ChangePacketFixtures.SPRING_SUBJECT, null, Intent.NEUTRAL));
        assertThat((Map<String, Object>) largeWire.get("callers")).containsEntry("truncated", true);
        assertThat(largeWire).containsKey("packingEvidence");
        Map<String, Object> pe = (Map<String, Object>) largeWire.get("packingEvidence");
        assertThat(pe).containsKey("callers");
        assertThat((Map<String, Object>) pe.get("callers"))
                .containsKeys("scoreBasis", "kept", "dropped", "byteTrimmed", "topDropped", "weights",
                        "configWarnings");
    }

    @Test
    void wireProjectionIsDeterministicForIdenticalInputs() throws Exception {
        // The wire projection is a pure function: two assembles of the same snapshot/subject/budget/intent
        // produce byte-identical wire JSON (no map-ordering nondeterminism; the budget yardstick is stable).
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(5, 4, 2);
        FixContextPacket a = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, 3000, Intent.ASSESS_RISK);
        FixContextPacket b = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, 3000, Intent.ASSESS_RISK);
        assertThat(JSON.writeValueAsString(ChangePacketWire.toWire(a)))
                .isEqualTo(JSON.writeValueAsString(ChangePacketWire.toWire(b)));
        assertThat(ChangePacketWire.serializedWireSize(a)).isEqualTo(ChangePacketWire.serializedWireSize(b));
    }

    // ===== Feature 172 — the wire-computed embedded-omitted accounting + follow-up (FR-002/FR-003/FR-012) =====

    @Test
    @SuppressWarnings("unchecked")
    void wireComputesEmbeddedOmittedByTierWithExactReconciliationOnAOverKPacket() {
        // setup: a >K leaned packet — 5 call-evidence + 5 class-naming RENDERED (the embedded() bound), but
        // countsByTier discloses the full pre-trim availability {call-evidence:8, class-naming:7}.
        FixContextPacket packet = overKLeanedPacket();
        Map<String, Object> wire = ChangePacketWire.toWire(packet);
        Map<String, Object> tv = (Map<String, Object>) wire.get("testView");

        // action+verify: embeddedOmittedByTier is the wire-computed sorted-key map = countsByTier - rendered.
        Map<String, Object> embeddedOmitted = (Map<String, Object>) tv.get("embeddedOmittedByTier");
        assertThat(embeddedOmitted).containsExactly(
                org.assertj.core.data.MapEntry.entry("call-evidence", 3),
                org.assertj.core.data.MapEntry.entry("class-naming", 2));

        // per-tier reconciliation: rendered + embeddedOmitted == countsByTier.
        Map<String, Integer> counts = (Map<String, Integer>) tv.get("countsByTier");
        int renderedCe = (int) ((List<Map<String, Object>>) tv.get("directEvidenceTests")).stream()
                .filter(m -> "call-evidence".equals(m.get("tier"))).count();
        int renderedCn = (int) ((List<Map<String, Object>>) tv.get("directEvidenceTests")).stream()
                .filter(m -> "class-naming".equals(m.get("tier"))).count();
        assertThat(renderedCe + (int) embeddedOmitted.get("call-evidence")).isEqualTo(counts.get("call-evidence"));
        assertThat(renderedCn + (int) embeddedOmitted.get("class-naming")).isEqualTo(counts.get("class-naming"));

        // the standalone 50-cap omittedByTier stays rendered and DISTINCT from embeddedOmittedByTier (FR-012).
        assertThat(tv).containsKey("omittedByTier");
        assertThat(tv.get("omittedByTier")).isNotEqualTo(embeddedOmitted);
    }

    @Test
    @SuppressWarnings("unchecked")
    void wireEmitsEmbeddedFollowupAsExactlyOneRecommendTestsCallWhenTrimmed() {
        FixContextPacket packet = overKLeanedPacket();
        Map<String, Object> wire = ChangePacketWire.toWire(packet);
        Map<String, Object> tv = (Map<String, Object>) wire.get("testView");

        // the follow-up names exactly one deterministic standalone recommend_tests call returning the full list.
        Map<String, Object> followup = (Map<String, Object>) tv.get("embeddedFollowup");
        assertThat(followup).containsOnlyKeys("tool", "args");
        assertThat(followup.get("tool")).isEqualTo("recommend_tests");
        Map<String, Object> args = (Map<String, Object>) followup.get("args");
        assertThat(args).containsOnlyKeys("artifactIds", "includeExtended");
        assertThat(args.get("artifactIds")).isEqualTo(List.of("java.method:a.S#m()"));
        assertThat(args.get("includeExtended")).isEqualTo(true);

        // includeExtended:true SURVIVES ResponseJson.compact (booleans preserved; the args map is not an array).
        String compacted = JSON_STRING(ResponseJsonCompact(packet));
        assertThat(compacted).contains("\"includeExtended\":true");
    }

    @Test
    @SuppressWarnings("unchecked")
    void wireOmitsEmbeddedAccountingKeysWhenNoTierIsTrimmed() {
        // a below-K packet: every tier <= K → embeddedOmittedByTier empty (dropped) + embeddedFollowup absent.
        FixContextPacket packet = belowKLeanedPacket();
        Map<String, Object> tv = (Map<String, Object>) ChangePacketWire.toWire(packet).get("testView");
        assertThat(tv).doesNotContainKeys("embeddedOmittedByTier", "embeddedFollowup");
    }

    @Test
    @SuppressWarnings("unchecked")
    void wireEmbeddedEntryHasExactlyTheFourKeyIdentitySet() {
        FixContextPacket packet = overKLeanedPacket();
        Map<String, Object> tv = (Map<String, Object>) ChangePacketWire.toWire(packet).get("testView");
        Map<String, Object> entry = ((List<Map<String, Object>>) tv.get("directEvidenceTests")).get(0);
        assertThat(entry).containsOnlyKeys("testId", "selector", "tier", "confidence");
    }

    @Test
    void wireOfALeanedPacketIsByteIdenticalAcrossRepeatedToWireCalls() throws Exception {
        // determinism (SC-005): two toWire/serializedWireSize of the same leaned packet are byte-identical.
        FixContextPacket packet = overKLeanedPacket();
        byte[] first = JSON.writeValueAsBytes(
                io.effective.retrieval.core.runtime.output.ResponseJson.compact(ChangePacketWire.toWire(packet)));
        byte[] second = JSON.writeValueAsBytes(
                io.effective.retrieval.core.runtime.output.ResponseJson.compact(ChangePacketWire.toWire(packet)));
        assertThat(first).isEqualTo(second);
        assertThat(ChangePacketWire.serializedWireSize(packet))
                .isEqualTo(ChangePacketWire.serializedWireSize(packet))
                .isEqualTo(first.length);
    }

    private static io.effective.retrieval.core.runtime.recommendtests.RecommendedTest tvTest(String id,
            io.effective.retrieval.core.runtime.recommendtests.Tier tier) {
        return new io.effective.retrieval.core.runtime.recommendtests.RecommendedTest(
                "test.junit.method:" + id, "Cls", "m", id + "#m", tier, "INFERRED",
                List.of(), "t/" + id + ".java", null, null, null);
    }

    /** A leaned testView with 5 RENDERED call-evidence + 5 class-naming, countsByTier disclosing 8 + 7. */
    private static ChangePacketTestView overKLeanedView() {
        List<io.effective.retrieval.core.runtime.recommendtests.RecommendedTest> direct = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) {
            direct.add(tvTest(String.format("CE%02d", i),
                    io.effective.retrieval.core.runtime.recommendtests.Tier.CALL_EVIDENCE));
        }
        for (int i = 0; i < 5; i++) {
            direct.add(tvTest(String.format("CN%02d", i),
                    io.effective.retrieval.core.runtime.recommendtests.Tier.CLASS_NAMING));
        }
        return new ChangePacketTestView(direct, List.of(), List.of(), false,
                io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult.CAVEAT,
                Map.of("call-evidence", 8, "class-naming", 7), Map.of(), "gen-a", "gen-g", "ok");
    }

    private static FixContextPacket overKLeanedPacket() {
        return packetWith(overKLeanedView());
    }

    private static FixContextPacket belowKLeanedPacket() {
        ChangePacketTestView view = new ChangePacketTestView(
                List.of(tvTest("CE00", io.effective.retrieval.core.runtime.recommendtests.Tier.CALL_EVIDENCE)),
                List.of(), List.of(), false,
                io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult.CAVEAT,
                Map.of("call-evidence", 1), Map.of(), "gen-a", "gen-g", "ok");
        return packetWith(view);
    }

    private static FixContextPacket packetWith(ChangePacketTestView view) {
        FixContextPacket p = new FixContextPacket(FixContextPacket.STATUS_OK, okSubject(),
                new NeighborList(List.of(), false, 0, null), new NeighborList(List.of(), false, 0, null),
                null, false, new FileList(List.of(), false, 0, null), new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), null, null, FixContextPacket.CrossModule.EMPTY, null, null, null,
                view, List.of(), List.of(), List.of("subject", "callEvidenceTests"), false, 6000, null);
        return ChangePacketWire.withStampedByteSize(p);
    }

    private static Object ResponseJsonCompact(FixContextPacket packet) {
        return io.effective.retrieval.core.runtime.output.ResponseJson.compact(ChangePacketWire.toWire(packet));
    }

    private static String JSON_STRING(Object compacted) {
        try {
            return JSON.writeValueAsString(compacted);
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
    }

    private static Subject okSubject() {
        return new Subject("java.method:a.S#m()", "m", "a.S#m()", "java.method", "java.class:a.S",
                "a/S.java", 1, 2, "EXACT");
    }

    private static FixContextPacket okPacketWithoutByteSize() {
        Subject subject = okSubject();
        return new FixContextPacket(FixContextPacket.STATUS_OK, subject,
                new NeighborList(List.of(), false, 0, null), new NeighborList(List.of(), false, 0, null),
                null, false, new FileList(List.of(), false, 0, null), new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), null, null, FixContextPacket.CrossModule.EMPTY, null, null, null,
                null, List.of(), List.of(), List.of("subject"), false, 6000, null);
    }
}
