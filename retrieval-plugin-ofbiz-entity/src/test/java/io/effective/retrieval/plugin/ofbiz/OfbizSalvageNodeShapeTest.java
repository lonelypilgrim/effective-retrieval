package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T100 — the salvage-only db.table node shape: HEURISTIC confidence, name/qualifiedName = the derived
 * physical name, sourceLocation = the call-site .java path, the tableProvenance hint, and no
 * versionBand. (Modeled-node shape is covered by T041; this pins the SALVAGE node.)
 */
class OfbizSalvageNodeShapeTest {

    @TempDir
    Path projectRoot;

    @Test
    void salvageNodeCarriesHeuristicConfidenceAndCallSiteLocation() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .write("entitydef/entitymodel.xml", """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <entitymodel>
                            <entity entity-name="Anchor"/>
                        </entitymodel>
                        """)
                .writeJava("Salvage");
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        Artifact inventory = run.tables().stream()
                .filter(a -> a.id().endsWith("u:INVENTORY")).findFirst().orElseThrow();
        assertThat(inventory.name()).isEqualTo("INVENTORY");
        assertThat(inventory.qualifiedName()).isEqualTo("INVENTORY");
        assertThat(inventory.module()).isEqualTo("root");
        assertThat(inventory.producer()).isEqualTo("ofbiz-entity");
        assertThat(inventory.sourceLocation())
                .isEqualTo("src/main/java/com/example/dao/Salvage.java");
        assertThat(inventory.fields()).containsEntry("tableProvenance", "ofbiz.entitymodel");
        assertThat(inventory.fields()).doesNotContainKey("versionBand");
        assertThat(inventory.evidence())
                .allSatisfy(e -> assertThat(e.confidence()).isEqualTo(Confidence.HEURISTIC));
    }
}
