package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T100 (TQ-003) — the exact detail-field shape of the link-phase diagnostics: reduced_precision
 * (sourceMethodId + targetTableId + line + linkType, WARN) and entity_not_modeled (entityName +
 * derivedTable + targetTableId, INFO).
 */
class OfbizDiagnosticDetailShapeTest {

    @TempDir
    Path projectRoot;

    @Test
    void reducedPrecisionAndEntityNotModeledCarryTheExpectedDetailFields() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .write("entitydef/entitymodel.xml", """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <entitymodel>
                            <entity entity-name="Anchor"/>
                        </entitymodel>
                        """)
                .writeJava("Salvage");
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        Diagnostic reduced = run.linkContext.diagnostics().stream()
                .filter(d -> "ofbiz.entity.reduced_precision".equals(d.code()))
                .findFirst().orElseThrow();
        assertThat(reduced.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(reduced.details()).containsKeys("sourcePath", "line", "sourceMethodId",
                "targetTableId", "linkType");
        assertThat(reduced.details()).containsEntry("targetTableId",
                "db.table:catalog=@missing;schema=@missing;table=u:INVENTORY");
        assertThat(reduced.details()).containsEntry("linkType", "reads");

        Diagnostic notModeled = run.linkContext.diagnostics().stream()
                .filter(d -> "ofbiz.entity.entity_not_modeled".equals(d.code()))
                .findFirst().orElseThrow();
        assertThat(notModeled.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(notModeled.details()).containsEntry("entityName", "Inventory");
        assertThat(notModeled.details()).containsEntry("derivedTable", "INVENTORY");
        assertThat(notModeled.details()).containsEntry("targetTableId",
                "db.table:catalog=@missing;schema=@missing;table=u:INVENTORY");
    }
}
