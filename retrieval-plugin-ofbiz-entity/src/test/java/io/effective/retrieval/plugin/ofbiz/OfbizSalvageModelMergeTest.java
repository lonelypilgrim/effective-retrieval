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
 * T067 (US3, FR-005a/SC-010) — a SINGLE run over ONE corpus with BOTH <entity Inventory> AND
 * findOne("Inventory") → SAME single id, ARTIFACT confidence EXACT (modeled wins), the reads edge
 * stays HEURISTIC.
 */
class OfbizSalvageModelMergeTest {

    @TempDir
    Path projectRoot;

    @Test
    void modeledAndSalvageConvergeToExactNodeWithHeuristicEdge() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .write("entitydef/entitymodel.xml", """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <entitymodel>
                            <entity entity-name="Inventory">
                                <field name="inventoryId" type="id"/>
                            </entity>
                        </entitymodel>
                        """)
                .writeJava("Salvage");
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        String inventoryId = "db.table:catalog=@missing;schema=@missing;table=u:INVENTORY";

        List<Artifact> inventory = run.tables().stream()
                .filter(a -> a.id().equals(inventoryId)).toList();
        assertThat(inventory).hasSize(1);
        // FR-005a: the node confidence is EXACT (modeled wins on convergence within the run).
        assertThat(inventory.getFirst().evidence())
                .allSatisfy(e -> assertThat(e.confidence()).isEqualTo(Confidence.EXACT));

        // The edge stays HEURISTIC (runtime-string name + heuristic receiver typing).
        Link reads = run.linksOfType("reads").stream()
                .filter(l -> l.targetId().equals(inventoryId)).findFirst().orElseThrow();
        assertThat(reads.confidence()).isEqualTo(Confidence.HEURISTIC);

        // Modeled now → NO entity_not_modeled diagnostic.
        assertThat(run.summary("ofbiz.entity.entity_not_modeled")).isEmpty();
    }
}
