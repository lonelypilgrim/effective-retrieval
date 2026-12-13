package io.effective.retrieval.core.runtime.fixcontext;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 086 — bounded-by-construction guarantees (AC-008, FR-012): each neighbor list is capped at its
 * constant, carries {@code truncated=true}/exact {@code omittedCount}, and a SECTION-DISAMBIGUATED
 * {@code followupHandle} (callers and callees on the SAME subject use non-colliding handles); a pathological
 * long-id corpus stays ≤ 262144 bytes after deterministic trim while the scalar uncertainty counts stay full.
 */
class FixContextReadModelBoundedTest {

    private static final int RESPONSE_SIZE_CEILING = 262_144;
    private final FixContextReadModel model = new FixContextReadModel();
    private final ObjectMapper json = new ObjectMapper();

    private static final String SUBJECT = "java.method:com.example.Svc#m()";

    @Test
    void callersAndCalleesAreEachCappedWithDisambiguatedNonCollidingFollowupHandles() {
        int callers = FixContextReadModel.MAX_CALLERS + 7;
        int callees = FixContextReadModel.MAX_CALLEES + 4;

        FixContextFixtures.Builder builder = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/Svc.java");
        for (int i = 0; i < callers; i++) {
            String id = String.format("java.method:com.example.Caller#c%03d()", i);
            builder.add(id, "java.method", "c" + i, "c/C.java");
            // all EXACT so ordering is purely by id asc → last kept id is deterministic.
            builder.calls(id, SUBJECT, Confidence.EXACT, "exact-member", null);
        }
        for (int i = 0; i < callees; i++) {
            String id = String.format("java.method:com.example.Callee#d%03d()", i);
            builder.add(id, "java.method", "d" + i, "d/D.java");
            builder.calls(SUBJECT, id, Confidence.EXACT, "exact-member", null);
        }
        GraphSnapshot snapshot = builder.buildNoUnboundedScan();

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);

        assertThat(packet.callers().neighbors()).hasSize(FixContextReadModel.MAX_CALLERS);
        assertThat(packet.callers().truncated()).isTrue();
        assertThat(packet.callers().omittedCount()).isEqualTo(callers - FixContextReadModel.MAX_CALLERS);
        String lastKeptCaller = packet.callers().neighbors()
                .get(FixContextReadModel.MAX_CALLERS - 1).targetId();
        assertThat(packet.callers().followupHandle()).isEqualTo("callers@after=" + lastKeptCaller);

        assertThat(packet.callees().neighbors()).hasSize(FixContextReadModel.MAX_CALLEES);
        assertThat(packet.callees().truncated()).isTrue();
        assertThat(packet.callees().omittedCount()).isEqualTo(callees - FixContextReadModel.MAX_CALLEES);
        String lastKeptCallee = packet.callees().neighbors()
                .get(FixContextReadModel.MAX_CALLEES - 1).targetId();
        assertThat(packet.callees().followupHandle()).isEqualTo("callees@after=" + lastKeptCallee);

        // The two handles do NOT collide (different section prefix) even though both are truncated.
        assertThat(packet.callers().followupHandle())
                .isNotEqualTo(packet.callees().followupHandle());
        assertThat(packet.callers().followupHandle()).startsWith("callers@after=");
        assertThat(packet.callees().followupHandle()).startsWith("callees@after=");
    }

    @Test
    void fileListsAreEachCappedWithSectionDisambiguatedFollowupHandles() {
        int callees = FixContextReadModel.MAX_CHANGE_FILES + 6; // each callee in its own file → > cap files.
        int callers = FixContextReadModel.MAX_DONOTTOUCH_FILES + 3;

        FixContextFixtures.Builder builder = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "sub/Svc.java");
        for (int i = 0; i < callees; i++) {
            String id = String.format("java.method:com.example.Callee#d%03d()", i);
            builder.add(id, "java.method", "d" + i, String.format("likely/F%03d.java", i));
            builder.calls(SUBJECT, id, Confidence.EXACT, "exact-member", null);
        }
        for (int i = 0; i < callers; i++) {
            String id = String.format("java.method:com.example.Caller#c%03d()", i);
            builder.add(id, "java.method", "c" + i, String.format("dnt/G%03d.java", i));
            builder.calls(id, SUBJECT, Confidence.EXACT, "exact-member", null);
        }
        GraphSnapshot snapshot = builder.buildNoUnboundedScan();

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);

        // likelyChangeFiles = subject file + callee files → > cap; capped + disambiguated handle.
        assertThat(packet.likelyChangeFiles().paths()).hasSize(FixContextReadModel.MAX_CHANGE_FILES);
        assertThat(packet.likelyChangeFiles().truncated()).isTrue();
        String lastLikely = packet.likelyChangeFiles().paths()
                .get(FixContextReadModel.MAX_CHANGE_FILES - 1);
        assertThat(packet.likelyChangeFiles().followupHandle())
                .isEqualTo("likelyChangeFiles@after=" + lastLikely);

        // doNotTouchFiles = caller files → > cap; capped + disambiguated handle that does NOT collide.
        assertThat(packet.doNotTouchFiles().paths()).hasSize(FixContextReadModel.MAX_DONOTTOUCH_FILES);
        assertThat(packet.doNotTouchFiles().truncated()).isTrue();
        assertThat(packet.doNotTouchFiles().followupHandle()).startsWith("doNotTouchFiles@after=");
        assertThat(packet.doNotTouchFiles().followupHandle())
                .isNotEqualTo(packet.likelyChangeFiles().followupHandle());
    }

    @Test
    void pathologicalLongIdsAreTrimmedToStayWithinTheSerializedSizeCeilingWhileScalarsStayFull() throws Exception {
        String pad = "x".repeat(12_000);
        FixContextFixtures.Builder builder = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/Svc.java");
        // Many callees with very long ids; the count cap (50) alone leaves >>262KB, forcing the byte trim.
        int callees = FixContextReadModel.MAX_CALLEES;
        for (int i = 0; i < callees; i++) {
            String id = "java.method:com.example.Callee#d" + String.format("%03d", i) + pad + "()";
            builder.add(id, "java.method", "d" + i, "d/D.java");
            // INFERRED so the uncertainty scalar is non-zero and we can prove it stays full after the trim.
            builder.calls(SUBJECT, id, Confidence.INFERRED, "declaring-class-fallback", 2);
        }
        GraphSnapshot snapshot = builder.buildNoUnboundedScan();

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);

        byte[] serialized = json.writeValueAsBytes(packet);
        assertThat(serialized.length).isLessThanOrEqualTo(RESPONSE_SIZE_CEILING);
        // The byte-trim dropped callees → callees is truncated.
        assertThat(packet.callees().truncated()).isTrue();
        assertThat(packet.callees().neighbors().size()).isLessThan(callees);
        // Feature 167 PROMOTE (re-baselined): the BAND counts are FULL counts (computed before any list cap),
        // so inferredLinkCount reflects ALL original callees, NOT the trimmed packet list (headline stays full).
        assertThat(packet.uncertainty().inferredLinkCount()).isEqualTo(callees);
        assertThat(packet.uncertaintyBlock().inferredLinkCount()).isEqualTo(callees);
        // I-1 (167 remediation, re-baselined): the enumerated unpinnedCalls list is byte-trimmed under the
        // pathological 12KB ids, BUT the legacy unpinnedCallCount scalar reports the TRUE total (unpinnedTotal,
        // computed before any cap/byte-trim) so it never under-reports. All 50 callees are
        // declaring-class-fallback (candidateCount=2) → 50 unpinned; the list trims below that.
        assertThat(packet.uncertaintyBlock().unpinnedCalls().size()).isLessThan(callees);
        assertThat(packet.uncertaintyBlock().truncated()).isTrue();
        assertThat(packet.uncertaintyBlock().unpinnedTotal()).isEqualTo(callees);
        assertThat(packet.uncertainty().unpinnedCallCount()).isEqualTo(callees);
    }
}
