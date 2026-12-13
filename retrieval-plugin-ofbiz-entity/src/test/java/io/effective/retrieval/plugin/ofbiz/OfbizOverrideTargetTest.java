package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T068 (US3, FR-008a/SC-012) — SalaryStep modeled table-name=SALARY_STEP_NEW + findOne("SalaryStep")
 * → edge target == SALARY_STEP_NEW (NOT SALARY_STEP), byte-identical to the node id.
 */
class OfbizOverrideTargetTest {

    @TempDir
    Path projectRoot;

    @Test
    void overrideAwareEdgeTargetsTheExplicitTableName() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .writeJava("OverrideTarget");
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        String expected = "db.table:catalog=@missing;schema=@missing;table=u:SALARY_STEP_NEW";
        Link reads = run.linksOfType("reads").stream()
                .filter(l -> l.sourceId().contains("OverrideTarget")).findFirst().orElseThrow();
        assertThat(reads.targetId()).isEqualTo(expected);
        // The derived SALARY_STEP must NOT appear as a target or a node.
        assertThat(run.links).noneMatch(l -> l.targetId().endsWith("u:SALARY_STEP"));
        assertThat(run.tables()).extracting(Artifact::id)
                .contains(expected)
                .doesNotContain("db.table:catalog=@missing;schema=@missing;table=u:SALARY_STEP");
    }
}
