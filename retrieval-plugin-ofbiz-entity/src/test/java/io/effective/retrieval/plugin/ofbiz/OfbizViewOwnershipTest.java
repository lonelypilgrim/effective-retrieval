package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.DiagnosticSummary;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T093 (US1, FR-004/FR-004a/SC-013) — cross-phase view_entity_skipped ownership. For a view declared
 * in entitymodel*.xml AND referenced by a Java from("<view>") call, the total view_entity_skipped
 * count for that distinct view-name stays exactly ONE across the run: the XML phase owns it; the Java
 * leg suppresses the mint/edge WITHOUT re-emitting. (T069 owns the "view call → 0 tables/edges + one
 * skip, NOT entity_not_modeled" behavior; T093 only guards the cross-phase double-count.)
 */
class OfbizViewOwnershipTest {

    @TempDir
    Path projectRoot;

    @Test
    void viewSkipIsCountedExactlyOnceAcrossBothPhases() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .write("entitydef/entitymodel.xml", """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <entitymodel>
                            <view-entity entity-name="OrderHeaderAndItems"/>
                        </entitymodel>
                        """)
                .writeJava("ViewCall");
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        // XML phase budgeted the view skip exactly once.
        List<DiagnosticSummary> xmlSkips = run.artifactContext.diagnosticSummaries().stream()
                .filter(s -> "ofbiz.entity.view_entity_skipped".equals(s.code())).toList();
        assertThat(xmlSkips).hasSize(1);
        assertThat(xmlSkips.getFirst().totalCount()).isEqualTo(1);

        // Link phase did NOT re-emit a second view_entity_skipped for the same view (no double-count).
        long linkSkipTotal = run.linkContext.diagnosticSummaries().stream()
                .filter(s -> "ofbiz.entity.view_entity_skipped".equals(s.code()))
                .mapToLong(DiagnosticSummary::totalCount).sum();
        long linkSkipBareTotal = run.linkContext.diagnostics().stream()
                .filter(d -> "ofbiz.entity.view_entity_skipped".equals(d.code())).count();
        assertThat(linkSkipTotal).isZero();
        assertThat(linkSkipBareTotal).isZero();
    }
}
