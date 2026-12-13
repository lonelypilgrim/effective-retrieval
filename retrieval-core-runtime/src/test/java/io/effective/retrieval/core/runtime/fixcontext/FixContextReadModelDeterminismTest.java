package io.effective.retrieval.core.runtime.fixcontext;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 086 — determinism (AC-009, FR-013): building the SAME fixture artifacts/links in two DIFFERENT
 * insertion orders yields two {@code equals} {@link FixContextPacket}s that serialize byte-identically.
 */
class FixContextReadModelDeterminismTest {

    private final FixContextReadModel model = new FixContextReadModel();
    private final ObjectMapper json = new ObjectMapper();

    private static final String SUBJECT = "java.method:com.example.Svc#m()";
    private static final String TYPE = "java.class:com.example.Svc";
    private static final String CALLER_A = "java.method:com.example.A#a()";
    private static final String CALLER_B = "java.method:com.example.B#b()";
    private static final String CALLEE_X = "java.method:com.example.X#x()";
    private static final String CALLEE_Y = "java.method:com.example.Y#y()";

    @Test
    void twoInsertionOrdersProduceEqualAndByteIdenticalPackets() throws Exception {
        GraphSnapshot orderOne = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/Svc.java")
                .add(TYPE, "java.class", "Svc", "a/Svc.java")
                .add(CALLER_A, "java.method", "a", "p/A.java")
                .add(CALLER_B, "java.method", "b", "q/B.java")
                .add(CALLEE_X, "java.method", "x", "r/X.java")
                .add(CALLEE_Y, "java.method", "y", "s/Y.java")
                .declares(TYPE, SUBJECT)
                .calls(CALLER_A, SUBJECT, Confidence.EXACT, "exact-member", null)
                .calls(CALLER_B, SUBJECT, Confidence.INFERRED, "single-implementor-interface", null)
                .calls(SUBJECT, CALLEE_X, Confidence.INFERRED, "declaring-class-fallback", 4)
                .calls(SUBJECT, CALLEE_Y, Confidence.EXACT, "exact-member", null)
                .build();

        // Reversed insertion order of artifacts AND links.
        GraphSnapshot orderTwo = FixContextFixtures.builder()
                .add(CALLEE_Y, "java.method", "y", "s/Y.java")
                .add(CALLEE_X, "java.method", "x", "r/X.java")
                .add(CALLER_B, "java.method", "b", "q/B.java")
                .add(CALLER_A, "java.method", "a", "p/A.java")
                .add(TYPE, "java.class", "Svc", "a/Svc.java")
                .add(SUBJECT, "java.method", "m", "a/Svc.java")
                .calls(SUBJECT, CALLEE_Y, Confidence.EXACT, "exact-member", null)
                .calls(SUBJECT, CALLEE_X, Confidence.INFERRED, "declaring-class-fallback", 4)
                .calls(CALLER_B, SUBJECT, Confidence.INFERRED, "single-implementor-interface", null)
                .calls(CALLER_A, SUBJECT, Confidence.EXACT, "exact-member", null)
                .declares(TYPE, SUBJECT)
                .build();

        FixContextPacket one = model.assemble(orderOne, SUBJECT);
        FixContextPacket two = model.assemble(orderTwo, SUBJECT);

        assertThat(one).isEqualTo(two);
        assertThat(json.writeValueAsBytes(one)).isEqualTo(json.writeValueAsBytes(two));
    }

    @Test
    void truncationIsDeterministicAcrossInsertionOrdersIncludingTheFollowupHandle() throws Exception {
        int callers = FixContextReadModel.MAX_CALLERS + 5;

        FixContextFixtures.Builder forward = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/Svc.java");
        for (int i = 0; i < callers; i++) {
            String id = String.format("java.method:com.example.C#c%03d()", i);
            forward.add(id, "java.method", "c" + i, "c/C.java");
            forward.calls(id, SUBJECT, Confidence.EXACT, "exact-member", null);
        }

        FixContextFixtures.Builder reverse = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/Svc.java");
        for (int i = callers - 1; i >= 0; i--) {
            String id = String.format("java.method:com.example.C#c%03d()", i);
            reverse.add(id, "java.method", "c" + i, "c/C.java");
            reverse.calls(id, SUBJECT, Confidence.EXACT, "exact-member", null);
        }

        FixContextPacket a = model.assemble(forward.build(), SUBJECT);
        FixContextPacket b = model.assemble(reverse.build(), SUBJECT);

        // Same capped set, same omittedCount, same deterministic followup handle regardless of insert order.
        assertThat(a.callers()).isEqualTo(b.callers());
        assertThat(a.callers().truncated()).isTrue();
        assertThat(a.callers().followupHandle()).isEqualTo(b.callers().followupHandle());
        assertThat(json.writeValueAsBytes(a)).isEqualTo(json.writeValueAsBytes(b));
    }
}
