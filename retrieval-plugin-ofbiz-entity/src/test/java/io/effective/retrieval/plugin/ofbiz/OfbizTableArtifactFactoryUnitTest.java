package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * T100 — pure-function unit coverage for OfbizTableArtifactFactory.tables: dedup-by-id, the EXACT-wins
 * confidence strengthen on modeled/salvage convergence (FR-005a), per-location merged evidence, the
 * tableProvenance field, and the absence of versionBand.
 */
class OfbizTableArtifactFactoryUnitTest {

    @Test
    void distinctNamesMintDistinctTables() {
        List<Artifact> tables = OfbizTableArtifactFactory.tables(List.of(
                new OfbizTableArtifactFactory.TableMint("PARTY", "Party", "a.xml", 1, Confidence.EXACT, "g"),
                new OfbizTableArtifactFactory.TableMint("ORDER_HEADER", "OrderHeader", "a.xml", 2,
                        Confidence.EXACT, "g")));
        assertThat(tables).extracting(Artifact::id).containsExactlyInAnyOrder(
                "db.table:catalog=@missing;schema=@missing;table=u:PARTY",
                "db.table:catalog=@missing;schema=@missing;table=u:ORDER_HEADER");
    }

    @Test
    void modeledAndSalvageConvergeToExactWithBothEvidenceLocations() {
        List<Artifact> tables = OfbizTableArtifactFactory.tables(List.of(
                // Salvage HEURISTIC arrives first, modeled EXACT second → strengthen to EXACT.
                new OfbizTableArtifactFactory.TableMint("INVENTORY", "Inventory", "Call.java", 9,
                        Confidence.HEURISTIC, "g"),
                new OfbizTableArtifactFactory.TableMint("INVENTORY", "Inventory", "entitymodel.xml", 3,
                        Confidence.EXACT, "g")));
        assertThat(tables).hasSize(1);
        Artifact inventory = tables.getFirst();
        // Every evidence carries the strengthened (EXACT) confidence.
        assertThat(inventory.evidence())
                .allSatisfy(e -> assertThat(e.confidence()).isEqualTo(Confidence.EXACT));
        // Both source locations are preserved.
        assertThat(inventory.evidence()).extracting(e -> e.sourcePath())
                .containsExactly("Call.java", "entitymodel.xml");
        assertThat(inventory.fields()).containsEntry("tableProvenance", "ofbiz.entitymodel");
        assertThat(inventory.fields()).doesNotContainKey("versionBand");
        assertThat(inventory.module()).isEqualTo("root");
        assertThat(inventory.producer()).isEqualTo("ofbiz-entity");
    }

    @Test
    void salvageOnlyMintStaysHeuristic() {
        List<Artifact> tables = OfbizTableArtifactFactory.tables(List.of(
                new OfbizTableArtifactFactory.TableMint("INVENTORY", "Inventory", "Call.java", 9,
                        Confidence.HEURISTIC, "g")));
        assertThat(tables).hasSize(1);
        assertThat(tables.getFirst().evidence().getFirst().confidence())
                .isEqualTo(Confidence.HEURISTIC);
    }
}
