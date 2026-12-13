package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T062 (US3, FR-006/SC-003) — from(variable) → 0 edges + budgeted unresolved_entity_name
 * (targetEmitted=false, total=1); overflow (>10) → sampled=10, exact total, exact omitted.
 */
class OfbizNonLiteralSkipTest {

    @TempDir
    Path projectRoot;

    @Test
    void nonLiteralEntityNameYieldsNoEdgeAndOneUnresolvedDiagnostic() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .writeJava("NonLiteral");
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        assertThat(run.links).isEmpty();
        List<DiagnosticSummary> summaries = run.summary("ofbiz.entity.unresolved_entity_name");
        assertThat(summaries).hasSize(1);
        assertThat(summaries.getFirst().totalCount()).isEqualTo(1);
        assertThat(summaries.getFirst().sampledCount()).isEqualTo(1);
        assertThat(summaries.getFirst().omittedCount()).isZero();

        Diagnostic sampled = run.linkContext.diagnostics().stream()
                .filter(d -> "ofbiz.entity.unresolved_entity_name".equals(d.code()))
                .findFirst().orElseThrow();
        assertThat(sampled.details()).containsEntry("targetEmitted", false);
    }

    @Test
    void overflowNonLiteralIsBudgetSampledAtTen() {
        StringBuilder src = new StringBuilder("""
                package com.example.dao;
                import org.apache.ofbiz.entity.Delegator;
                import org.apache.ofbiz.entity.util.EntityQuery;
                public class ManyNonLiteral {
                    private final Delegator delegator;
                    ManyNonLiteral(Delegator delegator) { this.delegator = delegator; }
                    void run(String name) throws Exception {
                """);
        for (int i = 0; i < 13; i++) {
            src.append("        EntityQuery.use(delegator).from(name).queryOne();\n");
        }
        src.append("    }\n}\n");

        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .write("src/main/java/com/example/dao/ManyNonLiteral.java", src.toString());
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        assertThat(run.links).isEmpty();
        DiagnosticSummary summary = run.summary("ofbiz.entity.unresolved_entity_name").getFirst();
        assertThat(summary.sampledCount()).isEqualTo(10);
        assertThat(summary.totalCount()).isEqualTo(13);
        assertThat(summary.omittedCount()).isEqualTo(3);
    }
}
