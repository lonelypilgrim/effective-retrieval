package io.effective.retrieval.core.runtime.fixcontext;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 — unit coverage for the new value records + the {@link Intent} enum: lenient parsing, sorted-key
 * map emission (byte-identity I3), and the convenience constructors. Distinct from the read-model behavior tests.
 */
class ChangePacketRecordsTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void intentParsesKnownLabelsCaseInsensitivelyAndDefaultsUnknownToNeutral() {
        assertThat(Intent.parse("modify-behavior")).isEqualTo(Intent.MODIFY_BEHAVIOR);
        assertThat(Intent.parse("RENAME")).isEqualTo(Intent.RENAME);
        assertThat(Intent.parse("  Add-Test ")).isEqualTo(Intent.ADD_TEST);
        assertThat(Intent.parse("assess-risk")).isEqualTo(Intent.ASSESS_RISK);
        assertThat(Intent.parse("neutral")).isEqualTo(Intent.NEUTRAL);
        // Unknown / blank / null → NEUTRAL, never throws.
        assertThat(Intent.parse("totally-made-up")).isEqualTo(Intent.NEUTRAL);
        assertThat(Intent.parse("")).isEqualTo(Intent.NEUTRAL);
        assertThat(Intent.parse("   ")).isEqualTo(Intent.NEUTRAL);
        assertThat(Intent.parse(null)).isEqualTo(Intent.NEUTRAL);
    }

    @Test
    void intentLabelsAreTheStableWireSpellings() {
        assertThat(Intent.MODIFY_BEHAVIOR.label()).isEqualTo("modify-behavior");
        assertThat(Intent.RENAME.label()).isEqualTo("rename");
        assertThat(Intent.ADD_TEST.label()).isEqualTo("add-test");
        assertThat(Intent.ASSESS_RISK.label()).isEqualTo("assess-risk");
        assertThat(Intent.NEUTRAL.label()).isEqualTo("neutral");
    }

    @Test
    void omittedSectionEmitsFollowupArgsInSortedKeyOrder() throws Exception {
        Map<String, Object> unordered = new LinkedHashMap<>();
        unordered.put("zebra", 1);
        unordered.put("alpha", 2);
        unordered.put("mid", 3);
        OmittedSection section = new OmittedSection("callees", 7, "assemble_fix_context", unordered);

        // The record copies into sorted-key order regardless of insertion order.
        assertThat(section.followupArgs().keySet()).containsExactly("alpha", "mid", "zebra");
        String json = JSON.writeValueAsString(section.followupArgs());
        assertThat(json).isEqualTo("{\"alpha\":2,\"mid\":3,\"zebra\":1}");
    }

    @Test
    void omittedSectionConvenienceConstructorDefaultsUnderlyingStatusToNull() {
        OmittedSection section = new OmittedSection("risk", 1, "assemble_fix_context",
                Map.of("artifactId", "java.method:a.B#c()"));
        assertThat(section.underlyingStatus()).isNull();
    }

    @Test
    void omittedSectionNormalizesNullOrEmptyArgsToEmptyMap() {
        assertThat(new OmittedSection("x", 0, "t", null).followupArgs()).isEmpty();
        assertThat(new OmittedSection("x", 0, "t", Map.of()).followupArgs()).isEmpty();
    }

    @Test
    void nextStepEmitsArgsInSortedKeyOrder() throws Exception {
        Map<String, Object> unordered = new LinkedHashMap<>();
        unordered.put("zzz", "last");
        unordered.put("aaa", "first");
        NextStep step = new NextStep("impact", unordered, "high blastRadius");
        assertThat(step.args().keySet()).containsExactly("aaa", "zzz");
        assertThat(JSON.writeValueAsString(step.args())).isEqualTo("{\"aaa\":\"first\",\"zzz\":\"last\"}");
    }

    @Test
    void testViewFromCarriesNotOkStatusVerbatim() {
        io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult notIndexed =
                new io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult(
                        io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult.STATUS_NOT_INDEXED,
                        "run index first", List.of(), List.of(), List.of(), List.of(), Map.of(), 0, Map.of(),
                        false, 0, false, 0, null, "caveat", "gen-a", "gen-g");

        ChangePacketTestView view = ChangePacketTestView.from(notIndexed);
        assertThat(view.status()).isEqualTo(
                io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult.STATUS_NOT_INDEXED);
        // No direct-evidence tests → reconciled coverageGap true; no call-evidence → mandatoryTests empty.
        assertThat(view.coverageGap()).isTrue();
        assertThat(view.mandatoryTests()).isEmpty();
    }

    @Test
    void testViewCopiesCountsByTierAndOmittedByTierIntoSortedKeyMaps() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        counts.put("impact-radius", 2);
        counts.put("call-evidence", 5);
        counts.put("class-naming", 1);
        ChangePacketTestView view = new ChangePacketTestView(List.of(), List.of(), List.of(), true,
                "caveat", counts, Map.of("impact-radius", 3, "call-evidence", 1),
                "gen-a", "gen-g", "ok");
        assertThat(view.countsByTier().keySet()).containsExactly("call-evidence", "class-naming", "impact-radius");
        assertThat(view.omittedByTier().keySet()).containsExactly("call-evidence", "impact-radius");
    }
}
