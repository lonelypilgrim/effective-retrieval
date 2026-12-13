package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import io.effective.retrieval.core.runtime.recommendtests.RecommendedTest;
import io.effective.retrieval.core.runtime.recommendtests.Tier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 172 (US1) — unit coverage for the PURE {@link ChangePacketTestView#embedded(int)} projection that
 * bounds the EMBEDDED testView to a deterministic top-K-per-banner-tier prefix. The projection leans the
 * EXISTING {@code directEvidenceTests}/{@code extendedTests} lists in place via the UNCHANGED canonical ctor
 * (NO new record components, Gate-2 CRITICAL-1) and carries {@code coverageGap}/{@code countsByTier}/
 * {@code omittedByTier}/caveat/gen-ids VERBATIM.
 *
 * <p>Exact assertions only (counts, ordered id lists, exact list equality, no-flip equality) — TQ-003.
 */
class ChangePacketTestViewEmbeddedTest {

    private static final int K = 5;

    // ===== fixture builders (synthetic; no corpus) =====

    private static RecommendedTest test(String id, Tier tier) {
        return new RecommendedTest("test.junit.method:" + id, "Cls", "m", id + "#m", tier,
                "INFERRED", List.of(), "t/" + id + ".java", null, null, null);
    }

    /**
     * Build a view from explicit per-tier test counts. {@code directEvidenceTests} = ce CALL_EVIDENCE followed
     * by cn CLASS_NAMING (the BANNER_THEN_RANK banding); {@code extendedTests} = ir IMPACT_RADIUS;
     * {@code countsByTier} = the (post-cap) per-tier counts; {@code coverageGap} := no call-evidence present.
     */
    private static ChangePacketTestView view(int ce, int cn, int ir) {
        List<RecommendedTest> direct = new ArrayList<>();
        for (int i = 0; i < ce; i++) {
            direct.add(test(String.format("CE%02d", i), Tier.CALL_EVIDENCE));
        }
        for (int i = 0; i < cn; i++) {
            direct.add(test(String.format("CN%02d", i), Tier.CLASS_NAMING));
        }
        List<RecommendedTest> extended = new ArrayList<>();
        for (int i = 0; i < ir; i++) {
            extended.add(test(String.format("IR%02d", i), Tier.IMPACT_RADIUS));
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        if (ce > 0) {
            counts.put("call-evidence", ce);
        }
        if (cn > 0) {
            counts.put("class-naming", cn);
        }
        if (ir > 0) {
            counts.put("impact-radius", ir);
        }
        return new ChangePacketTestView(direct, extended, List.of(), ce == 0,
                RecommendTestsResult.CAVEAT, counts, Map.of(), "gen-a", "gen-g", "ok");
    }

    private static long tierCount(List<RecommendedTest> tests, Tier tier) {
        return tests.stream().filter(t -> t.tier() == tier).count();
    }

    private static List<String> ids(List<RecommendedTest> tests) {
        return tests.stream().map(RecommendedTest::testId).toList();
    }

    // ===== T005: top-K bound =====

    @Test
    void embeddedBoundsEachBannerTierToExactlyKPreservingTheBanding() {
        // setup: 8 call-evidence + 7 class-naming in directEvidenceTests, 9 impact-radius in extendedTests.
        ChangePacketTestView leaned = view(8, 7, 9).embedded(K);

        // action+verify: each direct banner tier leaned to exactly K; extendedTests exactly K.
        assertThat(tierCount(leaned.directEvidenceTests(), Tier.CALL_EVIDENCE)).isEqualTo(K);
        assertThat(tierCount(leaned.directEvidenceTests(), Tier.CLASS_NAMING)).isEqualTo(K);
        assertThat(leaned.directEvidenceTests()).hasSize(2 * K);
        assertThat(tierCount(leaned.extendedTests(), Tier.IMPACT_RADIUS)).isEqualTo(K);
        assertThat(leaned.extendedTests()).hasSize(K);

        // banding preserved: all call-evidence appear before all class-naming.
        List<RecommendedTest> direct = leaned.directEvidenceTests();
        int lastCallEvidence = -1;
        int firstClassNaming = Integer.MAX_VALUE;
        for (int i = 0; i < direct.size(); i++) {
            if (direct.get(i).tier() == Tier.CALL_EVIDENCE) {
                lastCallEvidence = i;
            } else if (direct.get(i).tier() == Tier.CLASS_NAMING) {
                firstClassNaming = Math.min(firstClassNaming, i);
            }
        }
        assertThat(lastCallEvidence).isLessThan(firstClassNaming);

        // mandatoryTests() of the leaned view derives exactly K call-evidence.
        assertThat(leaned.mandatoryTests()).hasSize(K);

        // the kept entries are the deterministic top-K PREFIX (CE00..CE04, CN00..CN04, IR00..IR04).
        assertThat(ids(leaned.directEvidenceTests())).containsExactly(
                "test.junit.method:CE00", "test.junit.method:CE01", "test.junit.method:CE02",
                "test.junit.method:CE03", "test.junit.method:CE04",
                "test.junit.method:CN00", "test.junit.method:CN01", "test.junit.method:CN02",
                "test.junit.method:CN03", "test.junit.method:CN04");
        assertThat(ids(leaned.extendedTests())).containsExactly(
                "test.junit.method:IR00", "test.junit.method:IR01", "test.junit.method:IR02",
                "test.junit.method:IR03", "test.junit.method:IR04");
    }

    // ===== T006: determinism / stable kept identities =====

    @Test
    void embeddedIsDeterministicYieldingIdenticalKeptIdentitiesAndOrder() {
        ChangePacketTestView source = view(8, 7, 9);

        ChangePacketTestView first = source.embedded(K);
        ChangePacketTestView second = source.embedded(K);

        assertThat(ids(first.directEvidenceTests())).isEqualTo(ids(second.directEvidenceTests()));
        assertThat(ids(first.extendedTests())).isEqualTo(ids(second.extendedTests()));
    }

    // ===== T007: coverageGap-no-flip =====

    @Test
    void embeddedCarriesCoverageGapFalseVerbatimWhenCallEvidencePresent() {
        // > K call-evidence: pre-trim coverageGap == false; leaning to 5 must NOT flip it.
        ChangePacketTestView source = view(8, 0, 0);
        assertThat(source.coverageGap()).isFalse();
        assertThat(source.embedded(K).coverageGap()).isEqualTo(source.coverageGap());
    }

    @Test
    void embeddedCarriesCoverageGapTrueVerbatimForNamingOnlySubject() {
        // class-naming-only: pre-trim coverageGap == true; leaning must keep it true (never re-derived).
        ChangePacketTestView source = view(0, 7, 0);
        assertThat(source.coverageGap()).isTrue();
        assertThat(source.embedded(K).coverageGap()).isEqualTo(source.coverageGap());
    }

    // ===== T008: countsByTier carried VERBATIM =====

    @Test
    void embeddedCarriesCountsByTierVerbatim() {
        ChangePacketTestView source = view(8, 7, 9);
        ChangePacketTestView leaned = source.embedded(K);

        // the embedded denominator equals the source post-cap counts byte-for-byte (no agent-visible regression).
        assertThat(leaned.countsByTier()).isEqualTo(source.countsByTier());
        assertThat(leaned.countsByTier()).isEqualTo(Map.of("call-evidence", 8, "class-naming", 7,
                "impact-radius", 9));
    }

    // ===== T009: low-fan-in no-trim =====

    @Test
    void embeddedLeavesLowFanInTiersUnchangedWithZeroOmitted() {
        // <= K in every tier: no false trimming; lists identical in length AND content.
        ChangePacketTestView source = view(3, 2, 4);
        ChangePacketTestView leaned = source.embedded(K);

        assertThat(leaned.directEvidenceTests()).hasSize(5);
        assertThat(ids(leaned.directEvidenceTests())).isEqualTo(ids(source.directEvidenceTests()));
        assertThat(leaned.extendedTests()).hasSize(4);
        assertThat(ids(leaned.extendedTests())).isEqualTo(ids(source.extendedTests()));

        // omitted derivation (count - rendered) is exactly 0 per tier.
        assertThat(source.countsByTier().get("call-evidence") - tierCount(leaned.directEvidenceTests(),
                Tier.CALL_EVIDENCE)).isEqualTo(0);
        assertThat(source.countsByTier().get("class-naming") - tierCount(leaned.directEvidenceTests(),
                Tier.CLASS_NAMING)).isEqualTo(0);
        assertThat(source.countsByTier().get("impact-radius") - tierCount(leaned.extendedTests(),
                Tier.IMPACT_RADIUS)).isEqualTo(0);
    }
}
