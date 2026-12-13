package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 086 — bounded read path (AC-010, FR-014): running against a {@code buildNoUnboundedScan()} snapshot
 * (a throwing {@code linksUnboundedScan} double) completes WITHOUT triggering the throw, proving the read
 * model uses only per-node {@code artifact}/{@code linksFrom}/{@code linksTo}.
 */
class FixContextReadModelBoundedPathTest {

    private final FixContextReadModel model = new FixContextReadModel();
    private static final String SUBJECT = "java.method:com.example.Svc#m()";

    @Test
    void assembleNeverCallsLinksUnboundedScanOnTheReadPath() {
        String type = "java.class:com.example.Svc";
        String caller = "java.method:com.example.A#a()";
        String callee = "java.method:com.example.B#b()";
        String test = "test.junit.method:com.example.SvcTest#m";
        String sibling = "java.method:com.example.SvcTest#m";

        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/Svc.java")
                .add(type, "java.class", "Svc", "a/Svc.java")
                .add(caller, "java.method", "a", "p/A.java")
                .add(callee, "java.method", "b", "q/B.java")
                .add(test, "test.junit.method", "m", "t/SvcTest.java")
                .add(sibling, "java.method", "m", "t/SvcTest.java")
                .declares(type, SUBJECT)
                .calls(caller, SUBJECT, Confidence.EXACT, "exact-member", null)
                .calls(SUBJECT, callee, Confidence.INFERRED, "declaring-class-fallback", 2)
                .sameMethodAs(test, sibling)
                .calls(sibling, SUBJECT, Confidence.EXACT, "exact-member", null)
                .buildNoUnboundedScan(); // throws AssertionError if linksUnboundedScan() is called.

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);

        // Completes (no AssertionError) and produces the OK packet.
        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
        assertThat(packet.callers().neighbors()).hasSize(2); // production caller + test sibling caller.
        assertThat(packet.callees().neighbors()).hasSize(1);
        assertThat(packet.coverage().entries()).hasSize(1); // the covering test via the sibling join.
    }
}
