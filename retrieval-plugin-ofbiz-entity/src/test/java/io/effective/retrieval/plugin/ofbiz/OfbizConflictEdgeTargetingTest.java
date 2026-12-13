package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T100 (FR-005/SC-016) — the Java leg of conflict resolution: a findOne("Party") over a conflicted
 * corpus targets the FIRST-WINS table id (PARTY_V2 from the lexicographically-smallest path), NOT the
 * losing PARTY, and the targeting is stable across repeated indexing runs.
 */
class OfbizConflictEdgeTargetingTest {

    @TempDir
    Path projectRoot;

    @Test
    void readEdgeTargetsTheFirstWinsConflictTable() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel-conflict-a.xml", "conflict-a/entitymodel.xml")
                .writeResource("golden-entitymodel-conflict-b.xml", "conflict-b/entitymodel.xml")
                .writeJava("DelegatorReads");

        String firstRunTarget = readPartyTarget(OfbizUs3Support.index(fixture, projectRoot));
        // The winner (conflict-a, table-name=PARTY_V2) is the edge target.
        assertThat(firstRunTarget)
                .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:PARTY_V2");

        // Stable across a repeated run (deterministic sorted-path resolution).
        String secondRunTarget = readPartyTarget(OfbizUs3Support.index(fixture, projectRoot));
        assertThat(secondRunTarget).isEqualTo(firstRunTarget);
    }

    private static String readPartyTarget(OfbizUs3Support run) {
        Link reads = run.linksOfType("reads").stream()
                .filter(l -> l.sourceId().contains("DelegatorReads")).findFirst().orElseThrow();
        return reads.targetId();
    }
}
