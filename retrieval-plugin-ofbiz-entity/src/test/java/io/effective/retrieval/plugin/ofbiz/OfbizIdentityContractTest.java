package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T092 (US1, RC-005/INV-1) — every minted edge target id matches a minted db.table id (no dangling),
 * byte-identical to the SQL/JPA db.table:catalog=@missing;schema=@missing;table=u:<UPPER> format.
 */
class OfbizIdentityContractTest {

    @TempDir
    Path projectRoot;

    @Test
    void everyEdgeTargetIsAMintedTableInTheCanonicalFormat() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .writeJava("DelegatorReads")
                .writeJava("DelegatorWrites")
                .writeJava("Salvage")
                .writeJava("OverrideTarget");
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        Set<String> nodeIds = run.tables().stream().map(Artifact::id).collect(Collectors.toSet());
        assertThat(run.links).isNotEmpty();
        for (Link edge : run.links) {
            assertThat(edge.targetId()).matches(
                    "db\\.table:catalog=@missing;schema=@missing;table=u:[A-Z0-9_]+");
            assertThat(nodeIds).contains(edge.targetId());
        }
    }
}
