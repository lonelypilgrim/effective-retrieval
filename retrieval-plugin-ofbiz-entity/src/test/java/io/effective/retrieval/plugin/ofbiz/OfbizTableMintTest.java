package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** T041 (US2, FR-001/003/SC-001) — N physical entities → exactly N db.table with EXACT evidence. */
class OfbizTableMintTest {

    @TempDir
    Path projectRoot;

    @Test
    void mintsExactlyOneTablePerPhysicalEntityWithExactEvidence() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml");
        ExtractionContext context = fixture.extractionContext();

        List<Artifact> tables = new OfbizEntityModelExtractor().extract(projectRoot, context).stream()
                .filter(a -> "db.table".equals(a.kind()))
                .toList();

        // 4 physical <entity> (Party, OrderHeader, PartyRole, SalaryStep); the <view-entity> mints none.
        assertThat(tables).hasSize(4);
        assertThat(tables).extracting(Artifact::id).containsExactlyInAnyOrder(
                "db.table:catalog=@missing;schema=@missing;table=u:PARTY",
                "db.table:catalog=@missing;schema=@missing;table=u:ORDER_HEADER",
                "db.table:catalog=@missing;schema=@missing;table=u:PARTY_ROLE",
                "db.table:catalog=@missing;schema=@missing;table=u:SALARY_STEP_NEW");

        Artifact party = tables.stream()
                .filter(a -> a.id().endsWith("u:PARTY")).findFirst().orElseThrow();
        assertThat(party.kind()).isEqualTo("db.table");
        assertThat(party.module()).isEqualTo("root");
        assertThat(party.name()).isEqualTo("PARTY");
        assertThat(party.producer()).isEqualTo("ofbiz-entity");
        assertThat(party.fields()).containsEntry("tableProvenance", "ofbiz.entitymodel");
        assertThat(party.fields()).doesNotContainKey("versionBand");

        Evidence ev = party.evidence().getFirst();
        assertThat(ev.producer()).isEqualTo("ofbiz-entity");
        assertThat(ev.sourcePath()).isEqualTo("entitydef/entitymodel.xml");
        assertThat(ev.confidence()).isEqualTo(Confidence.EXACT);
        // 1-based <entity entity-name="Party"> element line in golden-entitymodel.xml.
        assertThat(ev.lineStart()).isEqualTo(4);
    }
}
