package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** T065 (US3, FR-006/TQ-001) — getRelatedOne(...) → 0 edges, 0 diagnostics (relation name, not entity). */
class OfbizGetRelatedExclusionTest {

    @TempDir
    Path projectRoot;

    @Test
    void getRelatedFamilyIsExcluded() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .writeJava("GetRelated");
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        assertThat(run.links).isEmpty();
        assertThat(run.linkContext.diagnostics()).isEmpty();
        assertThat(run.linkContext.diagnosticSummaries()).isEmpty();
    }
}
