package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** T042 (US2, FR-004/SC-004) — a single <view-entity> → 0 db.table + one view_entity_skipped. */
class OfbizViewSkipTest {

    @TempDir
    Path projectRoot;

    @Test
    void viewEntityMintsNoTableAndOneSkipDiagnostic() {
        ExtractionContext context = OfbizFixture.at(projectRoot)
                .write("entitydef/entitymodel.xml", """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <entitymodel>
                            <view-entity entity-name="OrderHeaderAndItems">
                                <member-entity entity-alias="OH" entity-name="OrderHeader"/>
                            </view-entity>
                        </entitymodel>
                        """)
                .extractionContext();

        List<Artifact> tables = new OfbizEntityModelExtractor().extract(projectRoot, context).stream()
                .filter(a -> "db.table".equals(a.kind()))
                .toList();
        assertThat(tables).isEmpty();

        List<DiagnosticSummary> skips = context.diagnosticSummaries().stream()
                .filter(s -> "ofbiz.entity.view_entity_skipped".equals(s.code()))
                .toList();
        assertThat(skips).hasSize(1);
        assertThat(skips.getFirst().totalCount()).isEqualTo(1);
        assertThat(skips.getFirst().sampledCount()).isEqualTo(1);
        assertThat(skips.getFirst().omittedCount()).isZero();
    }
}
