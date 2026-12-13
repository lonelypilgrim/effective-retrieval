package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** T063 (US3, FR-007/SC-003.3) — non-delegator receiver → 0 edges, 0 diagnostics (exact zeros). */
class OfbizReceiverGateTest {

    @TempDir
    Path projectRoot;

    @Test
    void nonDelegatorReceiverProducesNoEdgeAndNoDiagnostic() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .writeJava("NonDelegatorReceiver");
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        assertThat(run.links).isEmpty();
        // No ofbiz.entity.* diagnostic from the Java side for a non-delegator receiver.
        assertThat(run.linkContext.diagnostics()).isEmpty();
        assertThat(run.linkContext.diagnosticSummaries()).isEmpty();
    }
}
