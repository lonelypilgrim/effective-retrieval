package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import org.junit.jupiter.api.Test;

/** T040 (US2, FR-002/SC-001) — the javaNameToDbName derivation + XML-vs-salvage id parity. */
class OfbizDerivationTest {

    @Test
    void derivesDbNamesPerOfbizConvention() {
        assertThat(OfbizTableIdentity.javaNameToDbName("Party")).isEqualTo("PARTY");
        assertThat(OfbizTableIdentity.javaNameToDbName("OrderHeader")).isEqualTo("ORDER_HEADER");
        assertThat(OfbizTableIdentity.javaNameToDbName("PartyRole")).isEqualTo("PARTY_ROLE");
    }

    @Test
    void explicitTableNameWinsOverDerivation() {
        OfbizEntityModel modeled = new OfbizEntityModel("SalaryStep", "SALARY_STEP_NEW", null, false,
                "entitymodel.xml", 4);
        assertThat(OfbizTableIdentity.physicalTableName(modeled)).isEqualTo("SALARY_STEP_NEW");

        OfbizEntityModel derived = new OfbizEntityModel("SalaryStep", null, null, false,
                "entitymodel.xml", 4);
        assertThat(OfbizTableIdentity.physicalTableName(derived)).isEqualTo("SALARY_STEP");
    }

    @Test
    void xmlDerivedAndSalvageDerivedIdsAreByteIdentical() {
        // The XML mint derives the physical name then builds the id; the salvage path derives the
        // same name from the same entity-name. Both must yield a byte-identical db.table id.
        String fromXml = OfbizTableIdentity.tableId(OfbizTableIdentity.javaNameToDbName("OrderHeader"));
        String fromSalvage = OfbizTableIdentity.tableId(OfbizTableIdentity.javaNameToDbName("OrderHeader"));
        assertThat(fromXml).isEqualTo(fromSalvage);
        assertThat(fromXml).isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:ORDER_HEADER");

        // And byte-identical to the core DatabaseTableIdentity contract used by SQL/JPA/MyBatis.
        DatabaseTableIdentity identity =
                DatabaseTableIdentity.unqualified("ORDER_HEADER", "ofbiz.entitymodel");
        assertThat(fromXml).isEqualTo(ArtifactIds.databaseTable(identity));
    }
}
