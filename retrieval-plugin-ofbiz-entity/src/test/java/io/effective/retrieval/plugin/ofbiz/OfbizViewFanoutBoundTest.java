package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** T043 (US2, FR-004/009/TQ-001) — >10 views → sampled=10, total=N, omitted=N-10. */
class OfbizViewFanoutBoundTest {

    @TempDir
    Path projectRoot;

    @Test
    void viewFanoutIsBudgetSampledAtTen() {
        int viewCount = 13;
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<entitymodel>\n");
        for (int i = 0; i < viewCount; i++) {
            xml.append("    <view-entity entity-name=\"View").append(i).append("\"/>\n");
        }
        xml.append("</entitymodel>\n");

        ExtractionContext context = OfbizFixture.at(projectRoot)
                .write("entitydef/entitymodel.xml", xml.toString())
                .extractionContext();

        new OfbizEntityModelExtractor().extract(projectRoot, context);

        DiagnosticSummary summary = context.diagnosticSummaries().stream()
                .filter(s -> "ofbiz.entity.view_entity_skipped".equals(s.code()))
                .findFirst().orElseThrow();
        assertThat(summary.sampledCount()).isEqualTo(10);
        assertThat(summary.totalCount()).isEqualTo(13);
        assertThat(summary.omittedCount()).isEqualTo(3);
    }
}
