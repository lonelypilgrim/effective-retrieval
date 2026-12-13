package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** T064 (US3, FR-006a/SC-011) — store/storeAll/removeValue/removeAll → 0 edges, 0 diagnostics. */
class OfbizValueTakingSilenceTest {

    @TempDir
    Path projectRoot;

    @Test
    void valueTakingWritesAreHonestlySilent() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .writeJava("ValueTakingWrites");
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        assertThat(run.links).isEmpty();
        assertThat(run.linkContext.diagnostics()).isEmpty();
        assertThat(run.linkContext.diagnosticSummaries()).isEmpty();
    }
}
