package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 504 (T010). OFBiz entitymodel {@code db.table} sites are the nearest-line class: one
 * line {@code [S, S]} at the corrected start, {@code PARTIAL_LINE} unchanged. Ids, link targets
 * and diagnostic lines do not move. A file whose DTD declares a markup entity (FR-010) keeps
 * exactly the merge base's lines, including the coordinate-collision shape: a processing
 * instruction whose {@code >} lands where the entity-born element's reported column maps.
 */
class OfbizStartTagLineTest {

    private static final String MAIN = "entitydef/entitymodel.xml";
    private static final String GHOST = "entitydef/entitymodel-ghost.xml";

    @TempDir
    Path projectRoot;

    @Test
    void entitySitesStartOnTheOpeningLineAndAMarkupEntityFileKeepsTheMergeBaseLines() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .write(MAIN, """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <entitymodel>
                          <entity entity-name="OrderHeader" package-name="org.acme.order"/>
                          <entity
                              entity-name="SalaryStep"
                              table-name="SALARY_STEP_NEW"
                              package-name="org.acme.hr">
                            <field name="salaryStepSeqId" type="id"/>
                          </entity>
                          <view-entity
                              entity-name="OrderView"
                              package-name="org.acme.order">
                          </view-entity>
                          <entity
                              entity-name="Clock" table-name="ACME_CLOCK_A"/>
                        </entitymodel>
                        """)
                .write(GHOST, "<?p abcdefghijklmnopqrs?>\n"
                        + "<!DOCTYPE entitymodel [<!ENTITY e \"<entity entity-name='Ghost'/>\">]>\n"
                        + "<entitymodel>&e;\n"
                        + "  <entity\n"
                        + "      entity-name=\"Clock\" table-name=\"ACME_CLOCK_B\"/>\n"
                        + "</entitymodel>\n")
                .write("src/main/java/com/acme/dao/AcmeCalls.java", """
                        package com.acme.dao;

                        import org.apache.ofbiz.entity.Delegator;
                        import org.apache.ofbiz.entity.util.EntityQuery;

                        public class AcmeCalls {
                            private final Delegator delegator;

                            public AcmeCalls(Delegator delegator) {
                                this.delegator = delegator;
                            }

                            public Object step() {
                                return delegator.findOne("SalaryStep", false, "salaryStepSeqId", "1");
                            }

                            public Object view() throws Exception {
                                return EntityQuery.use(delegator).from("OrderView").queryList();
                            }

                            public Object clock() {
                                return delegator.findOne("Clock", false, "clockId", "1");
                            }
                        }
                        """);

        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        Map<String, String> tables = new TreeMap<>();
        for (Artifact table : run.tables()) {
            List<String> sites = new ArrayList<>();
            table.evidence().forEach(e -> sites.add(
                    e.sourcePath() + " [" + e.lineStart() + "," + e.lineEnd() + "] " + e.precision()));
            tables.put(table.id(), String.join(" | ", sites));
        }
        String t = "db.table:catalog=@missing;schema=@missing;table=u:";
        assertThat(tables).containsExactlyInAnyOrderEntriesOf(Map.of(
                t + "ORDER_HEADER", MAIN + " [3,3] PARTIAL_LINE",
                // Multi-line start tags: the '<' line (the merge base cited the '>' line, 7 and 15).
                t + "SALARY_STEP_NEW", MAIN + " [4,4] PARTIAL_LINE",
                t + "ACME_CLOCK_A", MAIN + " [14,14] PARTIAL_LINE",
                // FR-010: the ghost file declares a markup entity, so its lines are the merge base's,
                // including the entity-born Ghost, which StAX reports at the PI's position (line 1).
                t + "GHOST", GHOST + " [1,1] PARTIAL_LINE",
                t + "ACME_CLOCK_B", GHOST + " [5,5] PARTIAL_LINE"));

        Map<String, String> reads = new TreeMap<>();
        for (Link link : run.linksOfType("reads")) {
            reads.put(link.sourceId(), link.targetId());
        }
        assertThat(reads).containsExactlyInAnyOrderEntriesOf(Map.of(
                "java.method:com.acme.dao.AcmeCalls#step()", t + "SALARY_STEP_NEW",
                "java.method:com.acme.dao.AcmeCalls#clock()", t + "ACME_CLOCK_B"));

        // Diagnostics keep the start tag's last line, as ids do (merge-base values).
        Map<String, Map<String, Object>> diagnostics = new LinkedHashMap<>();
        for (Diagnostic d : run.artifactContext.diagnostics()) {
            if (d.code().equals(OfbizRetrievalPlugin.DIAG_VIEW_ENTITY_SKIPPED)
                    || d.code().equals(OfbizRetrievalPlugin.DIAG_ENTITY_NAME_CONFLICT)) {
                diagnostics.put(d.code(), d.details());
            }
        }
        assertThat(diagnostics.get(OfbizRetrievalPlugin.DIAG_VIEW_ENTITY_SKIPPED)).containsEntry("line", 12);
        assertThat(diagnostics.get(OfbizRetrievalPlugin.DIAG_ENTITY_NAME_CONFLICT))
                .containsEntry("winningPath", GHOST).containsEntry("winningLine", 5)
                .containsEntry("losingPath", MAIN).containsEntry("losingLine", 15);
    }

    /**
     * T010 / T024 fold (FR-010): a {@code table-name} override and a view, each declared only through
     * a markup entity and each referenced from Java, give exactly the merge base's table ids, lines and
     * link targets. Values measured on {@code db7f2a7f6}.
     */
    @Test
    void entityDeclaredTableOverrideAndViewKeepTheMergeBaseTablesAndTargets() {
        String ghost2 = "entitydef/entitymodel-entities.xml";
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .write(ghost2, "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<!DOCTYPE entitymodel [\n"
                        + "  <!ENTITY t \"<entity entity-name='Shift' table-name='ACME_SHIFT_X' package-name='org.acme.hr'/>\">\n"
                        + "  <!ENTITY v \"<view-entity entity-name='ShiftView' package-name='org.acme.hr'/>\">\n"
                        + "]>\n"
                        + "<entitymodel>\n"
                        + "  &t;\n"
                        + "  &v;\n"
                        + "  <entity\n"
                        + "      entity-name=\"Roster\" table-name=\"ACME_ROSTER\"/>\n"
                        + "</entitymodel>\n")
                .write("src/main/java/com/acme/dao/ShiftCalls.java", """
                        package com.acme.dao;

                        import org.apache.ofbiz.entity.Delegator;
                        import org.apache.ofbiz.entity.util.EntityQuery;

                        public class ShiftCalls {
                            private final Delegator delegator;

                            public ShiftCalls(Delegator delegator) {
                                this.delegator = delegator;
                            }

                            public Object shift() {
                                return delegator.findOne("Shift", false, "shiftId", "1");
                            }

                            public Object view() throws Exception {
                                return EntityQuery.use(delegator).from("ShiftView").queryList();
                            }

                            public Object roster() {
                                return delegator.findOne("Roster", false, "rosterId", "1");
                            }
                        }
                        """);

        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        Map<String, String> tables = new TreeMap<>();
        for (Artifact table : run.tables()) {
            List<String> sites = new ArrayList<>();
            table.evidence().forEach(e -> sites.add(
                    e.sourcePath() + " [" + e.lineStart() + "," + e.lineEnd() + "] " + e.precision()));
            tables.put(table.id(), String.join(" | ", sites));
        }
        Map<String, String> reads = new TreeMap<>();
        for (Link link : run.linksOfType("reads")) {
            reads.put(link.sourceId(), link.targetId());
        }
        String t = "db.table:catalog=@missing;schema=@missing;table=u:";
        assertThat(tables).containsExactlyInAnyOrderEntriesOf(Map.of(
                t + "ACME_SHIFT_X", ghost2 + " [1,1] PARTIAL_LINE",
                t + "ACME_ROSTER", ghost2 + " [10,10] PARTIAL_LINE"));
        assertThat(reads).containsExactlyInAnyOrderEntriesOf(Map.of(
                "java.method:com.acme.dao.ShiftCalls#shift()", t + "ACME_SHIFT_X",
                "java.method:com.acme.dao.ShiftCalls#roster()", t + "ACME_ROSTER"));
    }
}
