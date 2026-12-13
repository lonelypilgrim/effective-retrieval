package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T100 — a single combined corpus exercising every leg at once (modeled read + override write +
 * salvage + view-call + non-literal + value-taking) and asserting the EXACT cross-cutting totals:
 * node set, edge set with endpoints/confidence, and each diagnostic summary count. This is the
 * end-to-end shape oracle for the plugin's two-phase contract.
 */
class OfbizCombinedCorpusIntegrationTest {

    @TempDir
    Path projectRoot;

    @Test
    void allLegsProduceTheExpectedNodesEdgesAndDiagnostics() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .write("entitydef/entitymodel.xml", """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <entitymodel>
                            <entity entity-name="Party"/>
                            <entity entity-name="SalaryStep" table-name="SALARY_STEP_NEW"/>
                            <view-entity entity-name="OrderHeaderAndItems"/>
                        </entitymodel>
                        """)
                .write("src/main/java/com/example/Mixed.java", """
                        package com.example;
                        import org.apache.ofbiz.entity.Delegator;
                        import org.apache.ofbiz.entity.GenericValue;
                        import org.apache.ofbiz.entity.util.EntityQuery;
                        public class Mixed {
                            private final Delegator delegator;
                            Mixed(Delegator delegator) { this.delegator = delegator; }
                            Object readModeled() { return delegator.findOne("Party", false); }
                            void writeOverride() { delegator.create("SalaryStep", "x", "1"); }
                            Object salvage() { return delegator.findOne("Inventory", false); }
                            Object viewCall() throws Exception {
                                return EntityQuery.use(delegator).from("OrderHeaderAndItems").queryList();
                            }
                            Object nonLiteral(String n) { return delegator.findOne(n, false); }
                            void valueTaking(GenericValue gv) throws Exception { delegator.store(gv); }
                        }
                        """);
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        // Nodes: PARTY (EXACT), SALARY_STEP_NEW (EXACT), INVENTORY (HEURISTIC salvage). NOT the view.
        assertThat(run.tables()).extracting(Artifact::id).containsExactlyInAnyOrder(
                "db.table:catalog=@missing;schema=@missing;table=u:PARTY",
                "db.table:catalog=@missing;schema=@missing;table=u:SALARY_STEP_NEW",
                "db.table:catalog=@missing;schema=@missing;table=u:INVENTORY");

        // Edges: read Party, write SalaryStep(->SALARY_STEP_NEW), read Inventory(salvage). The view
        // call, the non-literal, and the value-taking write produce NO edges.
        assertThat(run.linksOfType("reads")).hasSize(2);
        assertThat(run.linksOfType("writes")).hasSize(1);
        Link writeStep = run.linksOfType("writes").getFirst();
        assertThat(writeStep.targetId())
                .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:SALARY_STEP_NEW");
        assertThat(run.links).allSatisfy(l -> assertThat(l.confidence()).isEqualTo(Confidence.HEURISTIC));

        // No dangling.
        List<String> nodeIds = run.tables().stream().map(Artifact::id).toList();
        assertThat(run.links).allSatisfy(l -> assertThat(nodeIds).contains(l.targetId()));

        // Diagnostics: exactly one entity_not_modeled (Inventory), one unresolved (the variable),
        // one reduced_precision per HEURISTIC edge (3 total). The view-skip is owned by the XML phase.
        assertThat(run.summary("ofbiz.entity.entity_not_modeled").getFirst().totalCount()).isEqualTo(1);
        assertThat(run.summary("ofbiz.entity.unresolved_entity_name").getFirst().totalCount()).isEqualTo(1);
        assertThat(run.summary("ofbiz.entity.reduced_precision").getFirst().totalCount()).isEqualTo(3);
        // The Java leg did NOT re-emit a view skip (XML phase owns it).
        assertThat(run.summary("ofbiz.entity.view_entity_skipped")).isEmpty();
        // The XML phase emitted exactly one view skip.
        assertThat(run.artifactContext.diagnosticSummaries())
                .anyMatch(s -> "ofbiz.entity.view_entity_skipped".equals(s.code())
                        && s.totalCount() == 1);
    }
}
