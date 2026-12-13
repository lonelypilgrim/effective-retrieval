package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T072 (US3, INV-1 oracle / research D3) — the artifact-phase pre-scan salvage db.table ids ==
 * the link-phase edge target ids for EVERY literal call site (node-id == edge-target-id), exercising
 * the pre-scan MINT path (not a link-only assertion). Guards INV-1 (no dangling).
 */
class OfbizPreScanLinkParityTest {

    @TempDir
    Path projectRoot;

    @Test
    void preScanSalvageNodeIdsEqualLinkEdgeTargetIds() {
        // A corpus with an activating entitymodel + salvage (Inventory) + override (SalaryStep) +
        // modeled (Party) literal call sites.
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .writeJava("DelegatorReads")
                .writeJava("Salvage")
                .writeJava("OverrideTarget");
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        // Every reads/writes edge target id must be a minted db.table node id (no dangling).
        Set<String> nodeIds = run.tables().stream().map(Artifact::id).collect(Collectors.toSet());
        List<Link> edges = run.links;
        assertThat(edges).isNotEmpty();
        for (Link edge : edges) {
            assertThat(nodeIds).contains(edge.targetId());
        }

        // And the salvage MINT path produced the INVENTORY node (exercised by the pre-scan), whose id
        // is byte-identical to the salvage edge target.
        String inventoryId = "db.table:catalog=@missing;schema=@missing;table=u:INVENTORY";
        assertThat(nodeIds).contains(inventoryId);
        assertThat(edges).anyMatch(e -> e.targetId().equals(inventoryId));
    }
}
