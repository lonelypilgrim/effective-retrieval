package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T100 — the artifact-phase salvage pre-scan suppresses a known-view literal: a Java
 * {@code from("<knownView>")} call mints NO salvage db.table node (the view is not a physical table),
 * and an EntityQuery non-literal {@code from(var)} mints no node and is reported as unresolved by the
 * link phase.
 */
class OfbizPreScanViewSuppressionTest {

    @TempDir
    Path projectRoot;

    @Test
    void knownViewLiteralMintsNoSalvageNode() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .write("entitydef/entitymodel.xml", """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <entitymodel>
                            <entity entity-name="Party"/>
                            <view-entity entity-name="OrderHeaderAndItems"/>
                        </entitymodel>
                        """)
                .writeJava("ViewCall");
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        // Only PARTY exists as a node; the view call minted no ORDER_HEADER_AND_ITEMS salvage node.
        assertThat(run.tables()).extracting(Artifact::id)
                .containsExactly("db.table:catalog=@missing;schema=@missing;table=u:PARTY");
        assertThat(run.tables()).extracting(Artifact::id)
                .doesNotContain("db.table:catalog=@missing;schema=@missing;table=u:ORDER_HEADER_AND_ITEMS");
    }

    @Test
    void entityQueryNonLiteralFromIsReportedUnresolved() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .writeJava("NonLiteral");
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        assertThat(run.links).isEmpty();
        assertThat(run.summary("ofbiz.entity.unresolved_entity_name").getFirst().totalCount())
                .isEqualTo(1);
    }
}
