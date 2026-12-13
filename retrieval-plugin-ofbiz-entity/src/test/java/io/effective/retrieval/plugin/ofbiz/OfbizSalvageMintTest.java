package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T066 (US3, FR-008/008a/SC-010/SC-014) — findOne("Inventory") absent from XML → one HEURISTIC
 * INVENTORY db.table + one HEURISTIC reads edge + one entity_not_modeled INFO; two call sites for
 * the SAME entity → still exactly ONE diagnostic (per-entity dedupe).
 */
class OfbizSalvageMintTest {

    @TempDir
    Path projectRoot;

    @Test
    void unmodeledEntitySalvageMintsNodeEdgeAndOneDiagnostic() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .writeJava("Salvage");
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        String inventoryId = "db.table:catalog=@missing;schema=@missing;table=u:INVENTORY";

        Artifact inventory = run.tables().stream()
                .filter(a -> a.id().equals(inventoryId)).findFirst().orElseThrow();
        assertThat(inventory.evidence().getFirst().confidence()).isEqualTo(Confidence.HEURISTIC);

        // Two call sites for Inventory → two reads edges (one per call site), both targeting INVENTORY.
        var readEdges = run.linksOfType("reads").stream()
                .filter(l -> l.targetId().equals(inventoryId)).toList();
        assertThat(readEdges).hasSize(2);
        for (Link link : readEdges) {
            assertThat(link.confidence()).isEqualTo(Confidence.HEURISTIC);
        }

        // entity_not_modeled deduped per distinct entity-name → exactly ONE for Inventory.
        assertThat(run.summary("ofbiz.entity.entity_not_modeled")).hasSize(1);
        assertThat(run.summary("ofbiz.entity.entity_not_modeled").getFirst().totalCount()).isEqualTo(1);
    }
}
