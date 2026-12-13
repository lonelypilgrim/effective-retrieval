package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * T100 — pure-function unit coverage for OfbizTableIdentity (the INV-1 keystone): identity/tableId
 * byte-format, physicalTableName override precedence (incl. blank override), and resolveEdgeTarget
 * modeled-map-first vs derivation fallback (FR-008a).
 */
class OfbizTableIdentityUnitTest {

    @Test
    void identityProducesTheCanonicalUnqualifiedDbTableId() {
        DatabaseTableIdentity identity = OfbizTableIdentity.identity("PARTY");
        assertThat(ArtifactIds.databaseTable(identity))
                .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:PARTY");
        assertThat(OfbizTableIdentity.tableId("PARTY"))
                .isEqualTo(ArtifactIds.databaseTable(identity));
    }

    @Test
    void physicalTableNameUsesExplicitOverrideWhenPresent() {
        OfbizEntityModel withOverride =
                new OfbizEntityModel("SalaryStep", "SALARY_STEP_NEW", null, false, "f.xml", 1);
        assertThat(OfbizTableIdentity.physicalTableName(withOverride)).isEqualTo("SALARY_STEP_NEW");
    }

    @Test
    void physicalTableNameFallsBackToDerivationWhenOverrideBlank() {
        OfbizEntityModel blankOverride =
                new OfbizEntityModel("SalaryStep", "   ", null, false, "f.xml", 1);
        assertThat(OfbizTableIdentity.physicalTableName(blankOverride)).isEqualTo("SALARY_STEP");
    }

    @Test
    void resolveEdgeTargetConsultsTheModeledMapFirst() {
        Map<String, DatabaseTableIdentity> map = Map.of(
                "SalaryStep", OfbizTableIdentity.identity("SALARY_STEP_NEW"));
        // Modeled (override-aware) → the explicit table, NOT the derived SALARY_STEP.
        DatabaseTableIdentity modeled = OfbizTableIdentity.resolveEdgeTarget("SalaryStep", map);
        assertThat(ArtifactIds.databaseTable(modeled))
                .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:SALARY_STEP_NEW");
    }

    @Test
    void resolveEdgeTargetDerivesOnMapMiss() {
        DatabaseTableIdentity derived = OfbizTableIdentity.resolveEdgeTarget("OrderHeader", Map.of());
        assertThat(ArtifactIds.databaseTable(derived))
                .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:ORDER_HEADER");
    }
}
