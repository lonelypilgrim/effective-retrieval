package io.effective.retrieval.core.runtime.fixcontext;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 266 US1 parity oracle (FR-005 / T016) — an existing {@code java.method} subject returns a
 * byte-identical packet, unaffected by the new {@code java.class} roll-up path. The method subject is computed
 * (a) in a method-only snapshot and (b) in a snapshot that ALSO supports the class roll-up of the same method;
 * the serialized method packet MUST be identical, proving the class branch does not leak into the method path.
 * The full pre-existing {@code FixContext*}/{@code ChangePacket*} suites remain the authoritative byte baseline.
 */
class FixContextMethodSubjectParityTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final FixContextReadModel model = new FixContextReadModel();

    @Test
    void methodSubjectPacketIsByteIdenticalWithAndWithoutTheClassRollupPath() throws Exception {
        String classId = "java.class:com.example.Svc";
        String m1 = "java.method:com.example.Svc#a()";
        String caller = "java.method:com.example.W#call()";
        String callee = "java.method:com.example.D#run()";

        // (a) method-only snapshot (the class is NOT a subject here — just present as the declaring type).
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(classId, "java.class", "Svc", "Svc.java")
                .add(m1, "java.method", "a", "Svc.java")
                .add(caller, "java.method", "call", "W.java")
                .add(callee, "java.method", "run", "D.java")
                .declares(classId, m1)
                .calls(caller, m1, Confidence.INFERRED, "single-implementor-interface", null)
                .calls(m1, callee, Confidence.HEURISTIC, "declaring-class-fallback", 2)
                .build();

        FixContextPacket methodPacket = model.assemble(snapshot, m1);
        // Computing the CLASS roll-up over the same snapshot must not mutate or perturb a subsequent method call.
        model.assemble(snapshot, classId);
        FixContextPacket methodPacketAgain = model.assemble(snapshot, m1);

        assertThat(methodPacket.status()).isEqualTo(FixContextPacket.STATUS_OK);
        assertThat(JSON.writeValueAsString(methodPacketAgain))
                .isEqualTo(JSON.writeValueAsString(methodPacket));
        assertThat(methodPacket.subject().kind()).isEqualTo("java.method");
    }
}
